"""Compile the pure hydrology and run the current river fixtures without a game."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
PACKAGE = "com.github.xandergos.terraindiffusionmc"
SOURCE = ROOT / "common/src/main/java" / PACKAGE.replace(".", "/")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path,
                        default=Path(os.environ["APPDATA"]) / "PrismLauncher/java/java-runtime-delta")
    args = parser.parse_args()
    bin_dir = args.java_home / "bin"
    libs = (Path(os.environ.get("GRADLE_USER_HOME", ROOT / ".gradle")),
            ROOT / ".gradle", ROOT.parents[1] / ".gradle", Path.home() / ".gradle")
    slf4j = next(jar for lib in libs for jar in lib.glob(
        "caches/modules-2/files-2.1/org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar"))
    tests = [HERE / "ChannelTest.java"]
    sources = [*sorted((SOURCE / "hydrology").glob("*.java")), SOURCE / "pipeline/FastNoiseLite.java"]
    with tempfile.TemporaryDirectory(prefix="channel-v6-") as tmp:
        cp = os.pathsep.join((str(slf4j), tmp))
        subprocess.run([bin_dir / "javac.exe", "-proc:none", "-encoding", "UTF-8", "--release", "21",
                        "-cp", cp, "-d", tmp, *sources, *tests], check=True)
        for test in tests:
            main_class = PACKAGE + ".hydrology." + test.stem
            subprocess.run([bin_dir / "java.exe", "-ea", "-Xmx700m", "-cp", cp, main_class],
                           check=True)


if __name__ == "__main__":
    main()
