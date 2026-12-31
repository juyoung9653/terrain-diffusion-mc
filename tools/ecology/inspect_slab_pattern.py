"""Count overlapping 2x2 and 3x3 checkerboards on a closed, saved surface."""
import argparse
import json
from pathlib import Path

try:
    from .compare_saved_vegetation import WorldReader
except ImportError:
    from compare_saved_vegetation import WorldReader


# X and Z of the north-west corner, side, excluded border. The 128-wide
# observations retain the same two-cell margin used in the height comparison.
SITES = {
    "ridge": (544, -608, 128, 2), "grass": (320, -608, 128, 2), "river": (416, -432, 128, 2),
    "ridge16": (634, -520, 16, 0), "grass16": (430, -570, 16, 0), "river16": (526, -322, 16, 0),
}


def count(grid):
    diagonal = isolated = checker = 0
    previous = []
    for z, row in enumerate(grid):
        current = [False] * len(row)
        for x, value in enumerate(row):
            if x and z and value == grid[z-1][x-1] != row[x-1] == grid[z-1][x]:
                diagonal += 1
                current[x] = True
                # Four adjoining 2x2 checks form one complete 3x3 checkerboard.
                if current[x-1] and previous[x-1] and previous[x]:
                    checker += 1
            if value and 0 < x < len(row)-1 and 0 < z < len(grid)-1:
                isolated += not (row[x-1] or row[x+1] or grid[z-1][x] or grid[z+1][x])
        previous = current
    return dict(columns=sum(map(sum, grid)), diagonal2x2=diagonal, isolated=isolated, checker3x3=checker)


def measure(reader, x0, z0, side, margin):
    def column(x, z):
        row = reader.column(x, z)
        if row is None:
            raise ValueError(f"Missing full column at {x}, {z}")
        _, ground, plant, _ = row
        return (ground.startswith("terrain_slabs:"), ground == "terrain_slabs:grass_slab",
                ground in ("minecraft:grass_block", "terrain_slabs:grass_slab"), bool(plant))

    cells = [[column(x0+x, z0+z) for x in range(side)] for z in range(side)]
    interior = [row[margin:side-margin] for row in cells[margin:side-margin]]
    return {name: count([[cell[i] for cell in row] for row in interior])
            for i, name in enumerate(("allSlabs", "grassSlabs", "allTurf", "groundPlants"))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    parser.add_argument("--site", choices=SITES, action="append")
    args = parser.parse_args()
    reader = WorldReader(args.world)
    report = {name: measure(reader, *SITES[name]) for name in args.site or SITES}
    if not reader.unchanged():
        raise RuntimeError("Saved regions changed during the measurement")
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
