"""Read the December 24 saved reach from two worlds. No game or chunk generation.

Usage: python -B tools/streams_probe/compare_river_width.py <candidate-world>
The primary statistic uses audit_river_width's normal cross-section, including
wet cells separated by bars shorter than eight blocks. Independent angular bank
searches are diagnostic only. A changed bend can be compared over the full reach,
but its stations are not presented as the same locations.
"""
from __future__ import annotations

import argparse
import collections
import functools
import json
import math
from pathlib import Path
import statistics
import sys

if __package__:
    from . import audit_river_width as audit
else:
    import audit_river_width as audit

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/biome_iteration"))
from measure import SavedWorld
from stream_wetland_check import identity

REFERENCE = ROOT / "build/streams300-live-check/build/chunk-profile/marsh-recheck/saves/chunk-profile"
ENDPOINTS = (-624, -512, -736, -400)
MARGIN, RADIUS, SPAN, BANK, MIN_Y = 32, 10, 20, 8, 60
ANGLES = tuple(range(-40, 41, 10))


def surface_reader(world):
    @functools.cache
    def sample(x, z):
        sections = world._chunk(x // 16, z // 16)
        if not sections:
            return None
        for y in range(16 * max(sections) + 15, MIN_Y - 1, -1):
            state = world.state(x, y, z)
            if state and (state[1] or state[0] == "streamsreflowing:stream"):
                return y
        return 0
    return sample


def bank_ray(sample, x, z, dx, dz):
    """Return distance and wet length to the last wet cell before a stable dry bank.

    Split the central cell evenly across both rays. Preserve dry gaps when
    locating the bank, but do not add them to the measured wet length.
    """
    scale = max(abs(dx), abs(dz))
    dx, dz = dx / scale, dz / scale
    step = math.hypot(dx, dz)
    wet = last = dry = 0
    for i in range(129):
        value = sample(math.floor(x + i * dx), math.floor(z + i * dz))
        if value is None:
            return None
        if value:
            last = i + .5
            wet += 1 if i else .5
            dry = 0
        else:
            dry += 1
            if dry * step >= BANK:
                return last * step, wet * step
    return None


def sensitivity(sample, x, z, tx, tz):
    """Find the closest bank on each side independently in a +/-40 degree fan."""
    if not (tx or tz):
        return None
    sides = [[], []]
    for angle in ANGLES:
        theta = math.radians(angle)
        dx = -tz * math.cos(theta) - tx * math.sin(theta)
        dz = -tz * math.sin(theta) + tx * math.cos(theta)
        for sign, rays in zip((-1, 1), sides):
            ray = bank_ray(sample, x, z, sign * dx, sign * dz)
            if ray is None or not ray[0]:
                return None
            rays.append((*ray, angle))
    left, right = [min(rays, key=lambda v: (v[0], abs(v[2]))) for rays in sides]
    rotated = [round(a[1] + b[1], 3) for a, b in zip(*sides)]
    return {"nearestWater": round(left[1] + right[1], 3),
            "bankAngles": [left[2], right[2]], "minRotated": min(rotated),
            "maxRotated": max(rotated), "angleRange": round(max(rotated) - min(rotated), 3)}


def stations(points, sample, lakes):
    distance = [0.]
    for a, b in zip(points, points[1:]):
        distance.append(distance[-1] + math.dist(a[:2], b[:2]))
    rows = []
    for s in range(MARGIN, math.floor(distance[-1]) - MARGIN + 1):
        x, z = audit.along(points, distance, s)[:2]
        a, b = (audit.along(points, distance, s + d) for d in (-RADIUS, RADIUS))
        tx, tz = b[0] - a[0], b[1] - a[1]
        section = ({"status": "lake"} if audit.lake_at(lakes, x, z)
                   else audit.cross_section(sample, x, z, tx, tz, BANK))
        row = {"s": s, "x": x, "z": z, "tx": tx, "tz": tz, **section}
        if section["status"] == "measured":
            extra = sensitivity(sample, x, z, tx, tz)
            if extra:
                row.update(extra)
        rows.append(row)
    return distance[-1], rows


def p95(values):
    return sorted(values)[math.ceil(.95 * len(values)) - 1]


def statistics_for(rows, metric):
    widths = [r[metric] for r in rows if metric in r]
    pairs = [(a, b, round(b[metric] - a[metric], 3)) for a, b in zip(rows, rows[SPAN:])
             if metric in a and metric in b]
    if not pairs:
        return None
    changes = [p[2] for p in pairs]
    a, b, growth = max(pairs, key=lambda p: p[2])
    return {"measurements": len(widths), "pairs": len(pairs),
            "medianWidth": statistics.median(widths), "widthP95": p95(widths),
            "maxGrowth": growth, "growthP95": p95(changes),
            "maxAbsChange": max(map(abs, changes)), "absChangeP95": p95(list(map(abs, changes))),
            "peak": [{k: r[k] for k in ("s", "x", "z", "water", "nearestWater", "bankAngles",
                                          "minRotated", "maxRotated") if k in r} for r in (a, b)]}


def summarize(length, rows):
    water = statistics_for(rows, "water")
    if water and all("nearestWater" in row for row in water["peak"]):
        a, b = water["peak"]
        water["peakNearestBankGrowth"] = round(b["nearestWater"] - a["nearestWater"], 3)
    ranges = [r["angleRange"] for r in rows if "angleRange" in r]
    return {"length": round(length, 3), "stations": len(rows),
            "statuses": collections.Counter(r["status"] for r in rows),
            "complete": bool(water and water["measurements"] == len(rows)),
            "water": water, "nearestBanks": statistics_for(rows, "nearestWater"),
            "angleRangeP95": p95(ranges) if ranges else None}


def pair_keys(rows):
    """Do not match two stations just because their distances from a junction agree."""
    def key(r):
        return r["x"], r["z"], r["tx"], r["tz"]
    return {(key(a), key(b)) for a, b in zip(rows, rows[SPAN:]) if "water" in a and "water" in b}


def measure(path):
    version, edges, lakes = audit.read_graph(path / "streamsreflowing/minecraft_overworld")
    if version != 36:
        raise ValueError("Expected Streams 3.0.0-pre218 graph format 36")
    matches = [p for p in audit.reaches(edges) if (*p[0][:2], *p[-1][:2]) == ENDPOINTS]
    if len(matches) != 1:
        return {"complete": False, "matchingUnbranchedReaches": len(matches)}, set()
    world = SavedWorld(path)
    length, rows = stations(matches[0], surface_reader(world), lakes)
    if not world.stable():
        raise ValueError(f"Saved regions changed during inspection: {path}")
    return summarize(length, rows), pair_keys(rows)


def compare(reference, candidate):
    seed, scale = identity(reference)
    if (seed, scale) != (-1779240819789092559, 1) or identity(candidate) != (seed, scale):
        raise ValueError("Both worlds must have the reported seed and TD scale 1")
    before, old = measure(reference)
    after, new = measure(candidate)
    matched = len(old & new)
    report = {"seed": seed, "scale": scale, "endpointsXZ": ENDPOINTS,
              "margin": MARGIN, "span": SPAN, "tangentRadius": RADIUS, "minWaterY": MIN_Y,
              "dryBankLength": BANK, "angles": ANGLES,
              "referencePath": str(reference), "candidatePath": str(candidate),
              "reference": before, "candidate": after, "identicalPairs": matched,
              "referencePairFraction": matched / len(old) if old else None,
              "candidatePairFraction": matched / len(new) if new else None}
    if not before["complete"] or not after["complete"]:
        return dict(report, verdict="incomparable", reason="missing reach or incomplete physical coverage")
    a, b = before["water"], after["water"]
    if (before["length"] != 205.117 or a["pairs"] != 122 or a["maxGrowth"] != 27.233
            or a["medianWidth"] != 25.8505 or a["widthP95"] != 46.283):
        return dict(report, verdict="incomparable", reason="reference does not reproduce marsh-recheck")
    checks = {"maxGrowthAtMost9.078": b["maxGrowth"] <= 9.078,
              "medianAtLeast80Percent": b["medianWidth"] >= .8 * a["medianWidth"],
              "widthP95AtLeast80Percent": b["widthP95"] >= .8 * a["widthP95"]}
    return dict(report, checks=checks, verdict="passed" if all(checks.values()) else "revise")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--reference", type=Path, default=REFERENCE)
    args = parser.parse_args()
    print(json.dumps(compare(args.reference, args.candidate), indent=2))
