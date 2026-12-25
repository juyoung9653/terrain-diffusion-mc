"""Compare saved FULL river beds and one-block banks on the same seed, scale and chunks.

Pass a settled Streams probe's world directory, optionally with --compare OLD_WORLD.
Use --reported-sites for the December 24 client windows without a server tick claim.
Surface water includes aquatic plants and Streams 2 blocks. Waterlogged solid slabs
are bed material. A narrow dry divider is a candidate for inspection, not proof of
an incorrect watercourse. The initial column CSV is observational context only.
"""
from __future__ import annotations

import argparse
from collections import Counter
import csv
import gzip
import hashlib
import json
from pathlib import Path

from measure import AIR, WATER, SavedWorld, nbt_fields

WET = WATER | {"streamsreflowing:stream", "minecraft:flowing_water"}
BANK = {"minecraft:" + name for name in ("grass_block", "mud", "dirt", "coarse_dirt",
                                         "rooted_dirt", "clay", "sand", "gravel")}
SOFT = AIR | {"minecraft:short_grass", "minecraft:tall_grass", "minecraft:fern", "minecraft:sugar_cane"}
SITES = {
    "reedMarsh": ((-702, -475), [(-705, -475), (-702, -475), (-712, -475), (-714, -475)]),
    "swampContact": ((-586, -642), [(-584, -661), (-584, -660), (-584, -659),
                                    (-583, -633), (-582, -633), (-581, -633), (-571, -657), (-586, -642)]),
}


def identity(path):
    def read(file, key):
        return nbt_fields(gzip.decompress((path / file).read_bytes()))[key][3]
    return (read("level.dat", ("Data", "WorldGenSettings", "seed")),
            read("data/terrain_diffusion_world_settings.dat", ("data", "scale")))


def cohort(world):
    proof = json.loads((world.parent / "validation-evidence.json").read_bytes())
    receipt = (world / "td-streams-probe.jsonl").read_bytes()
    if (proof["success"] is not True or proof["processExit"] != 0 or proof["probeStatus"] != "success"
            or hashlib.sha256(receipt).hexdigest() != proof["receiptSha256"]):
        raise ValueError("A matching successful probe result is required")
    rows = [json.loads(line) for line in receipt.splitlines()]
    settled, = [r for r in rows if r["event"] == "native_water_settled"]
    ticks = int(settled["endTick"]) - int(settled["startTick"])
    chunks = [tuple(map(int, r["chunk"].split(","))) for r in rows if r["event"] == "chunk"]
    if (not chunks or ticks < 100 or settled["status"] != "passed"
            or len(chunks) != len(set(chunks)) or len(chunks) != int(settled["selectedChunks"])
            or len(chunks) != int(settled["tickableChunks"])):
        raise ValueError("Expected complete coverage of settled chunks for at least 100 ticks")
    sea, = {int(r["seaLevel"]) for r in rows if r["event"] == "chunk"}
    return chunks, sea, ticks


def column(world, x, z, minimum, highest):
    """Find the highest water column from the lower survey limit and its direct support."""
    for y in range(highest, minimum - 1, -1):
        state = world.state(x, y, z)
        if not state or state[0] not in WET:
            continue
        bed = y - 1
        while (support := world.state(x, bed, z)) and support[0] in WET:
            bed -= 1
        if not support:
            raise ValueError(f"Missing support at {x},{bed},{z}")
        return y, bed, support[0]
    return None


def dividers(world, cells):
    """Find a single natural dry cap between two waters differing by exactly one block."""
    found = set()
    for (x, z), value in cells.items():
        if value is not None:
            continue
        for dx, dz in ((1, 0), (0, 1)):
            a, b = cells.get((x - dx, z - dz)), cells.get((x + dx, z + dz))
            if not a or not b or abs(a[0] - b[0]) != 1:
                continue
            y = max(a[0], b[0])
            cap = world.state(x, y, z)
            above = world.state(x, y + 1, z)
            if (cap and cap[0] in BANK and not cap[1] and above and not above[1]
                    and above[0] in SOFT):
                found.add((x, y, z))
    return found


def scan(path, chunks, minimum, bounds=None, controls=()):
    world = SavedWorld(path, read_fluid_levels=True)
    cells = {}
    for cx, cz in chunks:
        sections = world._chunk(cx, cz)
        if not sections:
            raise ValueError(f"Missing or non-FULL chunk {cx},{cz} in {path}")
        highest = 16 * max(sections) + 15
        for x in range(cx * 16, cx * 16 + 16):
            for z in range(cz * 16, cz * 16 + 16):
                if bounds and not (bounds[0] <= x <= bounds[2] and bounds[1] <= z <= bounds[3]):
                    continue
                cells[x, z] = column(world, x, z, minimum, highest)
    grass = {(x, bed[1], z) for (x, z), bed in cells.items() if bed and bed[2] == "minecraft:grass_block"}
    banks = dividers(world, cells)
    summary = {"fullChunks": len(chunks), "regionHashes": world.hashes,
               "waterColumns": sum(bool(v) for v in cells.values()),
               "surfaceBlocks": Counter(world.state(x, v[0], z)[0] for (x, z), v in cells.items() if v),
               "surfaces": Counter(v[0] for v in cells.values() if v),
               "bedMaterials": Counter(v[2] for v in cells.values() if v),
               "grassBeds": len(grass), "grassExamples": sorted(grass)[:8],
               "aboveGrass": Counter(f"{world.state(x, y + 1, z)[0]}@{world.fluid_level(x, y + 1, z)}"
                                     for x, y, z in grass),
               "dryDividerCandidates": len(banks), "dividerExamples": sorted(banks)[:8]}
    if controls:
        summary["controlsY60to69"] = {
            f"{x},{z}": [world.state(x, y, z)[0] for y in range(60, 70)] for x, z in controls}
    if not world.stable():
        raise ValueError(f"Region data changed during scan: {path}")
    return summary, cells, grass, banks


def check(path, compare=None, site=None):
    seed, scale = identity(path)
    bounds, controls = None, ()
    if site:
        if (seed, scale) != (-1779240819789092559, 1):
            raise ValueError("Reported windows require the December 24 seed and scale 1")
        (x, z), controls = SITES[site]
        bounds = (x - 24, z - 24, x + 23, z + 23)
        chunks = [(cx, cz) for cx in range(bounds[0] // 16, bounds[2] // 16 + 1)
                  for cz in range(bounds[1] // 16, bounds[3] // 16 + 1)]
        sea, ticks = 63, None
    else:
        chunks, sea, ticks = cohort(path)
    minimum = 60  # Include below-sea channels in both versions, also follow the full bed below this Y.
    current, cells, grass, banks = scan(path, chunks, minimum, bounds, controls)
    result = {"seed": seed, "scale": scale, "seaLevel": sea, "minimumWaterY": minimum, "settledTicks": ticks,
              "chunks": chunks, "saved": current}
    # A pre-settlement water height cannot establish the block that was underneath it.
    if site:
        result["bounds"] = bounds
    else:
        initial = {}
        for cx, cz in chunks:
            source = path / f"td-streams-probe-columns-{cx}-{cz}.csv"
            if source.is_file():
                with source.open(encoding="utf-8", newline="") as stream:
                    for row in csv.DictReader(stream):
                        initial[int(row["x"]), int(row["z"])] = int(row["topWaterY"])
        current["grassWithInitialWaterBelowBedOrAbsent"] = sum(
            (x, z) in initial and initial[x, z] < y for x, y, z in grass)
        current["grassWithoutInitialSnapshot"] = sum((x, z) not in initial for x, _, z in grass)
    if compare:
        if identity(compare) != (seed, scale):
            raise ValueError("Seed or TD scale differs, use separate reports")
        old, previous, old_grass, old_banks = scan(compare, chunks, minimum, bounds, controls)
        result["reference"] = old
        result["sameCoordinates"] = {
            "newGrassBeds": len(grass - old_grass), "formerGrassBeds": len(old_grass - grass),
            "formerGrassStillWet": sum(cells[x, z] is not None for x, _, z in old_grass - grass),
            "newDividerCandidates": len(banks - old_banks), "formerDividerCandidates": len(old_banks - banks),
            "formerDividersNowWet": sum(cells[x, z] is not None for x, _, z in old_banks - banks),
            "waterLost": sum(bool(v) and not cells[k] for k, v in previous.items()),
            "waterGained": sum(not v and bool(cells[k]) for k, v in previous.items()),
            "waterAndBedLevelsUnchanged": sum(bool(v and cells[k] and v[:2] == cells[k][:2])
                                               for k, v in previous.items())}
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    parser.add_argument("--compare", type=Path)
    parser.add_argument("--reported-sites", action="store_true", help="fixed 48x48 client windows and controls")
    args = parser.parse_args()
    report = ({s: check(args.world, args.compare, s) for s in SITES}
              if args.reported_sites else check(args.world, args.compare))
    print(json.dumps(report, ensure_ascii=False, indent=2))
