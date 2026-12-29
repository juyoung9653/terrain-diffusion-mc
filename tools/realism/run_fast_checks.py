"""Compile the selected standalone Java checks once and run each in its own JVM.

No Gradle, existing classes, game libraries, GPU checks or cached results.
Run from any directory with Python 3 and JDK 21. See --list and --only.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
TEST = ROOT / "common/src/test/java/com/github/xandergos/terraindiffusionmc"
SOURCE_PATH = os.pathsep.join(str(ROOT / module / "src/main/java") for module in ("common", "neoforge"))

# Start the longer scans first. CudaMemoryPlanTest can invoke nvidia-smi, so
# it belongs to the existing terrain runner, outside this CPU-only selection.
SUITES = {
    HERE / "geology": ("GeologyTest", "CaveEcologyTest"),
    HERE.parent / "river_planner": ("SurfaceRiverAtlasTest", "SurfaceLakesTest"),
    HERE / "terrain": ("RealisticTerrainTest",),
    HERE / "strata": ("StrataTest", "RegionalStrataTest", "CliffTest", "DepositTest"),
    HERE / "nature": ("NatureTest", "RegionalWeatherTest"),
    TEST / "pipeline": ("BroadEcologyClimateTest", "EcologyClassifierTest", "ShoreClassifierTest",
                        "WetlandEcologyTest", "FreshwaterPlanOutlineTest"),
    TEST / "world/river": ("SurfaceRiverHydraulicsTest",),
    TEST / "world/ecology": ("CoastalSubstrateTest", "GlacialSurfaceTest", "FeatureEcologyMathTest",
                             "CanopyPolicyTest", "SubmergedPlantPolicyTest", "DrylandSoilTest"),
}
CHECKS = {name: folder / f"{name}.java" for folder, names in SUITES.items() for name in names}


def jdk_tools():
    candidates = []
    if home := os.environ.get("JAVA_HOME"):
        candidates.append(Path(home) / "bin")
    if javac := shutil.which("javac"):
        candidates.append(Path(javac).resolve().parent)
    candidates.append(ROOT / ".tmp/research-jdk21/bin")
    if appdata := os.environ.get("APPDATA"):
        candidates.append(Path(appdata) / "PrismLauncher/java/java-runtime-delta/bin")
    suffix = ".exe" if os.name == "nt" else ""
    for folder in candidates:
        java, javac = (folder.resolve() / (name + suffix) for name in ("java", "javac"))
        if java.is_file() and javac.is_file():
            version = subprocess.run([java, "-version"], capture_output=True)
            if version.returncode == 0 and re.search(rb'version "21[.+"-]', version.stderr + version.stdout):
                return java, javac
    raise RuntimeError("JDK 21을 찾지 못했습니다. JAVA_HOME을 JDK 21 설치 폴더로 지정하세요.")


def run_test(java, folder, source):
    package = re.search(r"^package ([\w.]+);", source.read_text(encoding="utf-8"), re.MULTILINE)
    name = f"{package[1]}.{source.stem}" if package else source.stem
    start = time.perf_counter()
    result = subprocess.run([java, "-ea", f"-Djava.io.tmpdir={folder}", "-cp", folder, name],
                            cwd=folder, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace")
    return result.returncode, result.stdout, time.perf_counter() - start


def main():
    parser = argparse.ArgumentParser(description="게임 실행 없이 지형, 블록, 식물 규칙을 검사합니다.")
    parser.add_argument("--jobs", type=int, default=4, help="동시에 실행할 검사 수 (기본 4)")
    parser.add_argument("--only", nargs="+", choices=CHECKS, metavar="TEST", help="지정한 검사만 실행")
    parser.add_argument("--list", action="store_true", help="검사 목록만 출력")
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error("--jobs 값은 1 이상이어야 합니다.")
    selected = [path for name, path in CHECKS.items() if not args.only or name in args.only]
    if args.list:
        for source in selected:
            print(source.stem, source.relative_to(ROOT))
        return 0

    java, javac = jdk_tools()
    start = time.perf_counter()
    failed = []
    with tempfile.TemporaryDirectory(prefix="td-realism-checks-") as temp:
        folder = Path(temp).resolve()
        # Only resolve Java dependencies from the checked-out sources. The
        # initially empty class path also excludes the caller's CLASSPATH.
        compile_run = subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-proc:none",
                                      "-cp", folder, "-sourcepath", SOURCE_PATH, "-d", folder, *selected],
                                     cwd=folder)
        if compile_run.returncode:
            return compile_run.returncode
        # Legacy climate and coast controls load this table through the class loader.
        if (folder / "com/github/xandergos/terraindiffusionmc/pipeline/TerralithBiomeClassifier.class").is_file():
            shutil.copyfile(ROOT / "common/src/main/resources/terralith-biomes.tsv", folder / "terralith-biomes.tsv")
        print(f"컴파일 1회 {time.perf_counter()-start:.2f}초, 검사 {len(selected)}개", flush=True)
        with ThreadPoolExecutor(max_workers=args.jobs) as pool:
            tests = {pool.submit(run_test, java, folder, path): path.stem for path in selected}
            for future in as_completed(tests):
                code, output, elapsed = future.result()
                if code:
                    failed.append(tests[future])
                print(f"[{'실패' if code else '통과'}] {tests[future]} ({elapsed:.2f}초)", flush=True)
                if output:
                    print(output.rstrip(), flush=True)
    print(f"통과 {len(selected)-len(failed)}/{len(selected)}개, 총 {time.perf_counter()-start:.2f}초")
    if failed:
        print("실패한 검사", ", ".join(failed), file=sys.stderr)
    return int(bool(failed))


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError) as exc:
        print(exc, file=sys.stderr)
        raise SystemExit(1)
