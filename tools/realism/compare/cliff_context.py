"""Reproduce a completed cliff audit from its after-world and inspect unexpected host breaks.

Requires complete paired coverage on the selected strips. Depth is below the occupied
surface (including snow). Neighbours are saved blocks, not evidence of write order.
"""
import argparse
from collections import Counter
from functools import lru_cache
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
from tools.realism.compare import cliff_audit as a


def nearby(pos):
    x, y, z = pos
    for dy in range(-4, 4):
        if y + dy >= 64:
            yield x, y + dy, z
    for dx, dz in a.NEIGHBOURS:
        yield x + dx, y, z + dz


def granite_groups(world, faces):
    """Trace six-connected granite through the wall, including buried blocks."""
    seeds = {p for p, (name, _, _) in faces.items() if name == "minecraft:granite"}
    if not seeds:
        return
    # Keep the search within twelve blocks of the observed granite envelope.
    bounds = [(min(axis) - 12, max(axis) + 12) for axis in zip(*seeds)]
    while seeds:
        group, todo, clipped = set(), [min(seeds)], False
        while todo:
            pt = x, y, z = todo.pop()
            if pt in group:
                continue
            if y < 64 or any(v < lo or v > hi for v, (lo, hi) in zip(pt, bounds)):
                clipped = True
                continue
            state = world.state(*pt)
            if not state or state[0] != "minecraft:granite":
                continue
            group.add(pt)
            todo.extend((x + dx, y, z + dz) for dx, dz in a.NEIGHBOURS)
            todo.extend(((x, y - 1, z), (x, y + 1, z)))
        seeds -= group
        yield group, clipped


def inspect(after, reference, keys):
    world = a.p.SavedWorld(a.p.world_path(after, 3, reference["seed"]))

    @lru_cache(None)
    def height(x, z):
        return a.p.surface(world, x, z)[0]

    sites, positions = {}, set()
    for sight in reference["sights"]:
        key = sight["id"]
        if key not in keys:
            continue
        points = a.strip(sight)
        if len(points) != reference["sites"][key]["comparableColumns"] or any(
                height(x + dx, z + dz) is None for x, z in points for dx, dz in (*a.NEIGHBOURS, (0, 0))):
            raise ValueError(f"Incomplete or different transect coverage at {key}")
        faces, skipped = a.sample(world, points, height)
        groups = list(granite_groups(world, faces))
        sites[key] = faces, skipped, groups
        for point in faces:
            positions.update(nearby(point))
        for group, clipped in groups:
            positions.update(group)
    if sites.keys() != set(keys):
        raise ValueError("Unknown transect requested")
    expected, hashes = a.expected_beds(reference["seed"], sorted(positions))
    if hashes != reference["sources"]:
        raise ValueError("BedProbe or production sources differ from the original audit")

    def cell(pos):
        state = world.state(*pos)
        return dict(xyz=pos, saved=state[0] if state else None, expected=expected[pos])

    def endpoint(pos, faces):
        return dict(**cell(pos), depth=faces[pos][1], neighbours=[cell(q) for q in nearby(pos) if q != pos])

    result = {}
    for key, (faces, skipped, groups) in sites.items():
        records = []

        def add(left, right, kinds):
            records.append(dict(kinds=kinds, first=endpoint(left, faces), second=endpoint(right, faces),
                                exposedTowards=sorted(faces[left][2] & faces[right][2])))

        stats = a.summarize(faces, skipped, expected, add)
        if json.loads(json.dumps(stats)) != reference["sites"][key]["after"]:
            raise ValueError(f"Original measurements did not reproduce at {key}")
        result[key] = dict(breaks=records, granite=[dict(
            count=len(g), touchesWindow=clipped, xyzBounds=[(min(v), max(v)) for v in zip(*g)],
            expected=dict(Counter(expected[p] for p in g)), exposed=len(g & faces.keys()),
            depths=dict(Counter(height(x, z) - y for x, y, z in g)),
            chunks=sorted({(x // 16, z // 16) for x, _, z in g})) for g, clipped in groups])
    if not world.stable() or any(reference["regionHashes"]["after"].get(k) != v for k, v in world.hashes.items()):
        raise ValueError("Saved regions differ from the original audit")
    return dict(seed=reference["seed"], regionHashes=world.hashes, sources=hashes, sites=result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--audit", type=Path, required=True)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--sites", nargs="+", default=["coast", "divide"])
    args = parser.parse_args()
    print(json.dumps(inspect(args.after, a.p.read(args.audit), args.sites), ensure_ascii=False, indent=2))
