"""Read saved channel geometry and optional block transects without launching a game.

Only SRN1 records 33 (TD V14) and 36 (3.0.0-pre218) are supported. The
geometry pass measures full width on the saved graph. A lake, a junction or
missing FULL terrain must not masquerade as a widened, unbranched river.
"""
from __future__ import annotations

import argparse
import bisect
import collections
import functools
import gzip
import itertools
import json
import math
from pathlib import Path
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ecology"))
from compare_saved_vegetation import WorldReader, nbt_fields
if __package__:
    from .saved_water import SavedWater
else:
    from saved_water import SavedWater

HEADER = struct.Struct(">4siqi")
EDGE = struct.Struct(">10d")
LAKE = struct.Struct(">8i")


def read_graph(folder, *, filenames=None):
    edges, lakes, identities = [], [], set()
    files = sorted(path for path in folder.glob("r.*.srn") if filenames is None or path.name in filenames)
    if not files:
        raise ValueError(f"No saved networks in {folder}")
    for path in files:
        raw = path.read_bytes()
        magic, version, fingerprint, n = HEADER.unpack_from(raw)
        identities.add((version, fingerprint))
        pos = HEADER.size + n * EDGE.size
        if (magic != b"SRN1" or version not in (33, 36) or len(identities) != 1
                or n < 0 or pos + 4 > len(raw)):
            raise ValueError(f"Unsupported, truncated or mismatched network {path}")
        for row in EDGE.iter_unpack(raw[HEADER.size:pos]):
            a, b = row[:4], row[4:8]
            if not all(map(math.isfinite, row)) or min(a[3], b[3]) < 0 or max(a[3], b[3]) > 1024:
                raise ValueError(f"Invalid channel in {path}")
            if a[:2] != b[:2]:
                edges.append((a, b))
        count, = struct.unpack_from(">i", raw, pos)
        pos += 4
        if not 0 <= count <= (len(raw) - pos) // LAKE.size:
            raise ValueError(f"Invalid lake count in {path}")
        for _ in range(count):
            y, _, grid, x, z, nx, nz, words = LAKE.unpack_from(raw, pos)
            pos += LAKE.size
            if (min(grid, nx, nz) <= 0 or words != (nx * nz + 63) // 64
                    or pos + 8 * words > len(raw)):
                raise ValueError(f"Invalid lake mask in {path}")
            bits = struct.unpack_from(f">{words}Q", raw, pos)
            pos += words * 8
            lakes.append((y, grid, x, z, nx, nz, bits))
    return identities.pop()[0], edges, lakes


def lake_at(lakes, x, z):
    for y, grid, x0, z0, nx, nz, bits in lakes:
        i, j = math.floor((x - x0) / grid), math.floor((z - z0) / grid)
        k = i + j * nx
        if 0 <= i < nx and 0 <= j < nz and bits[k // 64] & (1 << (k % 64)):
            return {"y": y, "grid": grid, "area": sum(v.bit_count() for v in bits) * grid**2}
    return None


def nearest_channel(edges, lakes, x, z):
    """Nearest point on a saved segment. The actual water can extend beyond it."""
    best = None
    for a, b in edges:
        dx, dz = b[0] - a[0], b[1] - a[1]
        t = min(1., max(0., ((x - a[0]) * dx + (z - a[1]) * dz) / (dx * dx + dz * dz)))
        u, v = a[0] + t * dx, a[1] + t * dz
        d = math.hypot(x - u, z - v)
        if best is None or d < best["distance"]:
            best = {"distance": d, "axis": [round(u, 3), round(v, 3)],
                    "fullWidth": round(2 * (a[3] + t * (b[3] - a[3])), 3),
                    "grade": round(a[2] + t * (b[2] - a[2]), 3)}
    if best:
        best["distance"] = round(best["distance"], 3)
    return {"at": [x, z], "lake": lake_at(lakes, x, z), "nearestSavedSegment": best}


def reaches(edges):
    incoming, outgoing = collections.Counter(), collections.defaultdict(list)
    for a, b in edges:
        incoming[b[:2]] += 1
        outgoing[a[:2]].append((a, b))

    def interior(p):
        return incoming[p] == 1 and len(outgoing[p]) == 1

    for start, first in edges:
        if interior(start[:2]):
            continue
        points = [start, first]
        while interior(points[-1][:2]):
            _, nxt = outgoing[points[-1][:2]][0]
            points.append(nxt)
        yield points


def along(points, distances, distance):
    index = min(len(points) - 2, bisect.bisect_right(distances, distance) - 1)
    a, b = points[index:index + 2]
    t = (distance - distances[index]) / (distances[index + 1] - distances[index])
    return tuple(x + (y - x) * t for x, y in zip(a, b))


def windows(edges, lakes, bounds, span, margin, above_grade=66):
    """One start every four blocks. Stay clear of both ends of every reach."""
    x0, z0, x1, z1 = bounds
    for points in reaches(edges):
        distances = [0.]
        for a, b in zip(points, points[1:]):
            distances.append(distances[-1] + math.dist(a[:2], b[:2]))
        for start in range(margin, math.floor(distances[-1]) - margin - span + 1, 4):
            path = [along(points, distances, start + i) for i in range(span + 1)]
            if any(not (x0 <= x <= x1 and z0 <= z <= z1) or y <= above_grade or lake_at(lakes, x, z)
                   for x, z, y, _ in path):
                continue
            a, b = path[0], path[-1]
            yield {"from": [round(v, 2) for v in a[:2]], "to": [round(v, 2) for v in b[:2]],
                   "widthFrom": round(2 * a[3], 3), "widthTo": round(2 * b[3], 3),
                   "growth": round(2 * (b[3] - a[3]), 3)}


def transect(world, fluids, lakes, x, z, y, dx, dz):
    """Count contiguous wet cells across the supplied line, at one explicit Y."""
    scale = max(abs(dx), abs(dz))
    if not scale:
        raise ValueError("Transect direction cannot be zero")
    result = {"at": [x, z, y], "line": [dx, dz], "lake": lake_at(lakes, x, z)}
    def wet(i):
        u, v = x + round(i * dx / scale), z + round(i * dz / scale)
        if world.chunk(u // 16, v // 16) is None:
            return None
        return fluids.water((u, y, v)) or world.block(u, y, v) == "streamsreflowing:stream"
    if not wet(0):
        return dict(result, status="missing" if wet(0) is None else "dry")
    cells = 1
    for direction in (-1, 1):
        for i in range(1, 257):
            water = wet(direction * i)
            if water is None:
                return dict(result, status="clipped")
            if not water:
                break
            cells += 1
        else:
            return dict(result, status="clipped")
    return dict(result, status="measured", wetCells=cells,
                width=round(cells * math.hypot(dx, dz) / scale, 3))


def cross_section(sample, x, z, tx, tz, bank=8):
    """Measure both banks, keeping water, internal dry gaps and single runs separate."""
    scale = max(abs(tx), abs(tz))
    if not scale:
        return {"status": "no_direction"}
    dx, dz = -tz / scale, tx / scale
    step = math.hypot(dx, dz)
    states = {}
    for sign in (-1, 1):
        dry = 0
        for i in range(129):
            offset = sign * i
            value = sample(math.floor(x + offset * dx), math.floor(z + offset * dz))
            if value is None:
                return {"status": "clipped"}
            states[offset] = value
            dry = 0 if value else dry + 1
            if dry * step >= bank:
                break
        else:
            return {"status": "clipped"}
    wet = [i for i in sorted(states) if states[i]]
    if not wet:
        return {"status": "dry"}
    groups = [sum(1 for _ in run) for water, run in itertools.groupby(
        bool(states[i]) for i in range(wet[0], wet[-1] + 1)) if water]
    span = wet[-1] - wet[0] + 1
    return {"status": "measured", "outer": round(span * step, 3),
            "water": round(len(wet) * step, 3), "dryGaps": round((span - len(wet)) * step, 3),
            "longest": round(max(groups) * step, 3), "runs": [round(n * step, 3) for n in groups],
            "minWaterY": min(states[i] for i in wet), "maxWaterY": max(states[i] for i in wet)}


def saved_reach(world, fluids, edges, endpoints, tangent_radius=10, bank=8):
    """One station per block along a single saved reach, excluding 32 blocks at each end."""
    points, = (p for p in reaches(edges) if (*p[0][:2], *p[-1][:2]) == tuple(endpoints))
    d = [0.]
    for a, b in zip(points, points[1:]):
        d.append(d[-1] + math.dist(a[:2], b[:2]))

    @functools.cache
    def sample(x, z):
        chunk = world.chunk(x // 16, z // 16)
        if chunk is None:
            return None
        for y in range(chunk.max_y, 59, -1):
            if fluids.water((x, y, z)) or world.block(x, y, z) == "streamsreflowing:stream":
                return y
        return 0

    rows = []
    for s in range(32, math.floor(d[-1]) - 32 + 1):
        x, z, _, _ = along(points, d, s)
        a = along(points, d, s - tangent_radius)
        b = along(points, d, s + tangent_radius)
        section = cross_section(sample, x, z, b[0] - a[0], b[1] - a[1], bank)
        rows.append(dict(section, station=s, x=round(x, 2), z=round(z, 2)))
    pairs = [(a, b) for a, b in zip(rows, rows[20:]) if a["status"] == b["status"] == "measured"]
    peaks = {}
    for key in ("water", "outer", "longest"):
        if pairs:
            a, b = max(pairs, key=lambda pair: pair[1][key] - pair[0][key])
            peaks[key] = {"growth": round(b[key] - a[key], 3), "from": a, "to": b}
    return {"endpointsXZ": endpoints, "length": round(d[-1], 3), "margin": 32, "minimumWaterY": 60,
            "tangentRadius": tangent_radius, "dryBankLength": bank, "changeDistance": 20,
            "pairs": len(pairs), "statusCounts": collections.Counter(r["status"] for r in rows),
            "peakChanges": peaks, "sections": rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    parser.add_argument("--bounds", nargs=4, type=int, default=(-2048, -2048, 2048, 2048))
    parser.add_argument("--above-grade", type=int, default=66,
                        help="Require centerline grade above this Y. Grade is before channel inset.")
    parser.add_argument("--line", nargs=5, type=int, action="append", default=[],
                        metavar=("X", "Z", "Y", "DX", "DZ"))
    parser.add_argument("--site", nargs=2, type=int, action="append", default=[], metavar=("X", "Z"))
    parser.add_argument("--reach", nargs=4, type=int, metavar=("START_X", "START_Z", "END_X", "END_Z"),
                        help="Measure saved water at Y >= 60 between two consecutive graph junctions")
    options = parser.parse_args()
    folder = options.world / "streamsreflowing/minecraft_overworld"
    if (folder / "td-natural-v14").is_dir():
        folder /= "td-natural-v14"
    version, edges, lakes = read_graph(folder)
    data = nbt_fields(gzip.decompress((options.world / "level.dat").read_bytes()))
    world, fluids = WorldReader(options.world), SavedWater(options.world)
    report = {"seed": data[("Data", "WorldGenSettings", "seed")][3], "format": version,
              "bounds": options.bounds, "savedEdges": len(edges), "savedLakes": len(lakes),
              "centerlineGradeAbove": options.above_grade, "margin": 32, "step": 4, "graph": [],
              "sites": [nearest_channel(edges, lakes, *p) for p in options.site],
              "blocks": [transect(world, fluids, lakes, *line) for line in options.line]}
    if options.reach:
        report["savedReach"] = saved_reach(world, fluids, edges, options.reach)
    for span in (16, 32):
        rows = sorted(windows(edges, lakes, options.bounds, span, 32, options.above_grade),
                      key=lambda r: r["growth"])
        widths = sorted(row["widthFrom"] for row in rows)
        report["graph"].append({"span": span, "windows": len(rows),
                                "growthP95": rows[math.ceil(.95 * len(rows)) - 1]["growth"] if rows else None,
                                "startingWidthP95": widths[math.ceil(.95 * len(rows)) - 1] if rows else None,
                                "largest": rows[-1] if rows else None})
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
