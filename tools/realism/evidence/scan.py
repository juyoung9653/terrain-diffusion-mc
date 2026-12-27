"""Read stored profile-3 capture chunks. Never opens pictures or writes into a run.

Radius is a Chebyshev distance in chunks from each camera chunk. A LakeSurvey
document is filtered to these windows. A list of selected lake objects, or
repeated --lake=X,Z, also checks centers outside the windows, separately.

Vegetation counts blocks (including wood in structures), not trees. Biome
cells are all saved 4x4x4 samples. Surface biomes are the cells containing
the highest recognized ground or fluid of each column, without biome zoom.
Water includes aquatic plants, excludes waterlogged solids and is separate
from ice. Counts alone cannot attribute a block to a particular generator.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.ecology.compare_saved_vegetation import AIR, WorldReader, is_ground_plant
from tools.realism.compare.profiles import ROCK, WATER, natural, read, world_path

MINERALS = {"terrain-diffusion-mc:" + n for n in ("rock_salt", "native_sulfur", "gypsum")}
CREATE = {"create:" + n for n in ROCK}
ICE = {"minecraft:ice", "minecraft:frosted_ice", "minecraft:packed_ice", "minecraft:blue_ice",
       "terrain_slabs:packed_ice_slab", "terrain_slabs:ice_slab"}
WET = WATER | {"minecraft:bubble_column"}
ORE = re.compile(r"(?:^|_)([a-z0-9]+)_ore(?:_|$)")
GROUPS = ("minerals", "createStone", "oreMaterial", "oreNamespace", "excavatedMaterial",
          "vegetation", "belowZero", "biomeCells", "surfaceBiomes", "surface", "waterY")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fingerprint(values):
    return digest(json.dumps(values, sort_keys=True, separators=(",", ":")).encode())


def snapshot(path):
    raw = path.read_bytes()
    return json.loads(raw.decode("utf-8-sig")), digest(raw)


def provenance(run):
    manifest, manifest_hash = snapshot(run / "input-manifest.json")
    result = read(run / "launch-result.json")
    review = read(run / "receipt.json")["biomeVisualReview"]
    if (manifest["complete"] is not True or result["passed"] is not True or result["exit_code"] != 0
            or result["timed_out"] or review["status"] != "captured"):
        raise ValueError("Expected a successfully completed capture")
    seed = int(manifest["seed"])
    if (int(review["seed"]), review["scale"], review["activeBiomeProfile"]) != (seed, 1, 3):
        raise ValueError("Expected matching profile 3, scale 1 capture metadata")
    world = world_path(run, 3, seed)  # Includes save flush, level.dat and TD settings.
    jars = {k: v["sha256"] for k, v in manifest["files"].items()
            if k.startswith("mods/") and k.lower().endswith(".jar")}
    artifact = manifest["terrain_diffusion_artifact"]
    td = jars.pop("mods/" + artifact["source_filename"])
    if (len(jars) + 1 != manifest["active_mod_jars"] or td != artifact["sha256"]
            or td != review["artifactSha256"]):
        raise ValueError("Runtime mod list or artifact differs from capture")
    relevant = ("create-", "excavatedvariants-", "terralith_", "terrablender-", "greeneries-",
                "immersive-weathering-", "iris-", "voxy-")
    environment = {
        "run": run.name, "seed": str(seed), "scale": 1, "profile": 3,
        "versions": manifest["versions"], "activeJars": len(jars) + 1,
        "otherJarsSha256": fingerprint(jars), "artifactSha256": td,
        "sourceFingerprint": review["sourceFingerprint"],
        "selectedJars": sorted(Path(k).name for k in jars if Path(k).name.lower().startswith(relevant)),
        "riverVersion": manifest["td_surface_rivers"]["version"],
        "manifestSha256": manifest_hash,
    }
    cameras = {(s["id"], s["x"], s["z"]) for s in review["sites"]}
    return world, environment, cameras


def window(sight, radius):
    cx, cz = sight["x"] // 16, sight["z"] // 16
    return {(cx + i, cz + j) for i in range(-radius, radius + 1)
            for j in range(-radius, radius + 1)}


def lake_points(document, explicit, seed, chunks):
    planned = {}
    if isinstance(document, dict):
        if (str(document["seed"]), document["scale"]) != (seed, 1):
            raise ValueError("LakeSurvey seed or scale differs from saved world")
        entries = document["lakes"]
    else:
        entries = document or []
    for row in entries:
        x, z = row["x"], row["z"]
        if type(x) is not int or type(z) is not int:
            raise ValueError("Lake coordinates must be integer blocks")
        if isinstance(document, list) or (x // 16, z // 16) in chunks or (x, z) in explicit:
            planned[x, z] = row.get("waterY")
    for point in explicit:
        planned.setdefault(point, None)
    return planned


def vegetation(name):
    if name.endswith(("_log", "_wood")):
        return "logsAndWood"
    if name.endswith("_leaves"):
        return "leaves"
    if name in {"minecraft:vine", "minecraft:cave_vines", "minecraft:cave_vines_plant"}:
        return "vines"
    if is_ground_plant(name):
        return "groundPlants"
    return None


def ore(name):
    mod, path = name.split(":", 1)
    found = ORE.search(path)
    if found:
        return found[1]
    if mod == "excavated_variants" or path.startswith("ore_"):
        return "other"
    return None


def terrain(name):
    return (name in WET or name in ICE or natural(name) or name in MINERALS or ore(name) is not None
            or name in {"minecraft:lava", "minecraft:bedrock", "minecraft:cobblestone",
                        "minecraft:mossy_cobblestone"})


def tops(chunk):
    """Highest identified natural terrain, ice or water, skipping foliage and thin snow."""
    columns = {}
    for sy, section in sorted(chunk.sections.items(), reverse=True):
        if len(columns) == 256:
            break
        keep = tuple(terrain(n) for n in section.blocks)
        if not any(keep):
            continue
        for col in range(256):
            if col in columns:
                continue
            for row in range(15, -1, -1):
                index = section.block_values[row * 256 + col]
                if keep[index]:
                    columns[col] = (sy * 16 + row, section.blocks[index])
                    break
    return columns


def point_sample(chunk, columns, x, z, expected=None):
    sample = {"x": x, "z": z, "full": chunk is not None}
    if expected is not None:
        sample["plannedWaterY"] = expected
    if chunk is None:
        return sample
    dx, dz = x % 16, z % 16
    y, block = columns.get(dz * 16 + dx, (None, None))
    sample.update(surfaceY=y, block=block)
    if y is None:
        return sample
    sample["biomeCell"] = chunk.biome(dx, y, dz)
    depth = 0
    while chunk.block(dx, y - depth, dz) in WET:
        depth += 1
    sample["waterDepth"] = depth
    if expected is not None:
        sample["blockAtPlannedY"] = chunk.block(dx, expected, dz) if chunk.min_y <= expected <= chunk.max_y else None
    return sample


def counters():
    groups = {name: Counter() for name in GROUPS}
    groups["minerals"].update(dict.fromkeys(MINERALS, 0))
    groups["createStone"].update(dict.fromkeys(CREATE, 0))
    groups["oreMaterial"]["zinc"] = groups["excavatedMaterial"]["zinc"] = 0
    return groups


def count_chunk(chunk, columns, groups, details):
    blocks = Counter()
    for sy, section in chunk.sections.items():
        for idx, count in Counter(section.biome_values).items():
            groups["biomeCells"][section.biomes[idx]] += count
        for idx, count in Counter(section.block_values).items():
            name = section.blocks[idx]
            blocks[name] += count
            if sy < 0:
                kind = ("air" if name in AIR else "water" if name in WET else
                        "lava" if name == "minecraft:lava" else "other")
                groups["belowZero"][kind] += count
    for name, count in blocks.items():
        if name in MINERALS:
            groups["minerals"][name] += count
        if name in CREATE:
            groups["createStone"][name] += count
        if material := ore(name):
            namespace = name.split(":", 1)[0]
            groups["oreMaterial"][material] += count
            groups["oreNamespace"][namespace] += count
            if namespace == "excavated_variants":
                groups["excavatedMaterial"][material] += count
            else:
                details["oreOutsideExcavated"][name] += count
        if kind := vegetation(name):
            groups["vegetation"][kind] += count
            details["vegetationBlocks"][name] += count
    groups["surface"]["unknown"] += 256 - len(columns)
    for col, (y, name) in columns.items():
        groups["surfaceBiomes"][chunk.biome(col % 16, y, col // 16)] += 1
        groups["surface"]["water" if name in WET else "ice" if name in ICE else "other"] += 1
        if name in WET:
            groups["waterY"][y] += 1


def scan(world, sights, radius, planned):
    reader = WorldReader(world)
    details = {"oreOutsideExcavated": Counter(), "vegetationBlocks": Counter()}
    sites, totals = {}, counters()
    seen, full = set(), set()
    for sight in sights:
        name, x, z = sight["id"], sight["x"], sight["z"]
        chunks = window(sight, radius)
        if name in sites or chunks & seen:
            raise ValueError("Duplicate camera or overlapping windows would double-count chunks")
        seen.update(chunks)
        groups, missing = counters(), []
        center = None
        for cx, cz in sorted(chunks):
            chunk = reader.chunk(cx, cz)
            columns = tops(chunk) if chunk is not None else {}
            if (cx, cz) == (x // 16, z // 16):
                center = point_sample(chunk, columns, x, z)
            if chunk is None:
                missing.append([cx, cz])
            else:
                full.add((cx, cz))
                count_chunk(chunk, columns, groups, details)
            reader.chunks.clear()  # Decoded section arrays need not live past one chunk.
        for key in groups:
            totals[key].update(groups[key])
        sites[name] = {"camera": center, "fullChunks": len(chunks) - len(missing),
                       "missingOrNotFull": missing, **groups}
    if not full:
        raise ValueError("No FULL chunks in requested camera windows")
    lakes = []
    for (x, z), expected in sorted(planned.items()):
        chunk = reader.chunk(x // 16, z // 16)
        sample = point_sample(chunk, tops(chunk) if chunk else {}, x, z, expected)
        sample["inCameraWindows"] = (x // 16, z // 16) in seen
        lakes.append(sample)
        reader.chunks.clear()
    if not reader.unchanged():
        raise ValueError("Region files changed during the scan")
    return {"radiusChunks": radius, "requestedChunks": len(seen), "fullChunks": len(full),
            "fullCoordinatesSha256": fingerprint(sorted(full)),
            "regionBytesSha256": fingerprint({p.name: h for p, h in reader.hashes.items()}),
            "sites": sites, "totals": {**totals, **details}, "lakeCenters": lakes}


def parse_point(value):
    x, z = value.split(",")
    return int(x), int(z)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--sights", type=Path, default=ROOT / "tools/realism/fixtures/ranges/sights.json")
    parser.add_argument("--radius", type=int, default=4, help="Chunk radius around each camera, 0–16")
    parser.add_argument("--lakes", type=Path, help="LakeSurvey JSON or list of selected {x,z,waterY?}")
    parser.add_argument("--lake", type=parse_point, action="append", default=[], help="Extra X,Z (repeatable)")
    parser.add_argument("--output", type=Path, help="New JSON path outside the run. Defaults to stdout")
    args = parser.parse_args()
    if not 0 <= args.radius <= 16:
        parser.error("radius must be in 0..16")
    if args.output and (args.output.exists() or args.output.resolve().is_relative_to(args.run.resolve())):
        parser.error("Choose an unused output file outside the capture directory")
    world, environment, cameras = provenance(args.run)
    sights, sights_hash = snapshot(args.sights)
    lakes, lakes_hash = snapshot(args.lakes) if args.lakes else (None, None)
    if any((s["id"], s["x"], s["z"]) not in cameras for s in sights):
        parser.error("Camera coordinates differ from capture receipt")
    chunks = {c for s in sights for c in window(s, args.radius)}
    planned = lake_points(lakes, args.lake, environment["seed"], chunks)
    report = {"schema": 1, "environment": environment, "sightsSha256": sights_hash,
              "lakesSha256": lakes_hash,
              **scan(world, sights, args.radius, planned)}
    text = json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True, allow_nan=False)
    if args.output:
        with args.output.open("x", encoding="utf-8") as f:
            f.write(text + "\n")
        print(f"{args.output}: {report['fullChunks']}/{report['requestedChunks']} FULL, "
              f"{len(planned)} lake centers")
    else:
        print(text)


if __name__ == "__main__":
    main()
