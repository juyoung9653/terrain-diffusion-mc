"""Read-only plan-view evidence for the two remaining November marsh outlines.

The previous bank report intentionally counts only faces two or more blocks high.
That is the right test for cliffs, but it cannot see a *low* one-block grass
ledge that ends as a square inlet.  This script measures only exposed water-to-
natural-soil edges and records collinear low ledges plus paired, parallel ledges.
It never infers water from waterlogged plants or foliage.
"""
from __future__ import annotations

import argparse
from collections import deque
import json
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from marsh_bank_relief import column
from measure import SavedWorld

OUTLINE_SITES = {
    # The small branch against the main sheet, immediately beside screenshot 1.
    "river-notch-outline": (657, 460, 674, 477),
    # The two parallel low ledges and square opening from screenshot 4.
    "swamp-mouth-outline": (899, -44, 916, -26),
}
MOUTH_PROFILE = {"x0": 896, "x1": 908, "z0": -45, "z1": -22, "anchorZ": -33}
MIN_LEDGE_RUN = 4
MIN_PARALLEL_OVERLAP = 3


def intervals(values: list[int]) -> list[tuple[int, int]]:
    if not values:
        return []
    result = []
    start = previous = values[0]
    for value in values[1:] + [None]:
        if value is not None and value == previous + 1:
            previous = value
            continue
        result.append((start, previous))
        if value is not None:
            start = previous = value
    return result


def shoreline_runs(cells: dict[tuple[int, int], dict], *, same_facing: bool = False) -> list[dict]:
    """Return only internal, low, natural-soil shoreline runs.

    An edge with the adjacent cell outside the sample is not a shoreline fact.
    Grouping includes water level and rise so a stepped height change cannot be
    reported as one smooth edge. The frozen axis-only criterion also sees two
    collinear ledges where the wet side swaps at a corner. Use same_facing for
    the length of the actual continuous face as a complementary diagnostic.
    """
    grouped: dict[tuple[str, int, int, int, str], list[int]] = {}
    for (x, z), wet in cells.items():
        water_y = wet.get("waterTop")
        if water_y is None:
            continue
        for direction, (dx, dz) in (("east", (1, 0)), ("west", (-1, 0)),
                                    ("south", (0, 1)), ("north", (0, -1))):
            dry = cells.get((x + dx, z + dz))
            if not dry or dry.get("waterTop") is not None or not dry.get("groundSoil"):
                continue
            ground = dry.get("groundY")
            if ground is None or not (0 <= ground - water_y <= 1):
                continue
            vertical = direction in ("east", "west")
            orientation = "vertical" if vertical else "horizontal"
            fixed = x + (1 if direction == "east" else 0) if vertical else z + (1 if direction == "south" else 0)
            variable = z if vertical else x
            grouped.setdefault((orientation, fixed, water_y, ground - water_y,
                                direction if same_facing else ""), []).append(variable)
    result = []
    for (orientation, fixed, water_y, rise, facing), values in grouped.items():
        for start, end in intervals(sorted(values)):
            result.append({"orientation": orientation, "fixed": fixed,
                           "from": start, "to": end, "length": end - start + 1,
                           "waterY": water_y, "rise": rise, **({"facing": facing} if facing else {})})
    return sorted(result, key=lambda row: (row["length"], row["orientation"], row["fixed"]), reverse=True)


def paired_ledges(runs: list[dict]) -> list[dict]:
    """Find parallel internal shorelines that make a stair-step/rectangular band."""
    pairs = []
    for index, first in enumerate(runs):
        if first["length"] < MIN_LEDGE_RUN:
            continue
        for second in runs[index + 1:]:
            if (second["length"] < MIN_LEDGE_RUN
                    or second["orientation"] != first["orientation"]
                    or second["waterY"] != first["waterY"]
                    or abs(second["fixed"] - first["fixed"]) > 3):
                continue
            overlap = min(first["to"], second["to"]) - max(first["from"], second["from"]) + 1
            if overlap >= MIN_PARALLEL_OVERLAP:
                pairs.append({"first": first, "second": second, "overlap": overlap,
                              "separation": abs(second["fixed"] - first["fixed"])})
    return pairs


def connected_wet(cells: dict[tuple[int, int], dict]) -> list[list[tuple[int, int]]]:
    remaining = {point for point, value in cells.items() if value.get("waterTop") is not None}
    components = []
    while remaining:
        seed = remaining.pop(); component = {seed}; queue = deque([seed])
        while queue:
            x, z = queue.popleft()
            for point in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
                if point in remaining:
                    remaining.remove(point); component.add(point); queue.append(point)
        components.append(sorted(component))
    return sorted(components, key=len, reverse=True)


def map_rows(cells: dict[tuple[int, int], dict], bounds: tuple[int, int, int, int]) -> list[str]:
    x0, z0, x1, z1 = bounds
    rows = []
    for z in range(z0, z1 + 1):
        text = []
        for x in range(x0, x1 + 1):
            cell = cells[x, z]
            if cell.get("waterTop") is not None:
                text.append("~")
            elif cell.get("groundSoil"):
                text.append(".")
            else:
                text.append("?")
        rows.append(text)
    return ["".join(row) for row in rows]


def site_report(world: SavedWorld, site_id: str, bounds: tuple[int, int, int, int]) -> dict:
    x0, z0, x1, z1 = bounds
    cells = {(x, z): column(world, x, z) for x in range(x0, x1 + 1) for z in range(z0, z1 + 1)}
    if not all(cell.get("readable") for cell in cells.values()):
        raise RuntimeError(f"{site_id} contains unreadable columns")
    runs = shoreline_runs(cells)
    components = connected_wet(cells)
    return {"siteId": site_id, "bounds": list(bounds),
            "legend": {"~": "surface water", ".": "visible natural soil", "?": "other solid or covered"},
            "map": map_rows(cells, bounds),
            "waterComponents": [{"cells": len(component), "bounds": [min(x for x, z in component), min(z for x, z in component), max(x for x, z in component), max(z for x, z in component)]}
                                for component in components],
            "lowShoreRuns": runs,
            "sameFacingLowShoreRuns": shoreline_runs(cells, same_facing=True),
            "pairedLowShoreLedges": paired_ledges(runs),
            "metrics": {"maxLowShoreRun": max((row["length"] for row in runs), default=0),
                        "longLowShoreRuns": sum(row["length"] >= MIN_LEDGE_RUN for row in runs),
                        "pairedLowShoreLedges": len(paired_ledges(runs))}}


def mouth_profile(world: SavedWorld) -> dict:
    rows = {}
    for x in range(MOUTH_PROFILE["x0"], MOUTH_PROFILE["x1"] + 1):
        values = {z: column(world, x, z) for z in range(MOUTH_PROFILE["z0"], MOUTH_PROFILE["z1"] + 1)}
        if not all(cell.get("readable") for cell in values.values()):
            raise RuntimeError(f"unreadable mouth column {x}")
        wet_z = sorted(z for z, cell in values.items() if cell.get("waterTop") is not None)
        anchors = [part for part in intervals(wet_z) if part[0] <= MOUTH_PROFILE["anchorZ"] <= part[1]]
        if len(anchors) != 1:
            raise RuntimeError(f"mouth anchor does not select exactly one water interval at x={x}")
        low, high = anchors[0]
        rows[str(x)] = {"low": low, "high": high, "width": high - low + 1,
                        "waterY": values[MOUTH_PROFILE["anchorZ"]]["waterTop"]}
    return {"bounds": [MOUTH_PROFILE["x0"], MOUTH_PROFILE["z0"], MOUTH_PROFILE["x1"], MOUTH_PROFILE["z1"]],
            "anchorZ": MOUTH_PROFILE["anchorZ"], "rows": rows}


def longest_constant_width_run(profile: dict, width: int) -> int:
    """Longest x-run that is still the same narrow mouth width.

    This intentionally looks only at the fixed anchor component.  A pond may
    contain unrelated water elsewhere in the profile window, but it must not
    hide an unmodified two-wide arm at the photographed mouth.
    """
    run = longest = 0
    for x in sorted(map(int, profile["rows"])):
        if profile["rows"][str(x)]["width"] == width:
            run += 1; longest = max(longest, run)
        else:
            run = 0
    return longest


def report(world_path: Path) -> dict:
    world = SavedWorld(world_path)
    sites = {site_id: site_report(world, site_id, bounds) for site_id, bounds in OUTLINE_SITES.items()}
    profile = mouth_profile(world)
    if world.missing_chunks or world.non_full_chunks or not world.stable():
        raise RuntimeError("world changed or lacks FULL chunks during outline measurement")
    return {"schema": 1, "kind": "marsh-outline", "world": str(world_path.resolve()),
            "sites": sites, "swampMouthProfile": profile, "sourceRegionHashes": world.hashes,
            "criteria": {"minimumLedgeRun": MIN_LEDGE_RUN, "minimumParallelOverlap": MIN_PARALLEL_OVERLAP,
                         "candidateMustChange": "Do not accept only lower faces: reduce long low-shore runs and paired ledges at both sites."}}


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
    print(json.dumps({name: value["metrics"] for name, value in data["sites"].items()}))


if __name__ == "__main__":
    main()
