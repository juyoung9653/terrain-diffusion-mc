"""Run the paired offline synthetic experiment; neither Minecraft nor the input config is modified."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SRC = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"


def cached_gson():
    for cache in (ROOT / ".gradle", ROOT / ".gradle-user-home", Path.home() / ".gradle"):
        jars = cache.glob("caches/modules-2/files-2.1/com.google.code.gson/gson/*/*/gson-*.jar")
        for jar in sorted(jars, reverse=True):
            if jar.name == f"gson-{jar.parents[1].name}.jar":
                return jar
    raise FileNotFoundError("Provide --gson or populate the Gradle Gson cache")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config-dir", required=True, type=Path, help="Directory with TD config JSONs (missing files use defaults)")
    parser.add_argument("--gson", type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "build/structure-placement/route-comparison.json")
    args = parser.parse_args()
    if not args.config_dir.is_dir():
        parser.error("--config-dir must be an existing directory")
    run_comparison(args, "StructureRouteComparison")


def run_comparison(args, main_class, extra_sources=(), parameters=()):
    java = Path(os.environ.get("JAVA_HOME", "C:/Program Files/Java/jdk-21")) / "bin"
    if not java.is_dir():
        java = Path(".")  # use PATH
    gson = args.gson or cached_gson()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="td-routes-") as tmp:
        config = Path(tmp) / "config"
        config.mkdir()
        for name in ("terrain-diffusion-structures.json", "terrain-diffusion-structure-distances.json"):
            source = args.config_dir / name
            if source.is_file():
                shutil.copyfile(source, config / name)
        sources = [SRC / "platform/PlatformPaths.java", SRC / "config/StructurePlacementConfig.java",
                   SRC / "world/structure/PlacementGeometry.java", SRC / "world/structure/VillageDistributionGeometry.java",
                   HERE / "StructureRouteComparison.java", *(HERE / name for name in extra_sources)]
        subprocess.run([java / "javac", "-encoding", "UTF-8", "-cp", gson, "-d", tmp, *sources], check=True)
        subprocess.run([java / "java", "-ea", "-cp", os.pathsep.join((tmp, str(gson))),
                        main_class, config, args.output, *map(str, parameters)], check=True)
    print(args.output)


if __name__ == "__main__":
    main()
