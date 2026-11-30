"""Compare a proposed noise-fill ceiling with blocks in completed native surface-audit chunks."""
import argparse
from collections import Counter
import csv
import gzip
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from biome_iteration.measure import AIR, SavedWorld, nbt_fields


def vertical_window(noise, dimension):
    cell = 4 * noise["size_vertical"]
    bottom = max(noise["min_y"], dimension["min_y"])
    end = min(noise["min_y"] + noise["height"], dimension["min_y"] + dimension["height"])
    if cell <= 0 or end <= bottom or bottom % cell or end % cell:
        raise ValueError("expected a non-empty, cell-aligned vertical generation range")
    return bottom, end, cell


def ceiling(ground_max, sea, padding, bottom, end, cell):
    if padding < 0:
        raise ValueError("padding must be non-negative")
    # Minecraft's sea level is the first air height, ground_max the last solid block.
    first_air = max(ground_max + 1, sea) + padding
    return min(end, max(bottom, -(-first_air // cell) * cell))


def registry_id(path, folder):
    parts = path.resolve().parts
    index = max(i for i, name in enumerate(parts) if name == "data")
    key = Path(*parts[index+2:]).relative_to(folder).with_suffix("")
    return parts[index+1] + ":" + key.as_posix()


def audit(world_dir, settings_path, dimension_path, padding):
    fields = nbt_fields(gzip.decompress((world_dir / "level.dat").read_bytes()))
    origin = ("Data", "WorldGenSettings", "dimensions", "minecraft:overworld")
    settings_id = registry_id(settings_path, "worldgen/noise_settings")
    dimension_id = registry_id(dimension_path, "dimension_type")
    if (fields[origin + ("generator", "settings")][3] != settings_id
            or fields[origin + ("type",)][3] != dimension_id):
        raise ValueError("settings must match the registry IDs in the saved Overworld")
    settings = json.loads(settings_path.read_text(encoding="utf8"))
    dimension = json.loads(dimension_path.read_text(encoding="utf8"))
    bottom, end, cell = vertical_window(settings["noise"], dimension)
    width = 4 * settings["noise"]["size_horizontal"]
    if width <= 0 or 16 % width:
        raise ValueError("unsupported horizontal noise cell size")
    columns = {}
    for path in sorted(world_dir.glob("td-streams-probe-surface-audit-*.csv")):
        with path.open(encoding="utf-8", newline="") as src:
            for row in csv.DictReader(src):
                x, z = int(row["x"]), int(row["z"])
                chunk = columns.setdefault((x // 16, z // 16), {})
                if (x, z) in chunk:
                    raise ValueError(f"duplicate native column at {x},{z}")
                chunk[x, z] = int(row["originalGroundY"])
    if not columns or any(len(column) != 256 for column in columns.values()):
        raise ValueError("expected a full native base-height census for each sampled chunk")
    world = SavedWorld(world_dir)
    summary = []
    for (cx, cz), ground in sorted(columns.items()):
        cutoff = ceiling(max(ground.values()), settings["sea_level"], padding, bottom, end, cell)
        blocks = Counter()
        fluid_blocks = 0
        for x, z in ground:
            for y in range(cutoff, end):
                state = world.state(x, y, z)
                if state is not None and state[0] not in AIR:
                    name, wet = state
                    blocks[name] += 1
                    fluid_blocks += wet or name == "minecraft:lava"
        # Read one block even if the proposed ceiling leaves no upper cells.
        world.state(cx*16, bottom, cz*16)
        summary.append({"chunk": [cx, cz], "maximumOriginalGround": max(ground.values()), "ceiling": cutoff,
                        "upperNoiseCells": (16 // width)**2 * ((end-cutoff) // cell),
                        "totalNoiseCells": (16 // width)**2 * ((end-bottom) // cell),
                        "upperNonAirBlocks": blocks.total(), "upperBlockCounts": dict(blocks),
                        "upperWaterloggedOrVanillaFluidBlocks": fluid_blocks})
    if world.missing_chunks or world.non_full_chunks or not world.stable():
        raise ValueError("missing, non-FULL or changed saved chunk")
    return {"stage": "saved FULL chunks after decoration", "world": str(world_dir.resolve()),
            "settings": settings_id, "dimension": dimension_id, "minY": bottom, "endY": end,
            "verticalCellHeight": cell, "padding": padding, "chunks": summary,
            "regionSha256": world.hashes}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path)
    parser.add_argument("--noise-settings", required=True, type=Path, help="active noise settings registry JSON")
    parser.add_argument("--dimension-type", required=True, type=Path, help="active dimension type registry JSON")
    parser.add_argument("--padding", default=0, type=int, help="blocks above the highest ground or sea level")
    args = parser.parse_args()
    print(json.dumps(audit(args.world, args.noise_settings, args.dimension_type, args.padding), indent=2))
