"""Replay verified RangeSurvey inputs at the four camera windows. JDK 21 and Python only.

python -X utf8 -B tools/realism/preview/relief.py
The stored inputs already include mountain shaping. Recompute local geomorphology,
then convert metres to top solid block Y at scale 1, before wetlands and features.
Ground and baseline retain the sea floor. Null entries have no measured input.
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.realism.terrain.run import java_bin, PIPELINE

SURVEY = ROOT / "build/realism/completion/candidate"
SIGHTS = HERE.parent / "fixtures/independent/sights.json"
OUTPUT = ROOT / "build/realism/independent/relief.json"
FILL = OUTPUT.parent / "relief-input"
SEED = 8984794872968810960
WIDTH = 144
SETTINGS = ("erosion", "sediment", "glacier", "landslide", "coast", "strata")
DEFAULT = (1.,) * 6
CELL = struct.Struct(">ffhhh")
WORLD = PIPELINE.parent / "world"
KERNEL = PIPELINE / "RealisticTerrain.java"
STRATA = PIPELINE / "RegionalStrata.java"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def relative(path):
    p = path.resolve()
    return (p.relative_to(ROOT) if p.is_relative_to(ROOT) else p).as_posix()


def verified(path, results):
    data = path.read_bytes()
    if sha(data) != results[path.name]:
        raise ValueError(f"Survey digest mismatch: {path}")
    return data


def crop(data, size, planes, x, z, w, h):
    """Big-endian row-major, with each padded plane stored separately."""
    if len(data) != planes * size * size * 4 or min(x, z) < 0 or max(x+w, z+h) > size:
        raise ValueError("Invalid terrain capture bounds")
    return b"".join(data[4*i:4*(i+w)] for row in range(planes) for r in range(z, z+h)
                    for i in [(row*size+r)*size+x])


def prepare(site, windows, halo):
    x0, z0 = (16 * (site[key] // 16 - 4) for key in ("x", "z"))
    info = dict(x0=x0, z0=z0, width=WIDTH, height=WIDTH, covered=0, coverage=0,
                inputFile=None, baselineFile=None)
    for name in ("rawY", "baselineY", "groundY", "metres"):
        info[name] = [None] * (WIDTH * WIDTH)
    # Each camera uses one contiguous capture. Never pad unsupported edges with
    # guessed samples, shrink the halo, or splice runs with different conditioning.
    best = None
    for survey, results, window in windows:
        x, z, n = (window[k] for k in ("x", "z", "size"))
        left, top = max(x, x0), max(z, z0)
        w, h = min(x+n, x0+WIDTH)-left, min(z+n, z0+WIDTH)-top
        if w > 0 and h > 0 and w*h > info["covered"]:
            best = survey, results, window, left, top, w, h
            info.update(covered=w*h, coverage=w*h/(WIDTH*WIDTH))
    if best is None:
        return info, None
    survey, results, window, left, top, w, h = best
    name, n = window["name"], window["size"]
    if not re.fullmatch(r"[a-z0-9_-]{1,40}", name):
        raise ValueError("Invalid survey window name")
    dx, dz = left-window["x"], top-window["z"]
    source, old = survey / f"{name}-input.f32", survey / f"{name}-3.f32"
    # Input index zero is the beginning of the capture halo. Keeping dx,dz
    # unchanged retains exactly the same border around the smaller crop.
    data = (struct.pack(">4i", left, top, w, h)
            + crop(verified(source, results), n+2*halo, 3, dx, dz, w+2*halo, h+2*halo)
            + crop(verified(old, results), n, 1, dx, dz, w, h))
    info.update(window=name, inputFile=relative(source), inputSha256=results[source.name],
                baselineFile=relative(old), baselineSha256=results[old.name],
                bounds=[left, top, left+w, top+h])
    return info, data


def execute(payload):
    # HeightConverter depends on two runtime configuration readers. Supply just
    # the fixed survey settings in an isolated directory, never a game classpath.
    java = java_bin()
    with tempfile.TemporaryDirectory(prefix="td-relief-") as tmp:
        work = Path(tmp)
        model = work / "WorldPipelineModelConfig.java"
        scale = work / "WorldScaleManager.java"
        model.write_text("""package com.github.xandergos.terraindiffusionmc.pipeline;
public final class WorldPipelineModelConfig {
    public static float nativeResolution() { return 30; }
}""", encoding="utf-8")
        scale.write_text("""package com.github.xandergos.terraindiffusionmc.world;
final class WorldScaleManager {
    static int getCurrentScale() { return 1; }
    static int clampScale(int value) { if (value != 1) throw new AssertionError(); return 1; }
}""", encoding="utf-8")
        before = time.perf_counter()
        subprocess.run([java / "javac", "--release", "21", "-encoding", "UTF-8", "-proc:none",
                        "-cp", work, "-d", work, model, scale, KERNEL, STRATA, WORLD / "HeightConverter.java",
                        WORLD / "OceanDepthProfile.java", HERE / "reliefReplay.java"], check=True)
        compiled = time.perf_counter()
        raw = subprocess.run([java / "java", "-Xmx128m", "-cp", work, "ReliefReplay"],
                             input=payload, stdout=subprocess.PIPE, check=True).stdout
        return raw, dict(compile=compiled-before, jvm=time.perf_counter()-compiled)


def capture(survey):
    plan_bytes = (survey / "plan.json").read_bytes()
    run_bytes = (survey / "run.json").read_bytes()
    plan, run = json.loads(plan_bytes), json.loads(run_bytes)
    if int(plan["seed"]) != SEED or 3 not in plan["profiles"]:
        raise ValueError("Requires the camera seed and profile 3")
    match = re.search(r"native meters=([0-9.]+) halo=(\d+)", run["summary"])
    if not match or float(match[1]) != 30 or not 0 < (halo := int(match[2])) <= 64:
        raise ValueError("Expected native 30 m survey with a recorded halo")
    return plan, run, halo, dict(planSha256=sha(plan_bytes), surveySha256=sha(run_bytes))


def replay(survey=SURVEY, sights=SIGHTS, settings=DEFAULT, profile=3):
    start = time.perf_counter()
    plan, run, halo, meta = capture(survey)
    surveys = {relative(survey): meta}
    windows = [(survey, run["results"], w) for w in plan["terrain"]]
    if survey.resolve() == SURVEY.resolve() and FILL.is_dir():
        fill_plan, fill, border, fill_meta = capture(FILL)
        if (border != halo or fill["models"] != run["models"]
                or any(fill["sources"][name] != run["sources"][name] for name in
                       ("RealisticTerrain.java", "MountainRelief.java", "WorldPipeline.java"))):
            raise ValueError("Different native terrain settings in supplementary survey")
        surveys[relative(FILL)] = fill_meta
        windows.extend((FILL, fill["results"], w) for w in fill_plan["terrain"])
    if len(settings) != 6 or not all(0 <= v <= 2 for v in settings):
        raise ValueError("Use six coefficients in [0,2]")
    jobs, sites = [], {}
    for site in json.loads(sights.read_text(encoding="utf-8")):
        if site["id"] in sites:
            raise ValueError("Duplicate camera ID")
        info, job = prepare(site, windows, halo)
        sites[site["id"]] = info
        if job:
            jobs.append(job)
    if not jobs:
        raise ValueError("No camera windows overlap this survey")
    header = struct.pack(">qii6fi", SEED, halo, profile, *settings, len(jobs))
    data, seconds = execute(header + b"".join(jobs))
    current = sha(KERNEL.read_bytes())
    same = profile == 3 and current == run["sources"][KERNEL.name] and tuple(settings) == DEFAULT
    offset = 0
    for info in sites.values():
        if not info["covered"]:
            continue
        info["kernelMs"] = struct.unpack_from(">q", data, offset)[0] * 1e-6
        offset += 8
        left, top, right, bottom = info["bounds"]
        changed = raw_changed = block_changed = 0
        maximum = squared = 0.
        for z in range(top, bottom):
            for x in range(left, right):
                i = (z-info["z0"])*WIDTH+x-info["x0"]
                value, old, raw, base, y = CELL.unpack_from(data, offset)
                offset += CELL.size
                info["metres"][i], info["rawY"][i] = value, raw
                info["baselineY"][i], info["groundY"][i] = base, y
                diff = abs(value-old)
                maximum = max(maximum, diff)
                squared += diff*diff
                changed += diff != 0
                block_changed += base != y
                raw_changed += raw != y
        info["comparison"] = dict(changedMetresCells=changed, changedBlocks=block_changed,
                                  maxAbsMetres=maximum, rmsMetres=math.sqrt(squared/info["covered"]),
                                  changedBlocksFromRaw=raw_changed)
        if same and changed:
            raise ValueError("Default kernel failed to reproduce the matching survey")
    if offset != len(data):
        raise ValueError("Unexpected replay length")
    seconds["kernel"] = sum(s.get("kernelMs", 0) for s in sites.values()) / 1000
    seconds["total"] = time.perf_counter()-start
    return dict(kind="native-relief-replay", seed=str(SEED), scale=1, profile=profile, baselineProfile=3, metresPerBlock=30,
                seaLevel=63, seaY=62, halo=halo, settings=dict(zip(SETTINGS, settings)),
                survey=relative(survey), surveys=surveys, **meta,
                kernelSha256=current, strataSha256=sha(STRATA.read_bytes()), baselineKernelSha256=run["sources"][KERNEL.name],
                heightConverterSha256=sha((WORLD / "HeightConverter.java").read_bytes()),
                seconds=seconds, sites=sites)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--survey", type=Path, default=SURVEY)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--profile", type=int, choices=(3, 4, 5, 6), default=3)
    parser.add_argument("--settings", nargs=6, type=float, default=DEFAULT, metavar=SETTINGS)
    args = parser.parse_args()
    if (args.output.suffix != ".json" or args.output.resolve() == SIGHTS.resolve()
            or any(args.output.resolve().is_relative_to(folder.resolve()) for folder in (args.survey, SURVEY, FILL))):
        parser.error("Write to a separate JSON output outside the source surveys")
    if args.profile >= 4 and args.output.resolve() == OUTPUT.resolve():
        parser.error("Use --output for a separate profile 4, 5 or 6 replay")
    result = replay(args.survey, SIGHTS, args.settings, args.profile)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as tmp:
        out = Path(tmp) / "relief.json"
        out.write_text(json.dumps(result, separators=(",", ":"), allow_nan=False), encoding="utf-8")
        out.replace(args.output)
    print(args.output, result["seconds"])
    for name, site in result["sites"].items():
        print(name, site["covered"], site.get("comparison", "unavailable"))


if __name__ == "__main__":
    main()
