"""Check regional priors against the model configuration. No game, native runtime or network."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "terrain"))
from run import PIPELINE, java_bin


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", type=Path, required=True,
                        help="Directory with pipeline_data.json and world_pipeline_config.json")
    parser.add_argument("--gson", type=Path)
    args = parser.parse_args()
    gson = args.gson
    if not gson:
        cache = HERE.parents[2] / ".gradle/caches/modules-2/files-2.1/com.google.code.gson/gson"
        matches = sorted(cache.glob("*/*/gson-*.jar"))
        if not matches:
            parser.error("Supply --gson pointing to Gson's JAR")
        gson = matches[-1]
    java = java_bin().resolve()
    with tempfile.TemporaryDirectory(prefix="td-orogeny-") as work:
        for name in ("world_pipeline_config.json", "pipeline_data.json"):
            shutil.copyfile(args.models / name, Path(work) / name)
        sources = ["WorldPipelineModelConfig", "RealisticTerrain", "RegionalStrata", "RealisticTerrainClimate",
                   "SyntheticMapFactory", "ExternalConditioningMap", "FastNoiseLite"]
        cp = os.pathsep.join([str(gson.resolve()), work])
        subprocess.run([java / "javac", "--release", "21", "-encoding", "UTF-8", "-cp", cp, "-d", work,
                        *(PIPELINE / (s + ".java") for s in sources), HERE / "ConditioningAudit.java"], check=True)
        subprocess.run([java / "java", "-ea", "-cp", cp,
                        "com.github.xandergos.terraindiffusionmc.pipeline.ConditioningAudit"], check=True, cwd=work)


if __name__ == "__main__":
    main()
