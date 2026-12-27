"""Exercise the production stratigraphy and immutable relief samples without a game."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    here = Path(__file__).resolve().parent
    common = here.parents[2] / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
    homes = [Path(os.environ.get("JAVA_HOME", "")),
             Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta"]
    javac = next((path for home in homes if (path := shutil.which(str(home / "bin/javac")))),
                 shutil.which("javac"))
    if not javac:
        raise RuntimeError("JDK 21 required")
    sources = ["pipeline/RealisticTerrain", "world/geology/GeologyModel", "world/geology/RockColumn",
               "world/ecology/CliffProfile"]
    with tempfile.TemporaryDirectory(prefix="td-strata-", dir=here) as output:
        subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-d", output,
                        *(common / (name + ".java") for name in sources),
                        here / "StrataTest.java", here / "CliffTest.java"], check=True)
        for name in ("geology.StrataTest", "ecology.CliffTest"):
            subprocess.run([Path(javac).with_name("java"), "-ea", "-cp", output,
                            "com.github.xandergos.terraindiffusionmc.world." + name], check=True)


if __name__ == "__main__":
    main()
