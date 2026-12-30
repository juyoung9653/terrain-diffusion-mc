"""Run the pure-Java hydrology on the before/after capture. Never starts Minecraft or inference."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
SOURCE = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
MAIN = "com.github.xandergos.terraindiffusionmc.hydrology.RegionalRiverTest"


def run():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--input", type=Path, default=ROOT/"build/regional/raw")
    ap.add_argument("--output", type=Path, default=ROOT/"build/regional/river-view.bin")
    ap.add_argument("--java-home", type=Path,
                    default=Path(os.environ["APPDATA"])/"PrismLauncher/java/java-runtime-delta")
    ap.add_argument("--test-only", action="store_true")
    ap.add_argument("--trace-only", action="store_true")
    args = ap.parse_args()
    exe = args.java_home/"bin"
    cache = ROOT.parents[1]/".gradle/caches/modules-2/files-2.1"
    slf4j = next(cache.glob("org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar"))
    files = sorted((SOURCE/"hydrology").glob("*.java")) + [SOURCE/"pipeline/FastNoiseLite.java", HERE/"RegionalRiverTest.java"]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent, prefix="regional-java-") as tmp:
        cp = os.pathsep.join([str(slf4j),tmp])
        subprocess.run([exe/"javac.exe", "-proc:none", "-encoding", "UTF-8", "--release", "21", "-cp", cp,
                        "-d", tmp, *files], check=True)
        subprocess.run([exe/"java.exe", "-Xmx2300m", "-cp", cp, MAIN, args.input.resolve(), args.output.resolve(),
                        "test" if args.test_only else "trace" if args.trace_only else "all"], check=True)


if __name__ == "__main__":
    run()
