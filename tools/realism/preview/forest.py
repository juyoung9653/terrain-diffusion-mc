"""Same-ground standalone tree preview for the recorded independent winter and basin sites."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.realism.evidence.lake_extent import Heights, HEADER, SIDE
from tools.realism.nature.run import COMMON

FOLDER = ROOT / "build/realism/independent"
CLIMATE = ROOT / "build/realism/completion/candidate"
CLIENT = ROOT / ".gradle/caches/neoformruntime/artifacts/minecraft_1.21.1_client.jar"
PAD = 289
SOIL = {"minecraft:" + name for name in
        ("grass_block", "podzol", "dirt", "coarse_dirt", "rooted_dirt", "moss_block", "mycelium", "mud")}


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def tree_dimensions(stream):
    # Read numeric ranges only. The Java proxy does not instantiate Minecraft features.
    with zipfile.ZipFile(CLIENT) as jar:
        trees = ("spruce", "pine", "mega_spruce", "mega_pine", "oak", "fancy_oak", "swamp_oak",
                 "birch", "super_birch_bees_0002", "acacia", "jungle_tree", "mega_jungle_tree",
                 "jungle_tree_no_vine", "mangrove")
        stream.write(struct.pack(">i", len(trees)))
        for name in trees:
            spec = json.loads(jar.read(f"data/minecraft/worldgen/configured_feature/{name}.json"))["config"]
            trunk, crown = spec["trunk_placer"], spec["foliage_placer"]
            dims = [trunk[k] for k in ("base_height", "height_rand_a", "height_rand_b")]
            for k in ("radius", "height", "offset", "trunk_height", "crown_height"):
                v = crown.get(k, 0)
                dims.extend([v, v] if isinstance(v, int) else [v["min_inclusive"], v["max_inclusive"]])
            stream.write(struct.pack(">H", len(name)) + name.encode("ascii") + bytes(dims))


def heights(stream, tiles, x, z, width):
    for row in range(z, z + width):
        col = x
        while col < x + width:
            if tiles.at(col, row) is None:
                raise ValueError(f"Missing saved model height at {col}, {row}")
            raw = tiles.tiles[col // SIDE, row // SIDE]
            offset = HEADER.size + 2 * ((row % SIDE) * SIDE + col % SIDE)
            span = min(x + width - col, SIDE - col % SIDE)
            stream.write(raw[offset:offset + 2*span])
            col += span


def prepare(stream, data):
    env = json.loads((FOLDER / "independent.json").read_bytes())["current"]
    ref = data["inputs"]["new"]
    seed = int(data["seed"])
    if (data["schema"] != 1 or data["size"] != 144 or seed != int(env["seed"])
            or ref["levelSha256"] != env["levelSha256"] or ref["run"] != env["run"]
            or ref["receiptSha256"] != env["captureSha256"]["receipt.json"]):
        raise ValueError("Mismatched saved ground and survey")
    world = ROOT / "build/chunk-profile" / ref["run"] / "saves/chunk-profile"
    tiles = Heights(world, seed, env["riverVersion"], 30)
    plan = json.loads((CLIMATE / "plan.json").read_bytes())
    coarse = plan["coarse"][0]
    name = coarse["name"] + "-3.f32"
    climate = (CLIMATE / name).read_bytes()
    if int(plan["seed"]) != seed or digest(climate) != json.loads((CLIMATE / "run.json").read_bytes())["results"][name]:
        raise ValueError("Mismatched regional climate")
    stream.write(struct.pack(">qiii", seed, coarse["x"], coarse["z"], coarse["size"]))
    stream.write(climate)
    tree_dimensions(stream)
    n = data["size"]
    for site in ("winter", "basin"):
        row = data["sites"][site]
        x, z, ground = row["x0"], row["z0"], row["new"]
        stream.write(struct.pack(">4i", x, z, n, PAD))
        heights(stream, tiles, x-PAD, z-PAD, n + 2*PAD)
        stream.write(struct.pack(f">{n*n}h", *ground["ground"]))
        stream.write(bytes(int(data["palette"][m] in SOIL and not half)
                           for m, half in zip(ground["material"], ground["half"], strict=True)))
        stream.write(bytes(row["mask"]))
    return dict(climateSha256=digest(climate), heightTiles=len(tiles.hashes),
                heightsSha256=digest(json.dumps(tiles.hashes, sort_keys=True).encode()))


def rules_files(*, archived=False):
    pipeline = ("FastNoiseLite BroadEcologyClimate RealisticTerrain BiomeClassifier EcologyClassifier "
                "ShoreContext ShoreClassifier WetlandEcology WetlandTerrain MacroBiomeContext ElevationDetail "
                "TerralithBiomeClassifier").split()
    if not archived:
        pipeline.append("RegionalStrata")
    rules = "FeatureEcologyMath CanopyPolicy StandClimate Hillslope Habitat".split()
    return [*(COMMON / "pipeline" / (name + ".java") for name in pipeline),
            *(COMMON / "world/ecology" / (name + ".java") for name in rules),
            HERE.parent / "nature/HabitatClimate.java", HERE / "forest.java"]


def simulate(work, source, current_only=False):
    files = rules_files()
    from tools.realism.terrain.run import java_bin
    jdk = java_bin()
    subprocess.run([jdk / "javac", "--release", "21", "-encoding", "UTF-8", "-d", work, *files], check=True)
    cp = os.pathsep.join([str(work), str(ROOT / "common/src/main/resources")])
    result = subprocess.check_output([jdk / "java", "-ea", "-Xmx512m", "-cp", cp,
        "com.github.xandergos.terraindiffusionmc.world.ecology.ForestSimulation", source,
        *(["--current"] if current_only else [])], text=True)
    return result.splitlines(), digest(b"".join(p.read_bytes() for p in files))


def matches_winter_goal(sites) -> bool:
    old, new = (sites["winter"][p]["stats"] for p in ("before", "after"))
    return (sites["basin"]["before"] == sites["basin"]["after"]
            and new["expected"] > old["expected"] and new["maskCanopy"] > old["maskCanopy"]
            and new["ridgeExpected"] == old["ridgeExpected"]
            and new["ridgeColumns"] == old["ridgeColumns"] > 0)


def climate_reference(path, data, blocks_sha, inputs):
    """Verify the frozen simulation itself, independently of the current checkout's changed rules."""
    from tools.biome_review.contract import checked_file
    from tools.biome_review.presets import is_digest
    raw = path.read_bytes()
    review = json.loads(raw)
    stamp = review["sourceFingerprint"]
    if (review["schema"] != 1 or review["kind"] != "simulation-review" or review["coverageGaps"]
            or not is_digest(stamp) or not is_digest(review["toolsFingerprint"]) or review["seed"] != data["seed"]):
        raise ValueError("Incomplete or mismatched reference review")
    refs = review["files"]
    paths = {name: checked_file(refs[name], ROOT) for name in ("baseline", "forest", "blocks")}
    old = json.loads(paths["forest"].read_bytes())
    if (old["schema"] != 1 or old["kind"] != "independent-forest-simulation"
            or old["ground"] != "new" or old["size"] != data["size"] or old["seed"] != data["seed"]
            or old["blocksSha256"] != blocks_sha or refs["blocks"]["sha256"] != blocks_sha
            or old["inputs"] != dict(inputs, rulesSha256=old["inputs"]["rulesSha256"])):
        raise ValueError("Reference forest and candidate must use identical terrain, climate and random inputs")
    # Rebuild the reference fingerprint using its original sources, never today's candidate.
    archive = FOLDER / "regional-climate" / f"sources-{stamp[:10]}.zip"
    files = json.loads(paths["baseline"].read_bytes())["files"]
    with zipfile.ZipFile(archive) as sources:
        for name in review["changedFiles"]:
            files[name] = digest(sources.read(name))
        frozen_rules = digest(b"".join(sources.read(p.relative_to(ROOT).as_posix()) for p in rules_files(archived=True)))
    if digest(json.dumps(files, sort_keys=True).encode()) != stamp or frozen_rules != old["inputs"]["rulesSha256"]:
        raise ValueError("Frozen source fingerprint or tree rules do not match the review")
    for site in ("winter", "basin"):
        if old["sites"][site]["after"]["stats"]["maskCanopy"] != review["forestComparison"][site]["after"]:
            raise ValueError("Reference canopy differs from the reviewed simulation")
    return old, dict(reviewSha256=digest(raw), sourceFingerprint=stamp, rulesSha256=frozen_rules,
                     forestSha256=refs["forest"]["sha256"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=FOLDER / "forest.json")
    parser.add_argument("--compare-climate", type=Path, metavar="REVIEW_JSON",
                        help="Use a previous reviewed simulation's after phase as the unchanged baseline")
    args = parser.parse_args()
    if args.compare_climate and (args.output == FOLDER / "forest.json" or args.output.exists()):
        parser.error("--compare-climate requires --output with a new path")
    start = time.monotonic()
    raw = (FOLDER / "blocks.json").read_bytes()
    data = json.loads(raw)
    with tempfile.TemporaryDirectory(prefix="td-forest-") as tmp:
        path = Path(tmp) / "inputs.bin"
        with path.open("wb") as stream:
            inputs = prepare(stream, data)
        inputs["inputSha256"] = digest(path.read_bytes())
        if args.compare_climate:
            previous, reference = climate_reference(args.compare_climate, data, digest(raw), inputs)
        rows, inputs["rulesSha256"] = simulate(Path(tmp), path, current_only=bool(args.compare_climate))
    palette = list(previous["palette"]) if args.compare_climate else []
    sites = {}
    if args.compare_climate:
        for name in ("winter", "basin"):
            sites[name] = dict(before=previous["sites"][name]["after"])
            print(name, "before (reference)", sites[name]["before"]["stats"])
    for row in rows:
        if row.startswith("{"):
            stats = json.loads(row)
            site, phase = stats.pop("site"), stats.pop("phase")
            print(site, phase, stats)
            view = dict(leaves=[], logs=[], stats=stats)
            sites.setdefault(site, {})[phase] = view
            continue
        index, y, material = row.split()
        name = "minecraft:" + material
        if name not in palette:
            palette.append(name)
        i, height = int(index), int(y)
        if not 0 <= i < data["size"]**2 or height <= data["sites"][site]["new"]["ground"][i]:
            raise ValueError(f"Invalid tree coordinate: {site} {i} {height}")
        view["logs" if name.endswith("_log") else "leaves"].extend([i, height, palette.index(name)])
    if set(sites) != {"winter", "basin"} or any(set(p) != {"before", "after"} for p in sites.values()):
        raise ValueError("Incomplete forest comparison")
    if not args.compare_climate and not matches_winter_goal(sites):
        print("경고. 겨울 숲 증가와 강풍 지대·분지 보존 목표를 모두 충족하지 못했습니다. "
              "검토용 결과는 저장합니다.", file=sys.stderr)
    out = dict(schema=1, kind="independent-forest-simulation", seed=data["seed"], size=data["size"],
               blocksSha256=digest(raw), inputs=inputs, ground="new", palette=palette, sites=sites)
    if args.compare_climate:
        out.update(kind="regional-climate-forest-comparison", reference=reference)
    if args.output.exists() and json.loads(args.output.read_bytes()).get("kind") != out["kind"]:
        raise ValueError(f"Not a simulation output: {args.output}")
    encoded = json.dumps(out, separators=(",", ":"), allow_nan=False)
    with args.output.open("x" if args.compare_climate else "w", encoding="utf-8") as stream:
        stream.write(encoded)
    print(args.output, "seconds", round(time.monotonic() - start, 2))


if __name__ == "__main__":
    main()
