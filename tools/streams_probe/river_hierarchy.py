#!/usr/bin/env python3
"""Report directed river hierarchy from a native segment CSV.

Widths in this report are full *plan* widths (twice the CSV half-width), not
observed wetted or bankfull widths.  Topology is assembled from the complete
export before geometry is clipped to --bounds, so a window cannot create a
source or outlet.  An export may itself still be only a partial graph.
"""
from __future__ import annotations

import argparse
import json
import math
from collections import Counter, defaultdict, deque
from pathlib import Path

if __package__:
    from .river_segments import (EPSILON, Node, Segment, clip_parameters, inside_bounds, node_json,
                                node_key, point_at, read_marine_terminals, read_segments, width_bin)
else:
    from river_segments import (EPSILON, Node, Segment, clip_parameters, inside_bounds, node_json,
                                node_key, point_at, read_marine_terminals, read_segments, width_bin)


def _clipped_length_width(segment: Segment, bounds: tuple[float, float, float, float]) -> tuple[float, float] | None:
    parameters = clip_parameters(segment, bounds)
    if parameters is None:
        return None
    start, end = parameters
    x1, z1, _, w1 = point_at(segment, start)
    x2, z2, _, w2 = point_at(segment, end)
    return math.hypot(x2 - x1, z2 - z1), w1 + w2  # average full width


def _width_quantiles(values: list[tuple[float, float]]) -> dict[str, float]:
    percentiles = (10, 25, 50, 75, 90)
    total = sum(weight for _, weight in values)
    if total <= EPSILON:
        return {f"p{p}": 0.0 for p in percentiles}
    # All five thresholds use the same length-weighted distribution.
    running = 0.0
    result = {f"p{p}": values[-1][0] for p in percentiles}
    index = 0
    for value, weight in sorted(values):
        running += weight
        while running + EPSILON >= total * (percentiles[index] / 100):
            result[f"p{percentiles[index]}"] = value
            index += 1
            if index == len(percentiles):
                return result
    return result


def _components(nodes: set[Node], outgoing: dict[Node, set[Node]]) -> list[set[Node]]:
    adjacent: dict[Node, set[Node]] = {node: set() for node in nodes}
    for start, ends in outgoing.items():
        for end in ends:
            adjacent[start].add(end)
            adjacent[end].add(start)
    unseen, result = set(nodes), []
    while unseen:
        todo, component = [unseen.pop()], set()
        while todo:
            node = todo.pop()
            component.add(node)
            for neighbor in adjacent[node]:
                if neighbor in unseen:
                    unseen.remove(neighbor)
                    todo.append(neighbor)
        result.append(component)
    return sorted(result, key=lambda group: min(group))


def measure(segments: list[Segment], bounds: tuple[float, float, float, float],
            marine_terminals: dict[Node, bool] | None = None) -> dict:
    if not all(math.isfinite(value) for value in bounds) or not bounds[0] < bounds[2] or not bounds[1] < bounds[3]:
        raise ValueError("bounds require finite minX < maxX and minZ < maxZ")
    marine_terminals = marine_terminals or {}
    width_lengths: list[tuple[float, float]] = []
    histogram = Counter()
    for segment in segments:
        clipped = _clipped_length_width(segment, bounds)
        if clipped is not None and clipped[0] > EPSILON:
            length, width = clipped
            width_lengths.append((width, length))
            histogram[width_bin(width)] += length

    nodes: set[Node] = set()
    outgoing: dict[Node, set[Node]] = defaultdict(set)
    incoming: dict[Node, set[Node]] = defaultdict(set)
    edge_length: dict[tuple[Node, Node], float] = {}
    self_edges = parallel_edges = 0
    for segment in segments:
        start, end = node_key(segment.x1, segment.z1), node_key(segment.x2, segment.z2)
        if start == end:
            self_edges += 1
            continue
        nodes.update((start, end))
        edge = (start, end)
        length = math.hypot(segment.x2 - segment.x1, segment.z2 - segment.z1)
        if edge in edge_length:
            parallel_edges += 1
            edge_length[edge] = max(edge_length[edge], length)
            continue
        outgoing[start].add(end)
        incoming[end].add(start)
        edge_length[edge] = length

    component_rows = []
    terminal_rows = []
    first_join_lengths: list[float] = []
    invalid_components = 0
    for index, component in enumerate(_components(nodes, outgoing)):
        component_id = f"component-{index:03d}"
        local_out = {node: outgoing[node] & component for node in component}
        local_in = {node: incoming[node] & component for node in component}
        sources = sorted(node for node in component if not local_in[node] and local_out[node])
        terminals = sorted(node for node in component if not local_out[node] and local_in[node])
        indegree = {node: len(local_in[node]) for node in component}
        queue = deque(sorted(node for node in component if indegree[node] == 0))
        order = []
        while queue:
            node = queue.popleft()
            order.append(node)
            for end in sorted(local_out[node]):
                indegree[end] -= 1
                if indegree[end] == 0:
                    queue.append(end)
        cyclic = len(order) != len(component)
        ambiguous = len(terminals) != 1
        valid = not cyclic and not ambiguous
        component_rows.append({"id": component_id, "nodes": len(component), "sources": len(sources),
                               "confluences": sum(len(local_in[node]) >= 2 for node in component),
                               "terminals": len(terminals), "cycle": cyclic,
                               "multiTerminalAmbiguity": ambiguous, "dagMetricsAvailable": valid})
        if not valid:
            invalid_components += 1
            continue
        distances = {node: 0.0 for node in sources}
        for node in order:
            if node not in distances:
                continue
            for end in local_out[node]:
                distances[end] = max(distances.get(end, -math.inf), distances[node] + edge_length[(node, end)])
        for source in sources:
            if not inside_bounds(source, bounds):
                continue
            node, length = source, 0.0
            while len(local_out[node]) == 1:
                end = next(iter(local_out[node]))
                length += edge_length[(node, end)]
                node = end
                if len(local_in[node]) >= 2:
                    first_join_lengths.append(length)
                    break
        terminal = terminals[0]
        if inside_bounds(terminal, bounds):
            terminal_rows.append({"componentId": component_id, "terminal": node_json(terminal),
                                  "longestUpstreamArcLength": distances.get(terminal, 0.0),
                                  "upstreamSources": len(sources),
                                  "upstreamConfluences": sum(len(local_in[node]) >= 2 for node in component),
                                  "marineTerminalMatched": terminal in marine_terminals,
                                  "marineTerminalTrue": marine_terminals.get(terminal, False)})

    first_join_lengths.sort()
    return {
        "bounds": {"minX": bounds[0], "minZ": bounds[1], "maxX": bounds[2], "maxZ": bounds[3]},
        "segments": {"input": len(segments), "uniqueDirectedEdges": len(edge_length),
                     "parallelEdgesIgnored": parallel_edges, "selfEdgesIgnored": self_edges},
        "width": {"convention": "full plan width (2 * native CSV half-width); not proven wetted or bankfull width",
                  "lengthByFullWidthBin": {name: histogram.get(name, 0.0) for name in
                     ("lt_2", "2_to_4", "4_to_8", "8_to_16", "ge_16")},
                  "lengthWeightedQuantiles": _width_quantiles(width_lengths)},
        "firstOrderToFirstConfluence": {"scope": "Sources whose quantized node is inside bounds; each path uses the complete exported graph and may extend outside bounds.",
           "sourcesInsideBounds": sum(inside_bounds(node, bounds) for node in nodes if not incoming[node] and outgoing[node]),
           "count": len(first_join_lengths), "lengths": first_join_lengths,
           "countGe128": sum(value >= 128 for value in first_join_lengths),
           "countGe256": sum(value >= 256 for value in first_join_lengths),
           "countGe512": sum(value >= 512 for value in first_join_lengths)},
        "components": component_rows, "terminalsInsideBounds": terminal_rows,
        "scope": "Topology and path lengths use the complete exported graph before bounds clipping. An export may itself be partial; cyclic or multi-terminal components have no DAG hierarchy metrics. Only terminals inside bounds are reported."
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", type=Path, help="CSV with x1,z1,y1,w1,x2,z2,y2,w2")
    parser.add_argument("--bounds", nargs=4, type=float, required=True, metavar=("MIN_X", "MIN_Z", "MAX_X", "MAX_Z"))
    parser.add_argument("--marine-terminals", type=Path,
                        help="optional NaturalRiverAudit CSV with x,z,gradeY,fullWidth,marineWithin32 (legacy x,z,true allowed)")
    parser.add_argument("--output", type=Path, help="write JSON here instead of stdout")
    args = parser.parse_args()
    result = measure(read_segments(args.candidate), tuple(args.bounds),
                     read_marine_terminals(args.marine_terminals) if args.marine_terminals else None)
    encoded = json.dumps(result, indent=2, sort_keys=True) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(encoded, encoding="utf-8")
    else:
        print(encoded, end="")


if __name__ == "__main__":
    main()
