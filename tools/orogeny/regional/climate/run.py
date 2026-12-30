"""Compare the real old/new classification on captured pre-ecology input, CPU only."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
PACKAGE = "com.github.xandergos.terraindiffusionmc"
SRC = ROOT / "common/src"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, default=Path(os.environ.get("APPDATA", "")) /
                        "PrismLauncher/java/java-runtime-delta")
    parser.add_argument("--spacing", type=float, default=15, help="Model metres per block, default 30 m / scale 2")
    parser.add_argument("inputs", nargs="*", type=Path)
    args = parser.parse_args()
    compiler = args.java_home / "bin/javac"
    java = args.java_home / "bin/java"
    namespace = Path(PACKAGE.replace(".", "/"))
    production = SRC / "main/java" / namespace
    tests = SRC / "test/java" / namespace
    classes = ["pipeline.EcologyClassifierTest", "world.ecology.SurfaceBoundaryDitherTest",
               "world.ecology.FeatureEcologyMathTest"]
    files = [production / "pipeline" / (name + ".java") for name in (
        "EcologyClassifier", "EcologyShowcaseProfile", "FastNoiseLite", "TerralithBiomeClassifier",
        "ShoreClassifier", "WetlandEcology")]
    files.extend(production / "world/ecology" / (name + ".java")
                 for name in ("FeatureEcologyMath", "SurfaceBoundaryDither"))
    files.extend(tests / (name.replace(".", "/") + ".java") for name in classes)
    with tempfile.TemporaryDirectory(prefix="td-climate-") as tmp:
        subprocess.run([compiler, "--release", "21", "-encoding", "UTF-8", "-d", tmp, *files,
                        HERE / "ClimateCheck.java"], check=True)
        runner = [java, "-cp", os.pathsep.join([tmp, str(SRC / "main/resources")])]
        if not args.inputs:
            for name in classes:
                subprocess.run([*runner, PACKAGE + "." + name], check=True)
        subprocess.run([*runner, PACKAGE + ".pipeline.ClimateCheck", str(args.spacing), *args.inputs], check=True)


if __name__ == "__main__":
    main()
