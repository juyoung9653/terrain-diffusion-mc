"""Compare finite preview spill surfaces and routing on the same exported terrain."""
import argparse
from collections import deque
import heapq
import json
import math
from pathlib import Path
import struct
from time import perf_counter

from flow_audit import neighbours, read_grid


def height_key(height):
    # Preserve Java Double.compare ordering, including -0.0 before +0.0.
    bits = int.from_bytes(struct.pack('>d', height), 'big')
    return ~bits if bits >> 63 else bits


def priority_flood(ground, roots, adjacent, use_fifo=False):
    level = [None] * len(ground)
    parent = [-1] * len(ground)
    heap = [(ground[i], i) for i in roots]
    heapq.heapify(heap)
    for rank, i in heap:
        level[i] = rank
    pit = deque()
    order = []
    while heap or pit:
        spill, i = pit.popleft() if pit else heapq.heappop(heap)
        order.append(i)
        for j in adjacent[i]:
            if level[j] is not None:
                continue
            level[j] = max(spill, ground[j])
            parent[j] = i
            if use_fifo and ground[j] <= spill:
                pit.append((spill, j))
            else:
                heapq.heappush(heap, (level[j], j))
    return level, parent, order


def reconstruction(ground, roots, adjacent):
    """Geodesic erosion from outlet markers, constrained by the terrain mask."""
    level = [math.inf] * len(ground)
    pending = deque(roots)
    queued = set(roots)
    for i in roots:
        level[i] = ground[i]
    while pending:
        i = pending.popleft()
        queued.remove(i)
        for j in adjacent[i]:
            spill = max(level[i], ground[j])
            if spill < level[j]:
                level[j] = spill
                if j not in queued:
                    queued.add(j)
                    pending.append(j)

    # Equal-height cells become eligible only when reached from an outlet.
    # Pre-sorting every cell by (level, index) would give incorrect flat parents.
    groups = {h: [] for h in set(level)}
    seen = set(roots)
    for i in roots:
        heapq.heappush(groups[level[i]], i)
    parent = [-1] * len(ground)
    order = []
    for spill, front in sorted(groups.items()):
        while front:
            i = heapq.heappop(front)
            order.append(i)
            for j in adjacent[i]:
                if j not in seen and max(spill, ground[j]) == level[j]:
                    seen.add(j)
                    parent[j] = i
                    heapq.heappush(groups[level[j]], j)
    if len(order) != len(ground):
        raise ValueError('Some reconstructed cells have no path to an outlet')
    return level, parent, order


def observations(plan, height, cells, spacing, sea_level, max_fill):
    level, parent, order = plan
    outlet = [-1] * len(cells)
    approved = [False] * len(cells)
    for i in order:
        p = parent[i]
        outlet[i] = i if p < 0 else outlet[p]
        approved[i] = height[level[i]] - cells[i][0] <= max_fill and (p < 0 or approved[p])
    ocean = [cells[r][2] and cells[r][0] <= sea_level for r in outlet]
    area = [runoff * spacing**2 for _, runoff, _ in cells]
    rendered = [a if valid and wet else 0.0 for a, valid, wet in zip(area, approved, ocean)]
    for i in reversed(order):
        p = parent[i]
        if p >= 0:
            area[p] += area[i]
            rendered[p] += rendered[i]
    return {'spill': level, 'downstream': parent, 'order': order, 'outlet': outlet,
            'oceanTerminal': ocean, 'physicalCatchment': area, 'renderedCatchment': rendered}


def compare(width, height, spacing, cells, sea_level, max_fill):
    if min(width, height, spacing) <= 0 or width * height != len(cells):
        raise ValueError('Invalid drainage grid dimensions')
    if any(not math.isfinite(h) or not math.isfinite(runoff) or runoff < 0 for h, runoff, _ in cells):
        raise ValueError('Invalid terrain height or runoff')
    if not math.isfinite(sea_level) or not math.isfinite(max_fill) or max_fill < 0:
        raise ValueError('Sea level must be finite and maximum fill must be finite and nonnegative')
    started = perf_counter()
    heights = {height_key(value): value for value, _, _ in cells}
    ground = [height_key(value) for value, _, _ in cells]
    roots = [i for i, (value, _, ocean) in enumerate(cells) if (ocean and value <= sea_level)
             or i % width in (0, width - 1) or i // width in (0, height - 1)]
    adjacent = [[j for j, _ in neighbours(i, width, height)] for i in range(len(cells))]
    result = {'cells': len(cells), 'roots': len(roots), 'sharedPreparationMs': (perf_counter() - started) * 1000}
    reference = None
    for name, solve in [('priority', priority_flood), ('reconstruction', reconstruction),
                        ('pitFifo', lambda g, r, a: priority_flood(g, r, a, use_fifo=True))]:
        started = perf_counter()
        plan = solve(ground, roots, adjacent)
        fields = observations(plan, heights, cells, spacing, sea_level, max_fill)
        elapsed = (perf_counter() - started) * 1000
        if reference is None:
            reference = fields
        result[name] = {'processingMs': elapsed, 'differentCells': {
            key: sum(a != b for a, b in zip(values, reference[key])) for key, values in fields.items()}}
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dem', type=Path)
    parser.add_argument('--window', type=int, nargs=4, metavar=('MIN_X','MIN_Z','MAX_X','MAX_Z'))
    parser.add_argument('--sea-level', type=float, default=62)
    parser.add_argument('--max-fill', type=float, default=1)
    args = parser.parse_args()
    xs, zs, spacing, cells = read_grid(args.dem, args.window)
    result = compare(len(xs), len(zs), spacing, cells, args.sea_level, args.max_fill)
    result.update(source=str(args.dem), bounds=[xs[0], zs[0], xs[-1], zs[-1]], spacing=spacing,
                  seaLevel=args.sea_level, maxFill=args.max_fill)
    print(json.dumps(result, indent=2))
