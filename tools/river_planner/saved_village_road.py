"""Plan a four-block A* footpath between two confirmed village starts in a saved Java world. Read-only."""

import argparse
import csv
import functools
import hashlib
import heapq
import json
import math
from pathlib import Path
import runpy
import struct

ROOT = Path(__file__).resolve().parents[2]
anvil = runpy.run_path(str(ROOT / "tools/fps_probe/find_saved_scene.py"))
columns = runpy.run_path(str(ROOT / "tools/ecology/map_saved.py"))["chunk_columns"]
NATURAL = {
    "grass_block",
    "dirt",
    "coarse_dirt",
    "podzol",
    "mycelium",
    "sand",
    "red_sand",
    "stone",
    "gravel",
    "mud",
    "clay",
    "moss_block",
    "rooted_dirt",
    "calcite",
    "dirt_path",
    "terracotta",
    "sandstone",
    "red_sandstone",
    "andesite",
    "diorite",
    "granite",
    "tuff",
}


def array(raw, field, kind, fmt):
    if field is None or field[0] != kind:
        return ()
    _, start, end, _ = field
    size = struct.unpack_from(">i", raw, start)[0]
    if end - start - 4 != struct.calcsize(fmt) * size:
        raise ValueError("bad saved structure array")
    return struct.unpack_from(">" + fmt * size, raw, start + 4)


class Terrain:
    def __init__(self, world, channel_cells=(), excluded=()):
        self.world = world
        if not (world / "level.dat").is_file():
            raise ValueError("expected a saved world")
        self.regions = {}
        self.unavailable = set()
        self.channel_cells = set(channel_cells)
        self.excluded = list(excluded)

    @functools.lru_cache(maxsize=32)
    def region(self, rx, rz):
        file = self.world / "region" / f"r.{rx}.{rz}.mca"
        if not file.exists():
            return None
        data = file.read_bytes()
        self.regions[file] = hashlib.sha256(data).hexdigest()
        return data

    def raw(self, cx, cz):
        region = self.region(cx >> 5, cz >> 5)
        return None if region is None else anvil["read_chunk"](region, cx, cz)

    @functools.lru_cache(maxsize=512)
    def structures(self, cx, cz):
        raw = self.raw(cx, cz)
        if raw is None:
            return {}, [], False
        fs = anvil["nbt_fields"](raw)
        starts = {}
        refs = set()
        for path, value in fs.items():
            if (
                len(path) == 4
                and path[:2] == ("structures", "starts")
                and path[-1] == "id"
                and value[3] != "INVALID"
            ):
                key = path[2]
                boxes = []
                for k, v in fs.items():
                    if (
                        k[:4] == ("structures", "starts", key, "Children")
                        and len(k) == 6
                        and k[-1] == "BB"
                    ):
                        box = array(raw, v, 11, "i")
                        if len(box) == 6:
                            boxes.append(box)
                if boxes:
                    starts[key] = boxes
            if len(path) == 3 and path[:2] == ("structures", "References"):
                for value in array(raw, value, 12, "q"):
                    rx = struct.unpack(">i", struct.pack(">I", value & 0xFFFFFFFF))[0]
                    refs.add((rx, value >> 32, path[2]))
        return starts, refs, fs.get(("Status",), (0, 0, 0, ""))[3] == "minecraft:full"

    def village(self, cx, cz):
        matches = {
            k: v
            for k, v in self.structures(cx, cz)[0].items()
            if "village" in k.split(":")[-1]
        }
        if len(matches) != 1:
            raise ValueError(
                f"expected one saved village start with pieces at {cx},{cz}"
            )
        return next(iter(matches.items()))

    @functools.lru_cache(maxsize=512)
    def surface(self, cx, cz):
        starts, refs, full = self.structures(cx, cz)
        if not full:
            self.unavailable.add((cx, cz))
            return {}, []
        boxes = [box for entry in starts.values() for box in entry]
        for rx, rz, key in refs:
            owning = self.structures(rx, rz)[0].get(key)
            if owning is None:
                return {}, []
            boxes.extend(owning)
        raw = self.raw(cx, cz)
        grid = columns(raw)
        slab_columns = {
            k: v for k, v in grid.items() if v[0].startswith("terrain_slabs:")
        }
        if slab_columns:
            fs = anvil["nbt_fields"](raw)
            for key, y_field in fs.items():
                if len(key) != 3 or key[0] != "sections" or key[-1] != "Y":
                    continue
                sy = y_field[3]
                targets = [(k, v) for k, v in slab_columns.items() if v[2] // 16 == sy]
                if not targets:
                    continue
                prefix = key[:2] + ("block_states",)
                names = {
                    int(k[-2]): v[3]
                    for k, v in fs.items()
                    if k[:3] == prefix and len(k) == 6 and k[-1] == "Name"
                }
                indices = anvil["packed_values"](
                    raw, fs.get(prefix + ("data",)), len(names), 4096, 4
                )
                for k, (name, biome, y) in targets:
                    state = prefix + (
                        "palette",
                        str(indices[(y & 15) * 256 + k]),
                        "Properties",
                    )
                    if (
                        fs.get(state + ("waterlogged",), (0, 0, 0, "false"))[3]
                        == "true"
                    ):
                        grid.pop(k)
                    elif fs.get(state + ("type",), (0, 0, 0, ""))[3] == "bottom":
                        grid[k] = (name, biome, y - 0.5)
        return grid, boxes

    @functools.lru_cache(maxsize=100000)
    def cell(self, x, z):
        grid, boxes = self.surface(x >> 4, z >> 4)
        data = grid.get((z & 15) * 16 + (x & 15))
        if (
            not data
            or (x, z) in self.channel_cells
            or any(ax <= x <= bx and az <= z <= bz for ax, az, bx, bz in self.excluded)
        ):
            return None
        block, biome, y = data
        # Protect the volume occupied by the path and its headroom. A deep mineshaft can span a whole valley.
        if any(
            ax <= x <= bx and az <= z <= bz and ay <= y + 2 and by >= y - 1
            for ax, ay, az, bx, by, bz in boxes
        ):
            return None
        namespace, material = block.split(":", 1)
        if namespace == "terrain_slabs" and material.endswith("_slab"):
            material = material[:-5]
            material = {
                "grass": "grass_block",
                "coarse": "coarse_dirt",
                "path": "dirt_path",
            }.get(material, material)
        elif namespace != "minecraft":
            return None
        if material not in NATURAL and not material.endswith("_terracotta"):
            return None
        return y, (
            1.8
            if any(name in biome for name in ("river", "ocean", "lake"))
            else 1.4
            if any(b in biome for b in ("swamp", "mangrove", "beach"))
            else 1.0
        )


def approaches(boxes, cell, origin=(0, 0)):
    # Check a grass/soil access point one grid step outside each actual piece. Never enter a protected box.
    points = set()
    ox, oz = origin
    for ax, _, az, bx, _, bz in boxes:
        xmin = ((ax - ox) // 4 - 1) * 4 + ox
        xmax = ((bx - ox) // 4 + 1) * 4 + ox
        zmin = ((az - oz) // 4 - 1) * 4 + oz
        zmax = ((bz - oz) // 4 + 1) * 4 + oz
        points.update(
            (x, z)
            for x in range(xmin, xmax + 1, 4)
            for z in (zmin, zmax)
            if az - 7 <= z <= bz + 7
        )
        points.update(
            (x, z)
            for z in range(zmin, zmax + 1, 4)
            for x in (xmin, xmax)
            if ax - 7 <= x <= bx + 7
        )
    return sorted(p for p in points if cell(*p) is not None)


def search(starts, goals, cell, budget):
    if budget <= 0:
        raise ValueError("positive node budget required")
    if not starts or not goals:
        return {"status": "no_saved_access", "expanded": 0}
    goals = set(goals)
    gx = [x for x, _ in goals]
    gz = [z for _, z in goals]
    min_x, max_x, min_z, max_z = min(gx), max(gx), min(gz), max(gz)

    def heuristic(x, z):
        return max(0, min_x - x, x - max_x) + max(0, min_z - z, z - max_z)

    costs = {p: 0.0 for p in starts}
    previous = {}
    peak = {p: 0 for p in starts}
    queue = [(heuristic(*p), 0.0, p) for p in starts]
    heapq.heapify(queue)
    expanded = 0
    while queue and expanded < budget:
        _, cost, point = heapq.heappop(queue)
        if cost != costs[point]:
            continue
        if point in goals:
            path = [point]
            while path[-1] in previous:
                path.append(previous[path[-1]])
            path.reverse()
            length = (len(path) - 1) * 4
            direct = math.dist(path[0], path[-1])
            return {
                "status": "connected",
                "expanded": expanded,
                "path": path,
                "lengthBlocks": length,
                "detourRatio": length / direct if direct else 1.0,
                "maxSingleBlockRise": peak[point],
                "waterCrossings": 0,
            }
        expanded += 1
        x, z = point
        for dx, dz in ((0, -1), (-1, 0), (1, 0), (0, 1)):
            line = [cell(x + i * dx, z + i * dz) for i in range(5)]
            if any(c is None for c in line):
                continue
            rises = [abs(a[0] - b[0]) for a, b in zip(line, line[1:])]
            if max(rises) > 1:
                continue
            end = (x + 4 * dx, z + 4 * dz)
            proposed = cost + sum(c[1] for c in line[1:]) + 2 * sum(rises)
            if proposed >= costs.get(end, math.inf):
                continue
            costs[end] = proposed
            previous[end] = point
            peak[end] = max(peak[point], max(rises))
            heapq.heappush(queue, (proposed + heuristic(*end), proposed, end))
    return {
        "status": "budget_exhausted" if queue else "no_saved_path",
        "expanded": expanded,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument(
        "--starts",
        type=int,
        nargs=4,
        required=True,
        metavar=("CX1", "CZ1", "CX2", "CZ2"),
    )
    parser.add_argument("--budget", type=int, default=8000)
    parser.add_argument(
        "--grid-origin", type=int, nargs=2, default=(0, 0), metavar=("X", "Z")
    )
    parser.add_argument("--channels", type=Path, help="native x,z,inChannel,lakeAt CSV")
    parser.add_argument(
        "--exclude",
        type=int,
        nargs=4,
        action="append",
        default=[],
        metavar=("MINX", "MINZ", "MAXX", "MAXZ"),
        help="protected player site",
    )
    args = parser.parse_args()
    if args.output.resolve().is_relative_to(args.world.resolve()):
        parser.error("write outside the input world")
    channel_cells = set()
    if args.channels:
        with args.channels.open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(stream):
                if (
                    row["inChannel"].lower() == "true"
                    or row.get("lakeAt", "false").lower() == "true"
                ):
                    channel_cells.add((int(row["x"]), int(row["z"])))
    terrain = Terrain(args.world, channel_cells, args.exclude)
    a, b = tuple(args.starts[:2]), tuple(args.starts[2:])
    if a == b:
        parser.error("village starts must be distinct")
    ida, va = terrain.village(*a)
    idb, vb = terrain.village(*b)
    s = approaches(va, terrain.cell, args.grid_origin)
    g = approaches(vb, terrain.cell, args.grid_origin)
    result = search(s, g, terrain.cell, args.budget)
    if any(
        hashlib.sha256(p.read_bytes()).hexdigest() != d
        for p, d in terrain.regions.items()
    ):
        raise ValueError("world changed during read")
    result.update(
        starts=[
            {"chunk": a, "id": ida, "pieces": len(va), "access": len(s)},
            {"chunk": b, "id": idb, "pieces": len(vb), "access": len(g)},
        ],
        budget=args.budget,
        gridOrigin=args.grid_origin,
        missingOrIncompleteChunks=len(terrain.unavailable),
        forcedChunks=0,
        suppliedNativeWaterCells=len(channel_cells),
        protectedPlayerAreas=args.exclude,
        regionHashes={p.name: d for p, d in terrain.regions.items()},
    )
    args.output.write_text(json.dumps(result, indent=2), encoding="utf8")
    print(result["status"], result["expanded"], [len(s), len(g)])


if __name__ == "__main__":
    main()
