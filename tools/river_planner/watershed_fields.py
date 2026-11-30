"""Offline dry gully and closed-basin experiments on a rectangular, final Streams plan and a TD DEM.

The optional wholly saved block window gives a second water exclusion. No model, graph or world is written.
"""

import argparse
from collections import Counter
import csv
import heapq
import json
import math
from pathlib import Path
from flow_audit import neighbours, route


def load(plans, blocks=None, bounds=None):
    saved = {}
    if blocks:
        with blocks.open(encoding="utf-8-sig", newline="") as stream:
            for r in csv.DictReader(stream):
                saved[int(r["x"]), int(r["z"])] = int(r["waterY"]) > int(r["groundY"])
    data = {}
    with plans.open(encoding="utf-8-sig", newline="") as stream:
        for r in csv.DictReader(stream):
            x, z = int(r["x"]), int(r["z"])
            if bounds and not (
                bounds[0] <= x <= bounds[2] and bounds[1] <= z <= bounds[3]
            ):
                continue
            if blocks and (x, z) not in saved:
                continue
            if (x, z) in data:
                raise ValueError("duplicate coordinates")
            h = float(r["terrainHeight"])
            moisture = float(r["moisture"])
            if not math.isfinite(h) or not math.isfinite(moisture):
                raise ValueError("invalid climate or DEM")
            wet = (
                r["lakeAt"] == "true"
                or r["inChannel"] == "true"
                or saved.get((x, z), False)
            )
            lake = r["lakeAt"] == "true"
            data[x, z] = (
                h,
                moisture,
                wet,
                r["inChannel"] == "true",
                lake,
                int(r["lakeLevel"]) if lake else None,
            )
    xs = sorted({x for x, z in data})
    zs = sorted({z for x, z in data})
    if (
        not data
        or len(xs) * len(zs) != len(data)
        or xs[-1] - xs[0] + 1 != len(xs)
        or zs[-1] - zs[0] + 1 != len(zs)
    ):
        raise ValueError("requires a complete, contiguous, block-resolution window")
    return xs, zs, data


def erosion(x, z, read):
    h, moisture, wet, _, _, _, flow = read(x, z)
    if wet or moisture > 0.20 or flow < 0.6:
        return 0
    # The input flow field is already prepared once for the whole DEM. A tile reads a two-cell halo only.
    neighbours = [read(x + dx, z + dz) for dz in range(-2, 3) for dx in range(-2, 3)]
    if any(n[2] for n in neighbours) or sum(n[1] <= 0.20 for n in neighbours) < 21:
        return 0
    heights = [n[0] for n in neighbours]
    relief = max(heights) - min(heights)
    descent = h - min(
        read(x + dx, z + dz)[0] for dx, dz in ((-1, 0), (1, 0), (0, -1), (0, 1))
    )
    if relief < 1.25 or descent <= 0.02 or sum(heights) / 25 < h + 0.06:
        return 0
    return 2 if relief >= 4 and flow >= 3 else 1


def basin_classification(width, height, data, edges, halo):
    n = len(data)
    levels = [math.inf] * n
    q = []
    for i, r in enumerate(data):
        x, z = i % width, i // width
        if x in (0, width - 1) or z in (0, height - 1):
            levels[i] = r[0]
            heapq.heappush(q, (r[0], i))
    while q:
        h, i = heapq.heappop(q)
        for j, _ in neighbours(i, width, height):
            if levels[j] == math.inf:
                levels[j] = max(h, data[j][0])
                heapq.heappush(q, (levels[j], j))
    reverse = [[] for _ in data]
    for i, targets in enumerate(edges):
        for j, _ in targets:
            reverse[j].append(i)
    # Depressions sharing one spill elevation form a basin; no negative inference at an unknown window edge.
    remaining = {i for i in range(n) if levels[i] - data[i][0] > 0.10}
    results = []
    while remaining:
        start = min(remaining)
        remaining.remove(start)
        group = {start}
        stack = [start]
        while stack:
            i = stack.pop()
            for j, _ in neighbours(i, width, height):
                if j in remaining and levels[j] == levels[start]:
                    remaining.remove(j)
                    group.add(j)
                    stack.append(j)
        upstream = set(group)
        stack = list(group)
        while stack:
            for j in reverse[stack.pop()]:
                if j not in upstream:
                    upstream.add(j)
                    stack.append(j)
        edge = any(
            min(i % width, i // width, width - 1 - i % width, height - 1 - i // width)
            < halo
            for i in upstream
        )
        moisture = sum(data[i][1] for i in group) / len(group)
        native_inflow = any(data[i][3] for i in upstream)
        wet = any(data[i][2] for i in group)
        depth = max(levels[i] - data[i][0] for i in group)
        if edge:
            label = "unknown_halo"
        elif wet or native_inflow:
            label = "retain_native_water" if wet else "retain_connected_inflow"
        elif len(group) < 4 or depth < 0.5:
            label = "shallow_depression"
        elif moisture <= 0.16:
            label = "dry_playa_candidate"
        else:
            label = "inland_lake_candidate"
        results.append(
            dict(
                cell=start,
                label=label,
                area=len(group),
                catchment=len(upstream),
                maxDepth=depth,
                meanMoisture=moisture,
                nativeInflow=native_inflow,
                existingWet=wet,
            )
        )
    return results


def audit(xs, zs, raw, scale):
    w, h = len(xs), len(zs)
    rows = [raw[x, z] for z in zs for x in xs]
    # Moisture supplies relative local runoff. A final native lake/channel is authoritative independently.
    edges, flow, stats = route(
        w, h, 1, [(r[0], max(0, r[1]), False) for r in rows], "d8"
    )
    field = {p: raw[p] + (flow[(p[1] - zs[0]) * w + p[0] - xs[0]],) for p in raw}
    cuts = {
        (x, z): erosion(x, z, lambda sx, sz: field[sx, sz])
        for z in zs[2:-2]
        for x in xs[2:-2]
    }
    if not cuts:
        raise ValueError("window has no two-cell core")
    for shift in (0, 1):
        tiled = {}
        for oz in range(zs[0] - shift, zs[-1] + 1, 16):
            for ox in range(xs[0] - shift, xs[-1] + 1, 16):
                lo_x = max(xs[0] + 2, ox)
                hi_x = min(xs[-1] - 2, ox + 15)
                lo_z = max(zs[0] + 2, oz)
                hi_z = min(zs[-1] - 2, oz + 15)
                if lo_x > hi_x or lo_z > hi_z:
                    continue
                halo = {
                    (x, z): field[x, z]
                    for z in range(lo_z - 2, hi_z + 3)
                    for x in range(lo_x - 2, hi_x + 3)
                }
                for z in range(lo_z, hi_z + 1):
                    for x in range(lo_x, hi_x + 1):
                        tiled[x, z] = erosion(x, z, lambda sx, sz: halo[sx, sz])
        if cuts != tiled:
            raise AssertionError("tile/padded-window mismatch")
    if any(raw[p][2] and d for p, d in cuts.items()):
        raise AssertionError("wet bed was cut")
    basins = basin_classification(w, h, rows, edges, 2)
    # A native lake may already have a flat, filled DEM and no detectable pit.
    # Census these final masks independently, keeping adjacent water levels separate.
    unvisited = {i for i, r in enumerate(rows) if r[4]}
    lakes = []
    while unvisited:
        start = min(unvisited)
        unvisited.remove(start)
        todo = [start]
        cells = []
        water_y = rows[start][5]
        touches = False
        inflow = False
        while todo:
            i = todo.pop()
            cells.append(i)
            touches |= min(i % w, i // w, w - 1 - i % w, h - 1 - i // w) < 2
            for j, _ in neighbours(i, w, h):
                if rows[j][3]:
                    inflow = True
                if j in unvisited and rows[j][5] == water_y:
                    unvisited.remove(j)
                    todo.append(j)
        lakes.append(
            {
                "surfaceY": water_y,
                "area": len(cells),
                "meanMoisture": sum(rows[i][1] for i in cells) / len(cells),
                "inletTouchesNativeChannel": inflow,
                "openHalo": touches,
                "preserveNativeMask": True,
            }
        )
    return {
        "scale": scale,
        "bounds": [xs[0], zs[0], xs[-1], zs[-1]],
        "cells": w * h,
        "preparedFlow": stats,
        "waterColumns": sum(r[2] for r in rows),
        "cutHistogram": dict(Counter(cuts.values())),
        "coreCells": len(cuts),
        "shiftedTileMismatches": 0,
        "wetBedEdits": 0,
        "firstCuts": [[*p, d] for p, d in cuts.items() if d][:10],
        "basinCounts": dict(Counter(b["label"] for b in basins)),
        "basins": basins,
        "nativeLakeInventory": lakes,
        "generation": "offline_only",
        "riverTopologyEdits": 0,
    }


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("plans", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--blocks", type=Path)
    p.add_argument("--scale", type=int, required=True)
    p.add_argument("--bounds", type=int, nargs=4)
    a = p.parse_args()
    result = audit(*load(a.plans, a.blocks, a.bounds), a.scale)
    result.update(plans=str(a.plans), blocks=str(a.blocks) if a.blocks else None)
    a.output.write_text(json.dumps(result, indent=2), encoding="utf8")
    print(result["cells"], result["cutHistogram"], result["basinCounts"])


if __name__ == "__main__":
    main()
