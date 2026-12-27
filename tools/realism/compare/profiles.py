"""Compare paired side-view terrain transects in two finished, saved worlds.

Y is an occupied block coordinate, not a fractional slab/snow height. Water
and ice count as visible terrain. The model surface is the native bed raised
to sea level, before block detail, rivers, wetland shaping and decoration.
"""
from __future__ import annotations

import argparse
from collections import Counter
import gzip
import hashlib
import json
import math
from pathlib import Path
import struct
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.biome_iteration.measure import SavedWorld, WATER, nbt_fields

RANGES = ROOT / "build/realism/ranges"
GEN = ("Data", "WorldGenSettings")
BIOME = GEN + ("dimensions", "minecraft:overworld", "generator", "biome_source")
NATURAL = set("""
stone deepslate andesite granite diorite tuff calcite dripstone_block basalt smooth_basalt
blackstone grass_block dirt dirt_path rooted_dirt coarse_dirt podzol mycelium moss_block
mud packed_mud muddy_mangrove_roots clay gravel sand red_sand sandstone red_sandstone
terracotta ice packed_ice blue_ice frosted_ice powder_snow snow_block obsidian
magma_block smooth_sandstone smooth_red_sandstone farmland
""".split())
ROCK = set("asurine crimsite limestone ochrum scoria scorchia veridium".split())


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def world_path(run, profile, seed):
    run = Path(run)
    world = run if (run / "level.dat").is_file() else run / "saves/chunk-profile"
    if world != run:
        receipt = read(run / "receipt.json")
        if receipt.get("status") != "success" or receipt.get("biomeVisualReviewSaveFlushed") is not True:
            raise ValueError(f"Photo world did not finish saving: {run}")
    level = nbt_fields(gzip.decompress((world / "level.dat").read_bytes()))
    settings = nbt_fields(gzip.decompress((world / "data/terrain_diffusion_world_settings.dat").read_bytes()))
    actual = (level[GEN + ("seed",)][-1], settings[("data", "scale")][-1],
              level.get(BIOME + ("natural_biomes",), (0,))[-1],
              level.get(BIOME + ("biome_profile",), (1,))[-1])
    if actual != (int(seed), 1, 1, profile):
        raise ValueError(f"Expected seed {seed}, scale 1, natural profile {profile}, got {actual}: {world}")
    return world


def line(sight):
    """One column per dominant-axis block from the exact fixed camera centre."""
    x, z = sight["x"] + .5, sight["z"] + .5
    dx, dz = sight["target"][0] - x, sight["target"][2] - z
    length = math.hypot(dx, dz)
    if not math.isfinite(length) or not 0 < length <= 1024:
        raise ValueError(f"Invalid camera line: {sight['id']}")
    steps = math.ceil(max(abs(dx), abs(dz)))
    points = [(math.floor(x + dx * i / steps), math.floor(z + dz * i / steps),
               round(length * i / steps, 4)) for i in range(steps * 6 // 5 + 1)]
    return steps, points


def natural(name):
    mod, _, material = name.partition(":")
    if mod == "minecraft":
        return material in NATURAL or material.endswith(("_ore", "_terracotta")) and "glazed" not in material
    if mod == "create":
        return material in ROCK
    if mod == "immersive_weathering":
        return material.endswith("_dirt") or material in {"silt", "loam", "sandy_dirt"}
    return mod == "terrain_slabs" and material.endswith("_slab")


def surface(world, x, z):
    """Read finished section palettes only. Exclude plants, logs and built blocks.

    A structure made of natural blocks can remain indistinguishable from rock.
    Thin snow must touch the ground, so snow on a canopy/roof does not count.
    """
    sections = world._chunk(x >> 4, z >> 4)
    for section in sorted(sections, reverse=True):
        palette, values = sections[section]
        index = (z & 15) * 16 + (x & 15)
        for row in range(15, -1, -1):
            name, _ = palette[values[row * 256 + index]]
            y = section * 16 + row
            if name in WATER:
                return y, "minecraft:water"
            if natural(name):
                return y, name
            if name in {"minecraft:snow", "minecraft:cobblestone", "minecraft:mossy_cobblestone"}:
                support = world.state(x, y - 1, z)
                if support and natural(support[0]):
                    return y, name
    return None, None


def model_line(folder, hashes, window, profile, points):
    name = f"{window['name']}-{profile}.f32"
    size = window["size"]
    raw = (folder / name).read_bytes()
    if len(raw) != size * size * 4 or hashlib.sha256(raw).hexdigest() != hashes[name]:
        raise ValueError(f"Changed model data: {name}")
    result = []
    for x, z, _ in points:
        col, row = x - window["x"], z - window["z"]
        if not (0 <= col < size and 0 <= row < size):
            result.append(None)
            continue
        meters, = struct.unpack_from(">f", raw, 4 * (row * size + col))
        if not math.isfinite(meters):
            raise ValueError(f"Invalid model height in {name}")
        result.append(62 + math.floor(max(0., meters) / 30))
    return result


def summary(samples, model, paired):
    y = [y for y, _ in samples]
    materials = [material for _, material in samples]
    low = min((y[i] for i in paired), default=None)
    high = max((y[i] for i in paired), default=None)
    errors = [abs(y[i] - model[i]) for i in paired if model[i] is not None]
    return dict(y=y, surface=materials, modelY=model, count=len(paired), min=low, max=high,
                relief=high - low if paired else None,
                surfaces=dict(Counter(materials[i] for i in paired).most_common()),
                modelCount=len(errors), mae=round(sum(errors) / len(errors), 3) if errors else None)


def compare(before, after, ranges=RANGES):
    ranges = Path(ranges)
    folder = ranges / "candidate"
    plan, report = read(folder / "plan.json"), read(ranges / "candidate-summary.json")
    run = (folder / "run.json").read_bytes()
    if report["plan"] != plan or report["input"] != hashlib.sha256(run).hexdigest():
        raise ValueError("The candidate summary does not match its plan and run")
    hashes = json.loads(run)["results"]
    windows = {w["name"]: w for w in plan["terrain"]}
    worlds = [SavedWorld(world_path(path, p, plan["seed"])) for path, p in ((before, 1), (after, 3))]
    sites = {}
    for sight, name in zip(read(ranges / "sights.json"), read(ranges / "criteria.json")["peakNames"], strict=True):
        target, points = line(sight)
        samples = [[surface(world, x, z) for x, z, _ in points] for world in worlds]
        paired = [i for i in range(len(points)) if all(side[i][0] is not None for side in samples)]
        # Keep gaps explicit, trimming only the unsaved tail past the target.
        stop = max(target, paired[-1] if paired else 0) + 1
        points = points[:stop]
        site = dict(window=name, targetDistance=points[target][2], targetIndex=target,
                    x=[p[0] for p in points], z=[p[1] for p in points], distance=[p[2] for p in points])
        for side, p, actual in zip(("before", "after"), (1, 3), samples, strict=True):
            model = model_line(folder, hashes, windows[name], p, points)
            site[side] = summary(actual[:stop], model, paired)
        sites[sight["id"]] = site
    if not all(w.stable() for w in worlds):
        raise ValueError("A region changed while reading. Use finished worlds only.")
    return dict(sites=sites, scale=1, seed=str(plan["seed"]), modelRunSha256=report["input"],
                regionHashes={k: w.hashes for k, w in zip(("before", "after"), worlds)})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", required=True, type=Path)
    parser.add_argument("--after", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--ranges", type=Path, default=RANGES)
    args = parser.parse_args()
    data = compare(args.before, args.after, args.ranges)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8") as output:
        json.dump(data, output, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    for key, site in data["sites"].items():
        print(key, site["before"]["count"], site["before"]["relief"], site["after"]["relief"])


if __name__ == "__main__":
    main()
