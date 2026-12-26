"""Compare saved Streams 3 plans by shared tiles or nearest networks at fixed coordinates."""
from __future__ import annotations

import argparse
from collections import defaultdict
import json
import math
from pathlib import Path
from statistics import median

if __package__:
    from .compare_river_width import audit, identity, p95
    from .prepare_streams_experiment import boundary_links
else:
    from compare_river_width import audit, identity, p95
    from prepare_streams_experiment import boundary_links

SITES = ((460, -582), (-1536, -2416))


def mainstems(edges):
    """Longest path to each saved terminal, excluding networks with downstream splits."""
    incoming, outgoing = defaultdict(set), defaultdict(set)
    for a, b in edges:
        incoming[b[:2]].add(a[:2])
        outgoing[a[:2]].add(b[:2])
    lengths = {}
    terminals = incoming.keys() - outgoing.keys()
    for end in terminals:
        queue = [(end, 0.)]
        longest = 0.
        while queue:
            point, distance = queue.pop()
            # With a unique downstream path, no cycle can reach this terminal.
            if len(outgoing.get(point, ())) > 1:
                break
            longest = max(longest, distance)
            for source in incoming.get(point, ()):
                queue.append((source, distance + math.dist(point, source)))
        else:
            lengths[end] = longest
    return lengths, len(terminals) - len(lengths)


def summarize(edges, lakes, bounds):
    stems, excluded = mainstems(edges)
    lengths = list(stems.values())
    downstream = {b[:2] for _, b in edges}
    sources = [2 * a[3] for a, _ in edges if a[:2] not in downstream]
    rows = list(audit.windows(edges, lakes, bounds, span=16, margin=32, above_grade=66))
    report = {
        "savedMainstems": len(stems), "excludedSplitTerminals": excluded,
        "under768": sum(length < 768 for length in lengths),
        "medianLength": round(median(lengths), 2) if lengths else None,
        "maxLength": round(max(lengths), 2) if lengths else None,
        "sourceWidthP95": round(p95(sources), 3) if sources else None,
        "windows": len(rows),
        "widthP95": p95([row["widthFrom"] for row in rows]) if rows else None,
        "growthP95": p95([row["growth"] for row in rows]) if rows else None,
        "peak": max(rows, key=lambda row: row["growth"], default=None),
    }
    return report, stems, rows


def compare(reference, candidate, bounds):
    seed, scale = identity(reference)
    if identity(candidate) != (seed, scale):
        raise ValueError("Seed and TD scale must match")
    folders = [path / "streamsreflowing/minecraft_overworld" for path in (reference, candidate)]
    sizes = [int((folder / "watershed.pin").read_text()) for folder in folders]
    if sizes[0] != sizes[1]:
        raise ValueError("Different watershed sizes cannot be compared by tile")
    names = [{path.name for path in folder.glob("r.*.srn")} for folder in folders]
    shared = names[0] & names[1]
    if not shared:
        raise ValueError("No common saved river tiles")
    results = []
    for folder in folders:
        version, edges, lakes = audit.read_graph(folder, filenames=shared)
        if version != 36:
            raise ValueError("Expected Streams 3.0.0-pre218 plans")
        results.append(summarize(edges, lakes, bounds))
    (before, old, old_rows), (after, new, new_rows) = results
    report = {"seed": seed, "scale": scale, "watershed": sizes[0], "sharedTiles": sorted(shared),
              "widthBounds": bounds, "reference": before, "candidate": after,
              "matchingTerminalXZ": len(old.keys() & new.keys()),
              "unmatchedLongTerminalXZ": sum(length >= 768 and end not in new for end, length in old.items())}
    if old_rows:
        peak = before["peak"]
        # audit.windows reports X/Z to two decimals. A moved channel is not a zero-width result.
        matches = [row for row in new_rows if row["from"] == peak["from"] and row["to"] == peak["to"]]
        report["candidateAtReferencePeakRoundedXZ"] = matches[0] if len(matches) == 1 else None
    return report


def components(edges):
    """Group the saved segments by X/Z connectivity. Include upstream branches."""
    touching = defaultdict(list)
    for i, (a, b) in enumerate(edges):
        touching[a[:2]].append(i)
        touching[b[:2]].append(i)
    while touching:
        todo = [next(iter(touching))]
        indices = set()
        while todo:
            for index in touching.pop(todo.pop(), ()):
                if index not in indices:
                    indices.add(index)
                    a, b = edges[index]
                    todo.extend((a[:2], b[:2]))
        yield [edges[index] for index in sorted(indices)]


def site_networks(folder, size, sites):
    version, edges, lakes = audit.read_graph(folder)
    if version != 36:
        raise ValueError("Expected Streams 3.0.0-pre218 plans")
    # A plate filename is a lattice key, not a rectangular coverage guarantee.
    # The closest saved network may move or be far from the original site.
    nearest = {}
    for index, group in enumerate(components(edges)):
        for site in sites:
            channel = audit.nearest_channel(group, (), *site)["nearestSavedSegment"]
            if site not in nearest or channel["distance"] < nearest[site][0]["distance"]:
                nearest[site] = channel, index, group
    groups, records, nodes = {}, [], set()
    long_count = 0
    for site in sites:
        record = {"at": site, "lake": audit.lake_at(lakes, *site), "nearestSavedSegment": None}
        records.append(record)
        if site not in nearest:
            continue
        channel, key, group = nearest[site]
        if key not in groups:
            nodes.update(point[:2] for edge in group for point in edge)
            bounds = (-math.inf, -math.inf, math.inf, math.inf)
            report, stems, _ = summarize(group, lakes, bounds)
            count = sum(length >= 3000 for length in stems.values())
            long_count += count
            groups[key] = dict(report, network=len(groups), atLeast3000=count)
        record.update(nearestSavedSegment=channel, network=groups[key]["network"])
    return {"watershed": size, "sites": records, "networks": list(groups.values()),
            "savedMainstems": sum(g["savedMainstems"] for g in groups.values()),
            "atLeast3000": long_count, "boundaryCandidates": boundary_links(folder, nodes=nodes)}


def compare_sites(reference, candidate, sites=SITES):
    seed, scale = identity(reference)
    if identity(candidate) != (seed, scale):
        raise ValueError("Seed and TD scale must match")
    folders = [path / "streamsreflowing/minecraft_overworld" for path in (reference, candidate)]
    sizes = [int((folder / "watershed.pin").read_text()) for folder in folders]
    if sizes[0] == sizes[1]:
        raise ValueError("Use the shared-tile comparison for equal watershed sizes")
    return {"seed": seed, "scale": scale,
            "scope": "Nearest saved networks only. Unverified coverage, no source-to-sea or physical water claim.",
            "reference": site_networks(folders[0], sizes[0], sites),
            "candidate": site_networks(folders[1], sizes[1], sites)}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("candidate", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--width-bounds", nargs=4, type=int, default=(-2048, -2048, 2048, 2048))
    mode.add_argument("--by-site", action="store_true",
                      help=f"Different watershed sizes only. Inspect nearest saved networks at {SITES}.")
    args = parser.parse_args()
    result = (compare_sites(args.reference, args.candidate) if args.by_site
              else compare(args.reference, args.candidate, args.width_bounds))
    print(json.dumps(result, indent=2))
