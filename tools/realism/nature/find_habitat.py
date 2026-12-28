"""Rank predicted regional surface quart columns in saved profile-3 RangeSurvey windows."""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
BASE = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
TAGS = ROOT / "common/src/main/resources/data/terrain-diffusion-mc/tags/worldgen/biome/regional"
SURVEY = ROOT / "build/realism/ranges/candidate"
JDK = ROOT / ".tmp/research-jdk21/bin"


def predict(stands=False):
    plan = json.loads((SURVEY / "plan.json").read_text())
    hashes = json.loads((SURVEY / "run.json").read_text())["results"]
    params = [str(plan["seed"])]
    for grid in [plan["coarse"][0], *plan["terrain"]]:
        for suffix in (["-3.f32", "-input.f32"] if grid in plan["terrain"] else ["-3.f32"]):
            path = SURVEY / (grid["name"] + suffix)
            if hashlib.sha256(path.read_bytes()).hexdigest() != hashes[path.name]:
                raise ValueError(path)
        params.extend([SURVEY / (grid["name"] + "-3.f32"), *(str(grid[k]) for k in ("x", "z", "size"))])
    pipeline = ("FastNoiseLite BroadEcologyClimate RealisticTerrain RegionalStrata BiomeClassifier EcologyClassifier "
                "ShoreContext ShoreClassifier WetlandEcology WetlandTerrain MacroBiomeContext ElevationDetail "
                "TerralithBiomeClassifier").split()
    with tempfile.TemporaryDirectory(dir=HERE) as temp:
        subprocess.run([JDK/"javac.exe", "-encoding", "UTF-8", "--release", "21", "-d", temp,
                        *(BASE / "pipeline" / (n + ".java") for n in pipeline),
                        *(BASE/"world/ecology"/(n+".java") for n in ["FeatureEcologyMath", "CanopyPolicy",
                            "StandClimate", "Hillslope", "Understory", "Habitat"]),
                        BASE/"world/RegionalHabitats.java", HERE/"StandSurvey.java",
                        HERE/"HabitatClimate.java", HERE/"HabitatSites.java"], check=True)
        classpath = temp + ";" + str(ROOT / "common/src/main/resources")
        output = subprocess.check_output([JDK/"java.exe", "-Xmx512m", "-Dtd.audit.stands="+str(stands), "-cp", classpath,
                "com.github.xandergos.terraindiffusionmc.world.HabitatSites", *params], text=True)
    return output.splitlines()


def lake_spot(folder, x, z):
    sources = ("DrainagePlanner RiverGeometry SurfaceRiverPlan SurfaceRiverHydraulics SurfaceRiverMorphology "
               "SurfaceRiverShore SurfaceRiverChannel SurfaceRiverMouth SurfaceRiverTerrain InfiniteRiverPlanner "
               "SurfaceRiverTiles SurfaceLakes").split()
    seed = json.loads((SURVEY / "plan.json").read_text())["seed"]
    with tempfile.TemporaryDirectory(dir=HERE) as temp:
        subprocess.run([JDK/"javac.exe", "-encoding", "UTF-8", "--release", "21", "-d", temp,
                        *(BASE/"world/river"/(n+".java") for n in sources), HERE/"HabitatLake.java"], check=True)
        output = subprocess.check_output([JDK/"java.exe", "-Xmx512m", "-cp", temp,
                "com.github.xandergos.terraindiffusionmc.world.river.HabitatLake",
                folder, str(seed), str(x), str(z)], text=True)
    samples = [tuple(map(int, line.split())) for line in output.splitlines()]
    wet = {(i,j) for i,j,_,w in samples if w>0}
    print("camera X Z groundY lakeY (negative rim, zero unchanged)",
          next(row for row in samples if row[:2] == (x,z)), "wet", len(wet), "/4096",
          "closest water", min((((i-x)**2+(j-z)**2)**.5,i,j) for i,j in wet) if wet else None)
    return wet


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lake", nargs=3, metavar=("RIVER_DIR", "X", "Z"))
    parser.add_argument("--stands", action="store_true",
                        help="Independent land choices before block checks, suitability >0.5, 4-block grid")
    args = parser.parse_args()
    if args.stands:
        if args.lake:
            parser.error("--stands and --lake are separate surveys")
        print(*predict(True), sep="\n")
        return
    if args.lake:
        folder,x,z = args.lake
        center = int(x), int(z)
        wet = lake_spot(folder,*center)
    sights = json.loads((HERE.parent / "fixtures/ranges/sights.json").read_text())
    tags = {}
    for path in TAGS.glob("*.json"):
        values = json.loads(path.read_text())["values"]
        tags[path.stem], = [v["id"] for v in values if v["id"].startswith("terralith:")]
    groups = defaultdict(dict)
    for line in predict():
        name, x, z, region, *sample = line.split()
        groups[name, tags[region]][int(x), int(z)] = sample
    for (name, biome), hits in groups.items():
        print(name, biome, "hits", len(hits))
        for camera in sights:
            counts = Counter(max(abs(x//16-camera["x"]//16), abs(z//16-camera["z"]//16)) for x,z in hits)
            if min(counts) <= 8:
                print(" ", camera["id"], "radius 4,8", *(sum(counts[i] for i in range(d+1)) for d in (4,8)))
        def score(point):
            x,z = point
            count = sum((x+i,z+j) in hits for i in range(-32,32,4) for j in range(-32,32,4))
            return count, float(hits[point][-1]), -float(hits[point][-2])
        site = max(hits, key=score)
        print(" ", site, "64x64", score(site)[0], "/256, groundY id C rain tree slope weight", *hits[site])
        if args.lake and center in hits:
            print("  camera 64x64", score(center)[0], "eligible, of which", len(hits.keys() & wet), "submerged")


if __name__ == "__main__":
    main()
