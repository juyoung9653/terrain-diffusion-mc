"""JDK 21, no Minecraft launch or classpath required."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parent
    jdk = Path(os.environ.get("JAVA_HOME", "")) / "bin"
    if not shutil.which(str(jdk / "javac")):
        jdk = Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta/bin"
    prefix = str(jdk) + os.sep if shutil.which(str(jdk / "javac")) else ""
    src = root.parents[2] / "neoforge/src/main/java/com/github/xandergos/terraindiffusionmc/client/horizon"
    with tempfile.TemporaryDirectory(prefix="td-horizon-", dir=root) as out:
        subprocess.run([prefix + "javac", "--release", "21", "-encoding", "UTF-8", "-d", out,
                        src / "HorizonOptions.java", src / "HorizonMesh.java", src / "HorizonField.java",
                        src / "HorizonTriangles.java",
                        root / "HorizonTest.java"], check=True)
        for options in ([], ["-Dtd.realism.horizon.trace=true"]):
            subprocess.run([prefix + "java", "-ea", *options, "-cp", out,
                            "com.github.xandergos.terraindiffusionmc.client.horizon.HorizonTest"], check=True)


if __name__ == "__main__":
    main()
