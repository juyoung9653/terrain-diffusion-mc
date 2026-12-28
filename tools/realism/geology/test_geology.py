"""Standalone JDK 21 geology checks. Compile into a fresh temporary directory."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parents[3]
    source = root / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
    jdk = Path(os.environ.get("JAVA_HOME", "")) / "bin"
    if not shutil.which(str(jdk / "javac")):
        jdk = Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta/bin"
    prefix = str(jdk) + os.sep if shutil.which(str(jdk / "javac")) else ""
    with tempfile.TemporaryDirectory(prefix="td-geology-") as output:
        subprocess.run([prefix + "javac", "--release", "21", "-encoding", "UTF-8", "-d", output,
                        source / "world/geology/GeologyModel.java", source / "world/geology/SpringOutlet.java",
                        source / "world/geology/RockColumn.java", source / "world/geology/CaveEcology.java",
                        source / "pipeline/RealisticTerrain.java", source / "pipeline/RegionalStrata.java",
                        Path(__file__).with_name("GeologyTest.java"),
                        Path(__file__).with_name("CaveEcologyTest.java")],
                       check=True)
        subprocess.run([prefix + "java", "-ea", "-cp", output, "GeologyTest"], check=True)
        subprocess.run([prefix + "java", "-ea", "-cp", output,
                        "com.github.xandergos.terraindiffusionmc.world.geology.CaveEcologyTest"], check=True)


if __name__ == "__main__":
    main()
