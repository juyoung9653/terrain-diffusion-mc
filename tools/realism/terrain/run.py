"""Compile the terrain kernel and its dependency-free tests in a disposable directory."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
PIPELINE = HERE.parents[2] / "common/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline"


def java_bin():
    executable = "javac.exe" if os.name == "nt" else "javac"
    candidates = [
        Path(os.environ.get("JAVA_HOME", "")) / "bin",
        Path("C:/Program Files/Java/jdk-21/bin"),
        Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta/bin",
    ]
    for candidate in candidates:
        if (candidate / executable).is_file():
            return candidate
    found = shutil.which("javac")
    if not found:
        raise RuntimeError("JDK 21 required")
    return Path(found).parent


if __name__ == "__main__":
    java = java_bin()
    with tempfile.TemporaryDirectory(prefix="td-realism-") as classes:
        subprocess.run([java / "javac", "--release", "21", "-encoding", "UTF-8", "-d", classes,
                        PIPELINE / "RealisticTerrain.java", PIPELINE / "RegionalStrata.java",
                        PIPELINE / "RealisticTerrainClimate.java", PIPELINE / "MountainRelief.java",
                        PIPELINE / "CudaMemoryPlan.java", HERE / "CudaMemoryPlanTest.java",
                        HERE / "RealisticTerrainTest.java"], check=True)
        subprocess.run([java / "java", "-ea", "-cp", classes,
                        "com.github.xandergos.terraindiffusionmc.pipeline.CudaMemoryPlanTest"], check=True)
        subprocess.run([java / "java", "-ea", "-cp", classes,
                        "com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrainTest"], check=True)
