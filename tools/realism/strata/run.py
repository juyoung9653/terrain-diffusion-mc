"""Exercise the production stratigraphy and immutable relief samples without a game."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    here = Path(__file__).resolve().parent
    common = here.parents[2] / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
    homes = [Path(os.environ.get("JAVA_HOME", "")), here.parents[2] / ".tmp/research-jdk21",
             Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta"]
    javac = next((path for home in homes if (path := shutil.which(str(home / "bin/javac")))),
                 shutil.which("javac"))
    if not javac:
        raise RuntimeError("JDK 21 required")
    sources = ["pipeline/RealisticTerrain", "pipeline/RegionalStrata", "world/geology/GeologyModel", "world/geology/RockColumn",
               "pipeline/FastNoiseLite", "pipeline/TerralithBiomeClassifier", "pipeline/ShoreClassifier",
               "pipeline/EcologyClassifier", "pipeline/WetlandEcology", "world/ecology/FeatureEcologyMath",
               "world/ecology/CliffProfile", "world/ecology/Hillslope", "world/ecology/SlopeDeposits"]
    with tempfile.TemporaryDirectory(prefix="td-strata-", dir=here) as output:
        subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-d", output,
                        *(common / (name + ".java") for name in sources),
                        here / "StrataTest.java", here / "RegionalStrataTest.java",
                        here / "CliffTest.java", here / "DepositTest.java"], check=True)
        for name in ("geology.StrataTest", "geology.RegionalStrataTest", "ecology.CliffTest", "ecology.DepositTest"):
            subprocess.run([Path(javac).with_name("java"), "-ea", "-cp", output,
                            "com.github.xandergos.terraindiffusionmc.world." + name], check=True)


if __name__ == "__main__":
    main()
