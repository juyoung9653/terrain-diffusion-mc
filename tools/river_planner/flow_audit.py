"""Compare finite D8 and multi-direction drainage on an exported TD DEM or native column census."""
import argparse
import csv
import heapq
import json
import math
from pathlib import Path


def read_grid(path, window):
    if path.suffix.lower() == ".json":
        rows = json.loads(path.read_text(encoding="utf-8"))["columns"]
    else:
        with path.open(encoding="utf-8-sig", newline="") as stream:
            rows = list(csv.DictReader(stream))
    cells = {}
    for row in rows:
        x, z = int(row["x"]), int(row["z"])
        if window and not (window[0] <= x <= window[2] and window[1] <= z <= window[3]):
            continue
        if (x, z) in cells:
            raise ValueError(f"Duplicate cell at {x},{z}")
        ground = float(row["groundY"] if "groundY" in row else row["ground"])
        runoff = float(row.get("runoff", 1))
        if not math.isfinite(ground) or not math.isfinite(runoff) or runoff < 0:
            raise ValueError(f"Invalid ground or runoff at {x},{z}")
        if "ocean" in row:
            if str(row["ocean"]).lower() not in ("true", "false"):
                raise ValueError(f"Invalid ocean flag at {x},{z}")
            ocean = str(row["ocean"]).lower() == "true"
        else:
            ocean = "ocean" in row["biome"] and float(row["waterDepth"]) > 0
        cells[x, z] = ground, runoff, ocean
    xs = sorted({x for x, _ in cells})
    zs = sorted({z for _, z in cells})
    if not cells or len(xs) * len(zs) != len(cells):
        raise ValueError("Select a single, complete rectangular window")
    steps = {b - a for axis in (xs, zs) for a, b in zip(axis, axis[1:])}
    if len(steps) > 1:
        raise ValueError("DEM cells must form a uniformly spaced square grid")
    spacing = next(iter(steps), 1)
    return xs, zs, spacing, [cells[x, z] for z in zs for x in xs]


def neighbours(i, width, height):
    z, x = divmod(i, width)
    for dz in (-1, 0, 1):
        for dx in (-1, 0, 1):
            if (dx or dz) and 0 <= x + dx < width and 0 <= z + dz < height:
                yield i + dz * width + dx, math.sqrt(2) if dx and dz else 1.0


def route(width, height, spacing, cells, method):
    """Fill depressions to their spill level, then route flats to their earlier flood parent."""
    if (method not in ("d8", "mfd") or min(width, height, spacing) <= 0
            or width * height != len(cells)):
        raise ValueError("Invalid drainage grid or method")
    level = [math.inf] * len(cells)
    parent = [-1] * len(cells)
    queue = []
    for i, (ground, _, ocean) in enumerate(cells):
        x, z = i % width, i // width
        if ocean or x in (0, width - 1) or z in (0, height - 1):
            level[i] = ground
            heapq.heappush(queue, (ground, i))
    order = []
    while queue:
        spill, i = heapq.heappop(queue)
        order.append(i)
        for j, _ in neighbours(i, width, height):
            if level[j] == math.inf:
                level[j] = max(cells[j][0], spill)
                parent[j] = i
                heapq.heappush(queue, (level[j], j))
    rank = {i: n for n, i in enumerate(order)}
    area = [runoff * spacing**2 for _, runoff, _ in cells]
    incoming_total = math.fsum(area)
    edges = [[] for _ in cells]
    for i in reversed(order):
        if cells[i][2]:
            continue
        slopes = [(j, (level[i] - level[j]) / distance)
                  for j, distance in neighbours(i, width, height) if level[j] < level[i]]
        if slopes and method == "d8":
            j, _ = max(slopes, key=lambda pair: (pair[1], -pair[0]))
            edges[i] = [(j, 1.0)]
        elif slopes:
            weights = [(j, math.sqrt(slope)) for j, slope in slopes]
            total = math.fsum(weight for _, weight in weights)
            edges[i] = [(j, weight / total) for j, weight in weights]
        elif parent[i] >= 0:
            edges[i] = [(parent[i], 1.0)]
        for j, fraction in edges[i]:
            if rank[j] >= rank[i]:
                raise ValueError(f"Drainage cycle or reversed accumulation order at {i}->{j}")
            area[j] += area[i] * fraction
    outlets = [i for i, targets in enumerate(edges) if not targets]
    exported = math.fsum(area[i] for i in outlets)
    if not math.isclose(incoming_total, exported, rel_tol=1e-10, abs_tol=1e-9):
        raise ValueError("Terminal discharge differs from input runoff")
    return edges, area, {
        "cells": len(cells), "filledCells": sum(h > cell[0] for h, cell in zip(level, cells)),
        "input": incoming_total, "outlets": len(outlets), "discharge": exported,
        "oceanDischarge": math.fsum(area[i] for i in outlets if cells[i][2]),
        "externalDischarge": math.fsum(area[i] for i in outlets if not cells[i][2]),
    }


def audit(path, window=None, halo=0):
    xs, zs, spacing, cells = read_grid(path, window)
    width, height = len(xs), len(zs)
    if halo < 0 or min(width, height) <= 2 * halo:
        raise ValueError("Halo leaves no interior cells")
    result = {"source": str(path), "bounds": [xs[0], zs[0], xs[-1], zs[-1]], "spacing": spacing, "halo": halo}
    for method in ("d8", "mfd"):
        edges, area, totals = route(width, height, spacing, cells, method)
        if halo:
            inner = [z * width + x for z in range(halo, height - halo) for x in range(halo, width - halo)]
            inside = set(inner)
            local = math.fsum(cells[i][1] * spacing**2 for i in inner)
            incoming = math.fsum(area[i] * frac for i, targets in enumerate(edges) if i not in inside
                                 for j, frac in targets if j in inside)
            outgoing = math.fsum(area[i] * frac for i in inner for j, frac in edges[i] if j not in inside)
            drains = math.fsum(area[i] for i in inner if not edges[i])
            if not math.isclose(local + incoming, outgoing + drains, rel_tol=1e-10, abs_tol=1e-9):
                raise ValueError("Halo-crossing water balance failed")
            _, trimmed, _ = route(width - 2 * halo, height - 2 * halo, spacing, [cells[i] for i in inner], method)
            difference = math.fsum(abs(a - area[i]) for a, i in zip(trimmed, inner)) / len(inner)
            totals["interior"] = {
                "input": local, "inflowFromHalo": incoming, "outflowToHalo": outgoing,
                "terminalDischarge": drains, "meanCatchmentDifferenceWithoutHalo": difference,
            }
        result[method] = totals
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dem", type=Path, help="td-river-preview-dem.csv or a native columns.json")
    parser.add_argument("--window", type=int, nargs=4, metavar=("MIN_X", "MIN_Z", "MAX_X", "MAX_Z"))
    parser.add_argument("--halo", type=int, default=0, help="Compare the interior with and without this many surrounding cells")
    args = parser.parse_args()
    print(json.dumps(audit(args.dem, args.window, args.halo), indent=2))
