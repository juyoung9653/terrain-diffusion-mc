"""Capture a fresh native tile once, or replay its immutable inputs without Minecraft or model I/O."""
import argparse
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from probe_suite import exclusive_lock
from inference_bench.capture_decoder_inputs import cached, sha, STUBS, SOURCE

JAVA = Path(os.getenv("APPDATA", ".")) / "PrismLauncher/java/java-runtime-delta"
MODELS = Path(os.getenv("APPDATA", ".")) / "PrismLauncher/instances/1.21.1 neoforge rpg/minecraft/terrain-diffusion-models"
FILES = """WorldPipeline WorldPipelineModelConfig SyntheticMapFactory ExternalConditioningMap
PipelineModels OnnxModel CudaMemoryPlan RealisticTerrain RegionalStrata RealisticTerrainClimate MountainRelief BroadEcologyClimate EDMScheduler
GaussianNoisePatch PortableRng ExactLaplacianCrop LaplacianUtils FastNoiseLite""".split()


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("output", type=Path, help="New experiment directory")
    ap.add_argument("--replay", type=Path, help="Prior capture directory. No GPU needed.")
    ap.add_argument("--java-home", type=Path, default=JAVA)
    ap.add_argument("--models", type=Path, default=MODELS)
    ap.add_argument("--seed", type=int, default=8984794872968810960)
    ap.add_argument("--origin", nargs=2, type=int, default=[2600, 224], metavar=("X", "Z"))
    ap.add_argument("--size", type=int, default=256)
    ap.add_argument("--trials", type=int, default=16)
    ap.add_argument("--serve", action="store_true")
    ap.add_argument("--serve-seconds", type=int, default=0, help="Automatically stop live preview after N seconds")
    ap.add_argument("--fp32", action="store_true", help="Use standard decoder instead of the RPG pack's FP16")
    ap.add_argument("--compile-only", action="store_true")
    ap.add_argument("--survey", type=Path, help="Compare native windows listed in a range survey plan")
    args = ap.parse_args()
    if not (32 <= args.size <= 1024 and args.size % 2 == 0 and 0 <= args.trials <= 1000):
        ap.error("Use an even tile size 32..1024 and 0..1000 trials")
    if args.serve_seconds < 0 or (args.serve_seconds and not args.serve):
        ap.error("--serve-seconds requires --serve and a nonnegative duration")
    if args.survey:
        if args.replay or args.serve:
            ap.error("Survey mode requires a fresh native run")
        plan = json.loads(args.survey.read_text(encoding="utf8"))
        args.seed = int(plan["seed"])
        if not -(1 << 63) <= args.seed < 1 << 63:
            ap.error("Expected a signed 64-bit seed")
        if not plan["profiles"] or not set(plan["profiles"]) <= {1, 2, 3}:
            ap.error("Unknown terrain profile")
        windows = [*plan["coarse"], *plan["terrain"]]
        names = set()
        for site in windows:
            if (not re.fullmatch(r"[a-z0-9_-]{1,40}", site["name"]) or site["name"] in names
                    or any(type(site[c]) is not int or abs(site[c]) > 30_000_000 for c in ("x", "z"))
                    or type(site["size"]) is not int or not 32 <= site["size"] <= 1536):
                ap.error("Invalid survey window")
            names.add(site["name"])
    out = args.output.resolve()
    java = args.java_home.resolve() / "bin"
    jars = [cached(pattern) for pattern in (
        "com.microsoft.onnxruntime/onnxruntime_gpu/*/*/onnxruntime_gpu-*.jar",
        "com.google.code.gson/gson/*/*/gson-*.jar", "org.slf4j/slf4j-api/*/*/slf4j-api-*.jar")]
    sources = [SOURCE.with_name(s + ".java") for s in FILES]
    sources += sorted((SOURCE.parents[1] / "infinitetensor").glob("*.java"))
    sources += sorted(STUBS.rglob("*.java")) + [HERE / "ReliefLab.java", HERE / "RangeSurvey.java"]
    with tempfile.TemporaryDirectory(prefix="td-relief-") as work:
        cp = os.pathsep.join(map(str, [work, *jars]))
        flags = dict(check=True, cwd=ROOT, stdout=sys.stdout, stderr=sys.stderr)
        hashes = {s.name: sha(s) for s in sources}
        subprocess.run([java / "javac.exe", "--release", "21", "-encoding", "UTF-8", "-cp", cp,
                        "-d", work, *sources], **flags)
        if args.compile_only:
            return
        out.mkdir(exist_ok=False, parents=True)
        runner = ["-cp", cp, "com.github.xandergos.terraindiffusionmc.pipeline.ReliefLab"]
        cmd = [java / "java.exe", "-Xmx6g", "-ea"]
        if args.replay:
            capture = args.replay.resolve()
            meta = json.loads((capture / "input.json").read_text(encoding="utf8"))
            data = capture / "native.tdr"
            if sha(data) != meta["dataSha256"]:
                raise ValueError("Capture hash mismatch")
        else:
            data = out / "native.tdr"
            if (args.models / f"conditioning/{args.seed}.tdcm").exists():
                raise ValueError("External conditioning is not supported by this capture")
            models = Path(work) / "models"
            models.mkdir()
            model_hashes = {}
            for name in ("pipeline_data.json", "world_pipeline_config.json", "coarse_model.onnx",
                         "base_model.onnx", "decoder_model.onnx"):
                origin = "decoder_model_fp16.onnx" if name == "decoder_model.onnx" and not args.fp32 else name
                shutil.copyfile(args.models / origin, models / name)
                model_hashes[origin] = sha(models / name)
            with exclusive_lock(ROOT):
                start = time.perf_counter()
                if args.survey:
                    (out / "plan.json").write_text(json.dumps(plan, indent=2), encoding="utf8")
                    log = subprocess.run([*cmd, f"-Dtd.capture.models={models}",
                              f"-Dtd.capture.preoptimizedDecoder={str(not args.fp32).lower()}",
                              "-cp", cp, "com.github.xandergos.terraindiffusionmc.pipeline.RangeSurvey", out],
                              timeout=2400, cwd=ROOT, check=True, stdout=subprocess.PIPE, text=True)
                    print(log.stdout)
                    (out / "run.json").write_text(json.dumps(dict(
                        sources=hashes, models=model_hashes, seconds=time.perf_counter()-start,
                        results={f.name:sha(f) for f in out.glob("*.f32")}, summary=log.stdout), indent=2), encoding="utf8")
                    return
                subprocess.run([*cmd, f"-Dtd.capture.models={models}",
                                f"-Dtd.capture.preoptimizedDecoder={str(not args.fp32).lower()}",
                                *runner, "capture", data, str(args.seed), *map(str, args.origin), str(args.size)],
                               timeout=900, **flags)
            meta = dict(models=model_hashes, sources=hashes, dataSha256=sha(data),
                        seconds=time.perf_counter()-start, seed=str(args.seed), origin=args.origin,
                        size=args.size, unit="native model pixels", profile=3, referenceProfile=2)
            (out / "input.json").write_text(json.dumps(meta, indent=2), encoding="utf8")
        (out / "run.json").write_text(json.dumps(dict(input=meta["dataSha256"],
               sources=hashes, trials=args.trials), indent=2), encoding="utf8")
        subprocess.run([*cmd, *runner, "replay", data, out, HERE / "relief.html",
                        str(args.trials), str(args.serve).lower(), str(args.serve_seconds)], **flags)


if __name__ == "__main__":
    main()
