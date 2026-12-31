"""Measure 16-block surface bias in completed chunks. A four-dirt stack is
an observed layer pattern, not proof of which feature painted the column."""
import argparse
from collections import Counter
import json
from pathlib import Path

try:
    from .inspect_slab_pattern import SITES, WorldReader
except ImportError:
    from inspect_slab_pattern import SITES, WorldReader


def measure(reader, x0, z0, side):
    if x0 % 16 or z0 % 16 or side <= 0 or side % 16:
        raise ValueError("Use whole chunks")
    zones = {name: Counter() for name in ("interior", "edge", "corner")}
    rings = [Counter() for _ in range(5)]
    by_x, by_z = ([Counter() for _ in range(16)] for _ in range(2))
    for z in range(z0, z0+side):
        for x in range(x0, x0+side):
            column = reader.column(x, z)
            if column is None:
                raise ValueError(f"Missing full column at {x}, {z}")
            y, ground, plant, _ = column
            slab = ground == "terrain_slabs:grass_slab"
            turf = slab or ground == "minecraft:grass_block"
            # A generated grass slab replaces the turf underneath with dirt.
            # Count four soil layers BELOW that original turf, not the slab.
            four = turf and all(reader.block(x, y-int(slab)-i, z) == "minecraft:dirt"
                                for i in range(1, 5))
            lx, lz = x % 16, z % 16
            dx, dz = min(lx, 15-lx), min(lz, 15-lz)
            region = "corner" if dx == dz == 0 else "edge" if min(dx, dz) == 0 else "interior"
            counts = dict(columns=1, turf=int(turf), grassBlock=int(turf and not slab), grassSlab=int(slab),
                          plants=int(bool(plant)), shortGrass=int(plant == "minecraft:short_grass"),
                          turfOverFourDirt=int(four), plantedOverFourDirt=int(four and bool(plant)))
            for group in (zones[region], rings[min(dx, dz, 4)], by_x[lx], by_z[lz]):
                group.update(counts)
    return dict(zones=zones, distanceFromEdgeCappedAt4=rings,
                localX=by_x, localZ=by_z)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    sites = ("ridge", "grass", "river")
    parser.add_argument("--site", choices=sites, action="append")
    parser.add_argument("--json", action="store_true", help="Print full counts by local position")
    args = parser.parse_args()
    reader = WorldReader(args.world)
    data = {site: measure(reader, *SITES[site][:3]) for site in args.site or sites}
    if not reader.unchanged():
        raise RuntimeError("Saved regions changed during inspection")
    if args.json:
        print(json.dumps(data))
        return
    def pct(groups, field):
        return " ".join(f"{100*g[field]/g['columns']:.2f}" for g in groups)

    print("percent of columns | interior, edge excluding corners, corners | distance 0,1,2,3,4+")
    for name, result in data.items():
        for field in ("turf", "grassBlock", "plants", "turfOverFourDirt", "plantedOverFourDirt"):
            print(name, field, pct(result["zones"].values(), field), "|",
                  pct(result["distanceFromEdgeCappedAt4"], field))


if __name__ == "__main__":
    main()
