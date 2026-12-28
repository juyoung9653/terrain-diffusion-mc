"""Rank full chunks for the dedicated --geology audit, from a completed RangeSurvey."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
BASE = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
JDK = Path(os.environ["APPDATA"]) / "PrismLauncher/java/java-runtime-delta/bin"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("survey", type=Path)
    parser.add_argument("sites", nargs="*")
    parser.add_argument("--caves", action="store_true", help="also seek coherent quart cells inside predicted passages")
    parser.add_argument("--floor", type=int, choices=(-64, -400), default=-64)
    args = parser.parse_args()
    survey = args.survey
    plan = json.loads((survey / "plan.json").read_text())
    results = json.loads((survey / "run.json").read_text())["results"]
    params = [str(plan["seed"])]
    targets = {s["name"]: s for s in plan["terrain"]}
    def verified(name):
        path = survey / name
        if hashlib.sha256(path.read_bytes()).hexdigest() != results[path.name]:
            raise ValueError("Survey result changed: " + str(path))
        return path

    for record in [plan["coarse"][0], *(targets[name] for name in args.sites or targets)]:
        path = verified(record["name"] + "-3.f32")
        if record["name"] in targets:
            verified(record["name"] + "-input.f32")
        params.extend([str(path), *(str(record[key]) for key in ("x", "z", "size"))])

    sources = [BASE / (name + ".java") for name in (
        "world/geology/GeologyModel", "world/geology/RockColumn", "world/geology/CaveEcology",
        "pipeline/RealisticTerrain", "pipeline/RegionalStrata", "pipeline/BroadEcologyClimate")]
    with tempfile.TemporaryDirectory(dir=HERE) as classes:
        subprocess.run([JDK / "javac.exe", "-encoding", "UTF-8", "--release", "21", "-d", classes,
                        *sources, HERE / "GeologySites.java"], check=True)
        subprocess.run([JDK / "java.exe", "-Xmx512m", "-Dtd.caveSites=" + str(args.caves).lower(),
                        "-Dtd.floor=" + str(args.floor), "-cp", classes,
                        "com.github.xandergos.terraindiffusionmc.world.geology.GeologySites",
                        *params], check=True)


if __name__ == "__main__":
    main()
