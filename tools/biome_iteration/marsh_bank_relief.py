"""Read-only physical review for narrow marsh channels and their dry banks.

The report deliberately measures a *face*, rather than the highest block in a
column.  Leaves, vines, reeds, and a tree canopy are ignored.  A candidate bank
must be soil with a horizontal neighbour containing exposed surface water at the
same Y, which prevents an overhang or nearby vegetation from becoming a bank.
"""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from measure import SavedWorld

WATER = {"minecraft:water", "minecraft:flowing_water", "streamsreflowing:stream"}
SOFT = ("air", "short_grass", "tall_grass", "fern", "flower", "vine", "bush",
        "sapling", "lily_pad", "sugar_cane", "seagrass", "kelp", "moss_carpet",
        "propagule", "reed", "cattail", "rush", "leaves")
SOIL = ("dirt", "grass_block", "mud", "sand", "gravel", "clay", "podzol",
        "mycelium", "peat", "silt", "loam")
SITES = {
    "reported-river-notch": (657, 460, 674, 477),
    "reported-straight-bank": (919, -155, 936, -137),
    "reported-mud-lip": (922, -168, 938, -151),
    "reported-swamp-mouth": (899, -44, 916, -26),
    # Previously verified marsh outlet.
    "control-fixed-outlet": (560, 204, 584, 236),
}
CROSS_SECTIONS = {
    # Screenshot 2: a low coarse-dirt trench remains between the dry bank and
    # the pond lip. It is deliberately a transverse profile, not a claim that
    # every low dry cell belongs to the same water body.
    "reported-straight-bank-trough": {"z": -146, "x0": 926, "x1": 933,
                                        "troughX": 928, "lipX": 929, "pondX": 930},
    "control-fixed-outlet-transverse": {"z": 224, "x0": 568, "x1": 575,
                                         "troughX": 0, "lipX": 0, "pondX": 0},
}


def block_name(state: tuple[str, bool] | None) -> str:
    return "" if state is None else state[0]


def is_water(state: tuple[str, bool] | None) -> bool:
    # A waterlogged solid is not a fluid column. In particular, treating every
    # waterlogged block as water incorrectly lifts the visible water surface.
    return state is not None and state[0] in WATER


def is_soft(state: tuple[str, bool] | None) -> bool:
    name = block_name(state).removeprefix("minecraft:")
    return not name or name in SOFT or name.endswith("_leaves")


def is_soil(state: tuple[str, bool] | None) -> bool:
    name = block_name(state).removeprefix("minecraft:")
    # Slabs, bricks and other material variants can visually sit over a natural
    # column, but are not the terrain surface used by this measurement.
    return "slab" not in name and "brick" not in name and any(name == part or name.endswith("_" + part)
                                                               for part in SOIL)


def water_surface(states: dict[int, tuple[str, bool] | None]) -> int | None:
    """Top direct fluid block that is visible through air or aquatic plants."""
    for y in sorted(states, reverse=True):
        if is_water(states[y]):
            return y
        if not is_soft(states[y]):
            break  # A cave can contain air between its roof and its pool.
    return None


def visible_soil_top(states: dict[int, tuple[str, bool] | None], low: int, high: int) -> int | None:
    for y in range(high, low - 1, -1):
        if not is_soil(states[y]):
            continue
        if all(is_soft(states[above]) for above in range(y + 1, high + 1)):
            return y
    return None


def column(world: SavedWorld, x: int, z: int, low: int = 54, high: int = 92) -> dict:
    states = {y: world.state(x, y, z) for y in range(low, high + 1)}
    if any(value is None for value in states.values()):
        return {"readable": False}
    surface = water_surface(states)
    ground = visible_soil_top(states, low, high)
    return {"readable": True, "waterTop": surface, "groundY": ground,
            "groundBlock": block_name(states[ground]) if ground is not None else None,
            "groundSoil": is_soil(states[ground]) if ground is not None else False,
            "states": states}


def longest_runs(points: set[tuple[int, int]], axis: str) -> list[dict]:
    groups: dict[int, list[int]] = {}
    for x, z in points:
        fixed, variable = (x, z) if axis == "northSouth" else (z, x)
        groups.setdefault(fixed, []).append(variable)
    result = []
    for fixed, values in groups.items():
        values.sort(); start = previous = values[0]
        for value in values[1:] + [None]:
            if value is not None and value == previous + 1:
                previous = value; continue
            if previous - start + 1 >= 2:
                result.append({"axis": axis, "fixed": fixed, "from": start,
                               "to": previous, "length": previous - start + 1})
            if value is not None: start = previous = value
    return result


def review(world: SavedWorld, name: str, bounds: tuple[int, int, int, int]) -> dict:
    x0, z0, x1, z1 = bounds
    cells = {(x, z): column(world, x, z) for z in range(z0, z1 + 1)
             for x in range(x0, x1 + 1)}
    faces = []
    for (x, z), dry in cells.items():
        if not dry.get("groundSoil") or dry["groundY"] is None or dry.get("waterTop") is not None:
            continue
        for direction, (dx, dz) in {"west": (-1, 0), "east": (1, 0),
                                    "north": (0, -1), "south": (0, 1)}.items():
            water = cells.get((x + dx, z + dz))
            if water is None or water.get("waterTop") is None:
                continue
            # A bank face must be beside an exposed surface, not deep/capped
            # water, and the dry column must remain real terrain down to it.
            rise = dry["groundY"] - water["waterTop"]
            surface_y = water["waterTop"]
            terrain_face = all(is_soil(dry["states"][y]) for y in range(surface_y, dry["groundY"] + 1))
            if rise < 1 or not terrain_face:
                continue
            faces.append({"x": x, "z": z, "direction": direction,
                          "groundY": dry["groundY"], "waterY": water["waterTop"],
                          "rise": rise, "block": dry["groundBlock"]})
    high = [face for face in faces if face["rise"] >= 2]
    # A run preserves side and height: a long straight wall must be visibly one wall.
    runs = []
    for direction in ("west", "east", "north", "south"):
        for rise in sorted({face["rise"] for face in high}):
            points = {(face["x"], face["z"]) for face in high
                      if face["direction"] == direction and face["rise"] == rise}
            if points:
                axis = "northSouth" if direction in ("west", "east") else "eastWest"
                runs.extend([{**run, "direction": direction, "rise": rise}
                             for run in longest_runs(points, axis)])
    runs.sort(key=lambda run: (run["length"], run["rise"]), reverse=True)
    # An isolated soil tip has water on 3+ horizontal sides, at its own surface level.
    tips = []
    for (x, z), dry in cells.items():
        if not dry.get("groundSoil") or dry.get("groundY") is None:
            continue
        touching = [face for face in faces if face["x"] == x and face["z"] == z]
        if len(touching) >= 3:
            tips.append({"x": x, "z": z, "groundY": dry["groundY"],
                         "waterFaces": len(touching), "maxRise": max(face["rise"] for face in touching)})
    # A pit is one dry soil column at least one block lower than 3+ dry soil neighbours.
    pits = []
    for (x, z), cell in cells.items():
        if not cell.get("groundSoil") or cell.get("groundY") is None or cell.get("waterTop") is not None:
            continue
        neighbours = [cells.get((x + dx, z + dz)) for dx, dz in ((-1, 0), (1, 0), (0, -1), (0, 1))]
        soil = [other for other in neighbours if other and other.get("groundSoil") and other.get("waterTop") is None]
        if len(soil) >= 3 and all(other["groundY"] >= cell["groundY"] + 2 for other in soil):
            pits.append({"x": x, "z": z, "groundY": cell["groundY"], "neighbours": len(soil)})
    glyphs = []
    for z in range(z0, z1 + 1):
        row = []
        for x in range(x0, x1 + 1):
            cell = cells[x, z]
            if cell.get("waterTop") is not None: row.append("~")
            elif any(tip["x"] == x and tip["z"] == z for tip in tips): row.append("T")
            elif any(face["x"] == x and face["z"] == z and face["rise"] >= 2 for face in faces): row.append("#")
            elif cell.get("groundSoil"): row.append(".")
            else: row.append("?")
        glyphs.append("".join(row))
    return {"siteId": name, "bounds": list(bounds), "legend": {"~": "surface water", ".": "visible soil ground", "#": "continuous soil face 2+ blocks above adjacent surface water", "T": "soil tip touching 3+ water faces", "?": "non-soil/unreadable"},
            "faces": {"all": len(faces), "riseHistogram": dict(sorted(Counter(face["rise"] for face in faces).items())),
                      "highExamples": high[:100], "straightRuns": runs[:30]},
            "soilTips": tips, "dryPits": pits, "map": glyphs}


def transverse(world: SavedWorld, name: str, spec: dict) -> dict:
    z = spec["z"]
    columns = []
    for x in range(spec["x0"], spec["x1"] + 1):
        data = column(world, x, z)
        columns.append({"x": x, "waterTop": data.get("waterTop"), "groundY": data.get("groundY"),
                        "groundBlock": data.get("groundBlock")})
    points = {row["x"]: row for row in columns}
    trough = None
    if spec["troughX"]:
        centre, lip, pond = (points[spec[key]] for key in ("troughX", "lipX", "pondX"))
        trough = {"x": spec["troughX"], "groundY": centre["groundY"],
                  "lipX": spec["lipX"], "lipGroundY": lip["groundY"],
                  "lowerThanLip": centre["groundY"] is not None and lip["groundY"] is not None
                                   and centre["groundY"] < lip["groundY"],
                  "pondWaterY": pond["waterTop"],
                  "passes": centre["groundY"] is not None and pond["waterTop"] is not None
                            and centre["groundY"] >= pond["waterTop"] - 1}
    return {"sectionId": name, "z": z, "columns": columns, "trough": trough}


def report(world_path: Path) -> dict:
    world = SavedWorld(world_path)
    sites = {name: review(world, name, bounds) for name, bounds in SITES.items()}
    sections = {name: transverse(world, name, spec) for name, spec in CROSS_SECTIONS.items()}
    if world.missing_chunks or world.non_full_chunks or not world.stable():
        raise RuntimeError("world changed or lacks FULL chunks during measurement")
    return {"schema": 1, "kind": "marsh-bank-relief", "world": str(world_path.resolve()),
            "sites": sites, "transverseSections": sections, "sourceRegionHashes": world.hashes}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--world", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.output.exists() or args.output.resolve().is_relative_to(args.world.resolve()):
        parser.error("output must be a new file outside the measured world")
    data = report(args.world)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({name: {"highFaces": sum(count for rise, count in site["faces"]["riseHistogram"].items()
                                                    if int(rise) >= 2),
                             "tips": len(site["soilTips"])} for name, site in data["sites"].items()}))


if __name__ == "__main__":
    main()
