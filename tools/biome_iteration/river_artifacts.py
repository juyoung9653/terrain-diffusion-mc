"""Read-only inspection of the four December 24 river photo sites in saved FULL chunks.

Pass a chunk-profile run (contains receipt.json and saves/chunk-profile) and repeat
--compare for other runs. Positions are block X,Y,Z. Projected percentages use
the camera pose, standing eye offset and a nominal 70 degree vertical FOV. They
do not test occlusion. Shapes diagnose saved blocks, not the mod that wrote them.
"""
from __future__ import annotations

import argparse
from collections import Counter, deque
import json
import math
from pathlib import Path

from measure import AIR, WATER, SavedWorld
from stream_wetland_check import identity

SITES = {"swamp": (-584, -660), "mouth": (-702, -475),
         "upstream": (-615, -535), "bend": (-707, -435)}
STREAM = "streamsreflowing:stream"
FLUID = WATER | {STREAM, "minecraft:flowing_water"}
PLANTS = {"short_grass", "tall_grass", "fern", "large_fern", "sugar_cane", "cattail",
          "bushy_grass", "medium_grass", "lily_pad", "poppy", "dandelion", "vine", "reeds",
          "dead_bush", "cornflower", "snow", "small_dripleaf", "big_dripleaf", "big_dripleaf_stem"}
SOIL = {"dirt", "mud", "grass_block", "rooted_dirt", "coarse_dirt", "podzol", "clay",
        "gravel", "sand", "moss_block", "muddy_mangrove_roots"}
ROCK = {"stone", "cobblestone", "mossy_cobblestone", "andesite", "granite", "diorite"}
SIDES = ((1, 0), (0, 1), (-1, 0), (0, -1))
LOW, HIGH = 58, 90


def wet(state):
    return state is not None and (state[1] or state[0] in FLUID)


def passable(state):
    # A waterlogged slab can be an actual support. Aquatic vegetation cannot.
    return state is not None and (state[0] in AIR or state[0] in FLUID
                                  or state[0].split(":")[-1] in PLANTS)


def material(state):
    if not state:
        return ""
    name = state[0].split(":")[-1]
    if name.endswith("_slab"):
        name = name.removeprefix("terrain_").removesuffix("_slab")
        if name == "grass":
            name = "grass_block"
    return name


def label(world, pos):
    state = world.state(*pos)
    if state is None:
        return "unknown"
    name = state[0]
    if state[1] and name not in FLUID:
        name += "[waterlogged=true]"
    level = world.fluid_level(*pos) if state[0] in FLUID else None
    return name if level is None else f"{name}[level={level}]"


def projection(camera, pos, fov=70, aspect=16 / 9):
    x, y, z = (v + .5 - camera[key] for v, key in zip(pos, "xyz"))
    y -= 1.62
    yaw, pitch = map(math.radians, (camera["yaw"], camera["pitch"]))
    forward = -x * math.sin(yaw) + z * math.cos(yaw)
    right = -x * math.cos(yaw) - z * math.sin(yaw)
    height = forward * math.sin(pitch) + y * math.cos(pitch)
    depth = forward * math.cos(pitch) - y * math.sin(pitch)
    if depth <= 0:
        return None
    factor = 50 / (depth * math.tan(math.radians(fov / 2)))
    u, v = 50 + right * factor / aspect, 50 - height * factor
    return [round(u, 1), round(v, 1)] if 0 <= u <= 100 and 0 <= v <= 100 else None


def soil_component(world, start, limit=512):
    """Test all six faces, following soil laterally to find attached banks/overhangs."""
    todo, group = deque([start]), {start}
    while todo:
        x, y, z = todo.popleft()
        for dx, dy, dz in ((1, 0, 0), (-1, 0, 0), (0, 0, 1), (0, 0, -1), (0, -1, 0), (0, 1, 0)):
            pos = x + dx, y + dy, z + dz
            if pos in group:
                continue
            state = world.state(*pos)
            if state is None:
                return "unknown", group
            if passable(state):
                continue
            if material(state) not in SOIL:
                return "attached", group
            if len(group) >= limit:
                return "unresolved", group
            group.add(pos)
            todo.append(pos)
    return "detached", group


def water_peak(surface, x, z):
    """A protrusion must rise at least two blocks above water on three sides.

    Keep source, stream, falling fluid, and waterlogged blocks distinct in output.
    This is an anomaly candidate, not a claim that a waterfall is a defect.
    """
    y = surface.get((x, z))
    if not y:
        return None
    drops = []
    for dx, dz in SIDES:
        for step in range(1, 6):
            other = surface.get((x + dx * step, z + dz * step))
            if not other:
                break
            if other > y:
                return None
            if other <= y - 2:
                drops.append(y - other)
                break
    return drops if len(drops) >= 3 else None


def stone_pillar(world, x, y, z):
    # A thin spire continues two levels above an otherwise open water surface.
    if not all(material(world.state(x, y - i, z)) in ROCK for i in (0, 1, 2)):
        return False
    return (passable(world.state(x, y + 1, z))
            and all(passable(world.state(x + dx, y - j, z + dz)) for dx, dz in SIDES for j in (0, 1))
            and sum(wet(world.state(x + dx, y - 2, z + dz)) for dx, dz in SIDES) >= 3)


def connected_tops(peaks):
    remaining = set(peaks)
    groups = []
    while remaining:
        group = [min(remaining)]
        remaining.remove(group[0])
        for x, y, z in group:
            for dx, dz in SIDES:
                other = x + dx, y, z + dz
                if other in remaining:
                    group.append(other)
                    remaining.remove(other)
        groups.append(group)
    return groups


def unsupported_sources(world, surface, detached):
    """Separate exposed sources over falling water from pool edges and cliff waterfalls."""
    candidates = set()
    for (x, z), y in surface.items():
        if not y or world.state(x, y, z)[0] != "minecraft:water" or world.fluid_level(x, y, z) != "0":
            continue
        below = world.state(x, y - 1, z)
        above = world.state(x, y + 1, z)
        if (below and below[0] == "minecraft:water" and world.fluid_level(x, y - 1, z) == "8"
                and passable(above) and not wet(above)):
            candidates.add((x, y, z))

    def open_side(pos):
        if pos in detached or pos in candidates:
            return True
        state = world.state(*pos)
        if not wet(state):
            return passable(state)
        # A stream, another pool, or incoming falling water can feed a waterfall.
        return state[0] == "minecraft:water" and world.fluid_level(*pos) in {"1", "2", "3", "4", "5", "6", "7"}

    unsupported = set()
    for group in connected_tops(candidates):
        if all(open_side((x + dx, y, z + dz)) for x, y, z in group for dx, dz in SIDES):
            unsupported.update(group)
    return candidates, unsupported


def inspect(world, radius):
    area = {(x, z) for cx, cz in SITES.values()
            for x in range(cx - radius, cx + radius + 1)
            for z in range(cz - radius, cz + radius + 1)}
    peaks, pillars, surface, seeds = {}, set(), {}, set()
    for x, z in sorted(area):
        if not world._chunk(x // 16, z // 16):
            continue
        surface[x, z] = 0
        for y in range(HIGH, LOW - 1, -1):
            state = world.state(x, y, z)
            if not state or state[0] in AIR:
                continue
            if wet(state) and not surface[x, z]:
                surface[x, z] = y
            kind = material(state)
            if kind in SOIL and passable(world.state(x, y - 1, z)):
                seeds.add((x, y, z))
            if kind in ROCK and passable(world.state(x, y + 1, z)) and stone_pillar(world, x, y, z):
                pillars.add((x, y, z))
    for (x, z), y in surface.items():
        if y and (drops := water_peak(surface, x, z)):
            peaks[x, y, z] = drops

    groups, visited, others = [], set(), Counter()
    for pos in sorted(seeds):
        if pos in visited:
            continue
        status, group = soil_component(world, pos)
        # The attachment search stops at the first anchor. Count attached bases
        # individually, rather than claiming a component size for a partial walk.
        x, y, z = pos
        if status != "detached":
            adjacent = any(wet(world.state(x + u, h, z + v))
                           for u, v in (*SIDES, (0, 0)) for h in range(y - 1, y + 1))
            others[status + ("Wet" if adjacent else "Dry")] += 1
            continue
        visited.update(group)
        nearby = [(dx * dx + dz * dz, surface.get((x + dx, z + dz)))
                  for x, _, z in group for dx in range(-8, 9) for dz in range(-8, 9)
                  if dx * dx + dz * dz <= 64 and surface.get((x + dx, z + dz))]
        groups.append({"blocks": sorted(group), "nearestWaterXZWithin8": round(math.sqrt(min(nearby)[0]), 2)
                       if nearby else None})
    candidates, unsupported = unsupported_sources(world, surface, visited)
    return {"availableColumns": len(surface), "requestedColumns": len(area), "floatingSoil": groups,
            "soilBlocks": len(visited), "otherUnsupportedBases": others,
            "soilByNearestSite": Counter(min(SITES, key=lambda k: math.dist((x, z), SITES[k]))
                                         for x, _, z in visited),
            "soilMaterial": Counter(label(world, pos) for pos in visited),
            "directlyBelowSoil": Counter(label(world, (x, y - 1, z)) for x, y, z in visited),
            "connectedPeakTops": connected_tops(peaks),
            "waterPeaks": [{"pos": p, "drops": d} for p, d in peaks.items()],
            "sourcesOverFallingWater": sorted(candidates),
            "unsupportedWaterSourceCount": len(unsupported),
            "unsupportedWaterSources": sorted(unsupported),
            "unsupportedSourcesOutsidePeaks": sorted(unsupported - peaks.keys()),
            "stonePillars": sorted(pillars)}, visited | set(peaks) | pillars | candidates


def run(folders, radius, original=None):
    results, worlds, points = {}, {}, set()
    for folder in folders:
        path = folder / "saves/chunk-profile"
        if identity(path) != (-1779240819789092559, 1):
            raise ValueError("Expected the December 24 seed and scale 1")
        if folder.name in worlds:
            raise ValueError("Run names must be unique")
        world = worlds[folder.name] = SavedWorld(path, read_fluid_levels=True)
        results[folder.name], found = inspect(world, radius)
        points.update(found)
    if original:
        if identity(original) != (-1779240819789092559, 1):
            raise ValueError("Original world seed or scale differs")
        worlds["original"] = SavedWorld(original, read_fluid_levels=True)
    for result in results.values():
        blocks = [p for group in result["floatingSoil"] for p in group["blocks"]]
        result["sameSoilPositionsInEachWorld"] = {
            name: Counter(label(world, pos) for pos in blocks) for name, world in worlds.items()}
    receipt = json.loads((folders[0] / "receipt.json").read_bytes())
    cameras = {s["id"] + "/" + i["view"]: i["camera"] for s in receipt["biomeVisualReview"]["sites"]
               for i in s["images"]}
    columns = []
    for x, y, z in sorted(points):
        pos = x, y, z
        photo = {key: uv for key, cam in cameras.items() if (uv := projection(cam, pos))
                 and math.dist((x, z), (cam["x"], cam["z"])) <= 110}
        columns.append({"pos": pos, "projectedPercent": photo,
                        "fromFourBelowThroughOneAbove": {
                            name: [label(world, (x, h, z)) for h in range(y - 4, y + 2)]
                            for name, world in worlds.items()}})
    if not all(w.stable() for w in worlds.values()):
        raise ValueError("Saved region changed during measurement")
    return {"sites": SITES, "radius": radius, "minY": LOW, "maxY": HIGH, "runs": results,
            "cameraRun": folders[0].name, "samples": columns}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--compare", type=Path, action="append", default=[])
    parser.add_argument("--original", type=Path, help="optional original world to read at the identified positions")
    parser.add_argument("--radius", type=int, default=48, choices=range(8, 97), metavar="8..96")
    args = parser.parse_args()
    print(json.dumps(run([args.run, *args.compare], args.radius, args.original), indent=2))
