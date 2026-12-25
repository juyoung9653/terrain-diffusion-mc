"""Independent pre218 network and saved surface transects. No Minecraft launch.

python -B tools/biome_iteration/qa_streams_network.py RUN [RUN ...]
"""
from __future__ import annotations

import argparse
from bisect import bisect_right
from collections import defaultdict
import json
import math
from pathlib import Path
from statistics import median

if __package__:
    from .qa_streams_world import survey
else:
    from qa_streams_world import survey
from tools.streams_probe.audit_river_width import read_graph  # SRN binary decoder only

FIXED = ((-624, -512), (-736, -400))


def describe(numbers):
    values = sorted(numbers)
    if not values:
        return {"n": 0}
    return dict(n=len(values), median=round(median(values), 3),
                p95=round(values[math.ceil(.95 * len(values)) - 1], 3),
                max=round(values[-1], 3))


def branches(edges):
    incoming, outgoing = defaultdict(list), defaultdict(list)
    for a, b in edges:
        incoming[b[:2]].append(a)
        outgoing[a[:2]].append(b)
    nodes = set(incoming) | set(outgoing)
    boundaries = {v for v in nodes if len(incoming[v]) != 1 or len(outgoing[v]) != 1}
    paths = []
    walked = 0
    for a, b in edges:
        if a[:2] not in boundaries:
            continue
        path = [a, b]
        while path[-1][:2] not in boundaries:
            path.append(outgoing[path[-1][:2]][0])
        paths.append(path)
        walked += len(path) - 1
    if walked != len(edges):
        raise ValueError("Network contains closed paths without junctions")
    return paths, {v: (len(incoming[v]), len(outgoing[v])) for v in boundaries}


def along(path):
    dist = [0.]
    for a, b in zip(path, path[1:]):
        dist.append(dist[-1] + math.dist(a[:2], b[:2]))

    def point(s):
        s = min(max(s, 0.), dist[-1])
        i = min(bisect_right(dist, s) - 1, len(path) - 2)
        t = (s - dist[i]) / (dist[i + 1] - dist[i])
        return tuple(v + (w - v) * t for v, w in zip(path[i], path[i + 1]))

    return dist[-1], point


def on_lake(x, z, lakes):
    for _, spacing, x0, z0, nx, nz, words in lakes:
        i = math.floor((x - x0) / spacing)
        j = math.floor((z - z0) / spacing)
        k = j * nx + i
        if 0 <= i < nx and 0 <= j < nz and (words[k // 64] >> (k % 64)) & 1:
            return True
    return False


def transect(world, point, s, tangent=8):
    """Intersect the two normal rays with exact grid cell boundaries."""
    x, z, _, _ = point(s)
    c = math.floor(x), math.floor(z)
    waterline = world.surface.get(c)
    if waterline is None:
        return None
    a, b = point(s - tangent), point(s + tangent)
    dx, dz = a[1] - b[1], b[0] - a[0]
    length = math.hypot(dx, dz)
    if length < 1:
        return None
    total = 0
    for sign in (1, -1):
        u, v = sign * dx / length, sign * dz / length
        i, j = c
        while True:
            tx = (i + (u > 0) - x) / u if u else math.inf
            tz = (j + (v > 0) - z) / v if v else math.inf
            t = min(tx, tz)
            if t > 80:
                return None
            if tx <= tz:
                i += 1 if u > 0 else -1
            if tz <= tx:
                j += 1 if v > 0 else -1
            if (i // 16, j // 16) not in world.full:
                return None
            if abs(world.surface.get((i, j), -1000) - waterline) > 2:
                total += t
                break
    return total


def growth(widths, point):
    pairs = [(w - widths[s - 20], s) for s, w in widths.items()
             if s - 20 in widths and all(k in widths for k in range(s - 19, s))]
    if not pairs:
        return {"n": 0}
    _, s = max(pairs)
    return dict(describe(delta for delta, _ in pairs),
                peakDistance=s,
                worst=[[round(x, 2), round(z, 2), round(widths[d], 3)]
                       for d in (s - 20, s) for x, z, _, _ in [point(d)]])


def proximity(paths, path, point, end):
    """Flag a nearby channel, even outside the 32-block junction exclusion.

    Radius overlap at sampled graph vertices is an advisory indicator. It does
    not establish a physical junction, particularly at a different elevation.
    """
    observations = []
    for s in (end - 20, end):
        x, z, y, r = point(s)
        nearest = min(((math.hypot(x - u, z - v) - radius - r, height - y, other[0][:2])
                       for other in paths if other is not path for u, v, height, radius in other),
                      default=None)
        if nearest:
            gap, delta_y, neighbor = nearest
            observations.append(dict(otherStart=neighbor, planEdgeGap=round(gap, 2),
                                     planHeightDelta=round(delta_y, 2)))
    return observations


def network(world, bounds):
    version, edges, lakes = read_graph(world.folder / "streamsreflowing/minecraft_overworld")
    if version != 36:
        raise ValueError("Expected pre218 channel schema")
    paths, degrees = branches(edges)
    lo, hi = bounds
    inside = lambda x, z: lo <= x < hi and lo <= z < hi
    observed = lambda x, z: (math.floor(x / 16), math.floor(z / 16)) in world.full
    joins = [p for p, (n, m) in degrees.items() if n >= 2 or m >= 2]
    tips = {"head": [], "junction": [], "terminal": []}
    for pos, (n, m) in degrees.items():
        if not inside(*pos):
            continue
        key = "head" if not n else "terminal" if not m else "junction"
        tips[key].append(pos)
    results = {}
    for kind, positions in tips.items():
        checked = [p for p in positions if observed(*p)]
        dry = [p for p in checked if not any(
            (math.floor(p[0]) + dx, math.floor(p[1]) + dz) in world.surface
            for dx in range(-2, 3) for dz in range(-2, 3))]
        results[kind] = dict(planned=len(positions), full=len(checked), dryWithin2=dry[:20])
    lengths, planned, actual, rows, gaps, starts = [], [], [], [], [], []
    total = 0
    surface_samples = 0
    for path in paths:
        length, point = along(path)
        ends = path[0][:2], path[-1][:2]
        if not degrees[ends[0]][0] and inside(*ends[0]) and observed(*ends[0]):
            first = None
            for distance in range(min(33, math.ceil(length))):
                x, z, _, _ = point(distance)
                if not observed(x, z):
                    break
                if any((math.floor(x) + i, math.floor(z) + j) in world.surface
                       for i in range(-2, 3) for j in range(-2, 3)):
                    first = distance
                    break
            starts.append(dict(at=ends[0], width=2 * path[0][3], firstWetWithin2=first))
        if all(inside(*p[:2]) for p in path):
            lengths.append(length)
        values, wet = {}, {}
        dry_run = []
        adjacent_junctions = [j for j in joins if math.dist(ends[0], j) < length + 32]
        for s in range(math.ceil(length)):
            x, z, _, radius = point(s)
            if not inside(x, z):
                continue
            total += min(1., length - s)
            if (min(s, length - s) < 32 or on_lake(x, z, lakes)
                    or any(math.hypot(x - u, z - v) < 32 for u, v in adjacent_junctions)):
                dry_run = []
                continue
            values[s] = 2 * radius
            planned.append(2 * radius)
            if not observed(x, z):
                dry_run = []
                continue
            surface_samples += 1
            if not any((math.floor(x) + i, math.floor(z) + j) in world.surface
                       for i in range(-2, 3) for j in range(-2, 3)):
                dry_run.append((round(x), round(z)))
                if len(dry_run) == 4:
                    gaps.append(dry_run[0])
                continue
            dry_run = []
            w = transect(world, point, s)
            if w is not None:
                wet[s] = w
                actual.append(w)
        if values:
            row = dict(ends=ends, length=round(length, 2), plan=describe(values.values()),
                       planGrowth=growth(values, point), wet=describe(wet.values()),
                       wetGrowth=growth(wet, point))
            if row["wetGrowth"]["n"]:
                row["nearbyAtPeak"] = proximity(paths, path, point, row["wetGrowth"]["peakDistance"])
            if ends == FIXED or row["wetGrowth"]["n"]:
                for t in (5, 12):
                    other = {s: w for s in wet if (w := transect(world, point, s, t)) is not None}
                    row[f"wetGrowthTangent{t}"] = growth(other, point)
            rows.append(row)
    # A sparse saved graph cannot establish world density. Count only saved
    # routes here. Density comparisons require an explicit shared coverage mask.
    return dict(bounds=[lo, hi], nodes=results, planarLength=round(total, 2),
                allSavedBranches=len(paths),
                allSavedLength=round(sum(along(path)[0] for path in paths), 2),
                allSavedZeroWidthHeads=len({p[0][:2] for p in paths
                                            if p[0][3] == 0 and not degrees[p[0][:2]][0]}),
                allSavedJunctions=sum(n >= 2 for n, m in degrees.values()),
                allSavedTerminals=sum(not m for n, m in degrees.values()),
                wholeBranchLength=describe(lengths), plannedWidth=describe(planned),
                observedCenterSamples=surface_samples, savedWidth=describe(actual),
                dryGap4=gaps, heads=starts, branches=rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", nargs="+", type=Path)
    args = parser.parse_args()
    for run in args.runs:
        w, info = survey(run)
        bbox = (-2048, 0) if info["seed"] == -1779240819789092559 else (-2048, 2048)
        info["network"] = network(w, bbox)
        print(json.dumps(info))
        del w
