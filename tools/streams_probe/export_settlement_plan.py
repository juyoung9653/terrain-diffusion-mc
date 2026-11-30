"""Export an immutable settlement input from a saved Streams native network survey. Reads the source world only."""
from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import io
import math
import os
from pathlib import Path
import runpy
import tempfile

from river_metrics import read_segments

ROOT = Path(__file__).resolve().parents[2]
NBT = runpy.run_path(str(ROOT / "tools/river_planner/prepare-playtest.py"))["nbt_fields"]
FILENAME = "td-settlement-rivers-v1.csv"


def read_nbt(path: Path):
    return NBT(gzip.decompress(path.read_bytes()))


def world_identity(world: Path):
    level = read_nbt(world / "level.dat")
    river = read_nbt(world / "data/terrain_diffusion_natural_rivers.dat")
    settings = read_nbt(world / "data/terrain_diffusion_world_settings.dat")
    seed = level["Data", "WorldGenSettings", "seed"][3]
    # The TD world-settings codec omits its default scale from older and new saves.
    saved_scale = settings.get(("data", "scale"))
    scale = 2 if saved_scale is None else saved_scale[3]
    if (river["data", "seed"][3], river["data", "scale"][3]) != (seed, scale):
        raise ValueError("world seed and scale disagree with the saved river settings")
    return seed, scale, river["data", "version"][3], river["data", "enabled"][3] == 1


def export(world: Path, output: Path, expected_seed: int, expected_scale: int):
    seed, scale, version, enabled = world_identity(world)
    if (seed, scale) != (expected_seed, expected_scale):
        raise ValueError(f"source world is seed {seed}, scale {scale}")
    if output.name != FILENAME:
        raise ValueError(f"output filename must be {FILENAME}")
    if output.resolve().is_relative_to(world.resolve()):
        raise ValueError("select an output directory outside the source save")
    if output.exists():
        raise FileExistsError(f"output already exists: {output}")
    graph = world / "td-natural-river-network.csv"
    profile = world / "td-natural-river-profile.txt"
    controls = dict(line.split("=", 1) for line in profile.read_text(encoding="utf-8").splitlines() if "=" in line)
    if (controls.get("coverageMethod") != "engine.platesNear" or int(controls["plateCount"]) < 1
            or controls["enabled"] != str(enabled).lower() or int(controls["version"]) != version):
        raise ValueError("native export does not match the saved river profile and measured plate coverage")
    bounds = tuple(int(v) for v in controls["bounds"].split(","))
    if len(bounds) != 4 or bounds[0] >= bounds[2] or bounds[1] >= bounds[3]:
        raise ValueError("native export has invalid coverage bounds")
    if not 0 < graph.stat().st_size <= 32 * 1024 * 1024:
        raise ValueError("unsupported native export size")
    before = hashlib.sha256(graph.read_bytes()).hexdigest()
    segments = read_segments(graph)
    if len(segments) > 100000:
        raise ValueError("too many native reaches for the bounded index")
    for s in segments:
        if max(s.w1, s.w2) > 256 or math.hypot(s.x2 - s.x1, s.z2 - s.z1) > 4096:
            raise ValueError("unsupported reach length or half-width")
    raw = graph.read_bytes()
    if hashlib.sha256(raw).hexdigest() != before:
        raise ValueError("source graph changed during export")
    if next(csv.reader(io.StringIO(raw.decode("utf-8")))) != ["x1","z1","y1","w1","x2","z2","y2","w2"]:
        raise ValueError("unexpected native reach field order")
    header = ",".join(str(v) for v in ("TD_SETTLEMENT_RIVERS_V1", seed, scale, *bounds)) + "\n"
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = None
    try:
        with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as sink:
            temp = Path(sink.name)
            sink.write(header.encode("ascii"))
            sink.write(raw)
        # Atomic create-if-absent in the same directory. The temporary name is then unlinked.
        os.link(temp, output)
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)
    print(f"{len(segments)} native reaches, seed {seed}, scale {scale}, bounds {bounds}, graph sha256 {before}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path, help="source world with td-natural-river-network.csv and td-natural-river-profile.txt")
    parser.add_argument("output", type=Path, help="new output file outside the source world")
    parser.add_argument("--expected-seed", required=True, type=int)
    parser.add_argument("--expected-scale", required=True, type=int, choices=range(1, 7))
    args = parser.parse_args()
    export(args.world, args.output, args.expected_seed, args.expected_scale)


if __name__ == "__main__":
    main()
