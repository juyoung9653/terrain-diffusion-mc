"""Write a finite five-channel TDCM grid from ordered WorldClim-unit CSV samples."""
import argparse
import csv
import hashlib
import math
from pathlib import Path
import struct
import tempfile

COLUMNS = ("x", "z", "elevation_m", "temperature_c", "temperature_seasonality_c_x100",
           "annual_precipitation_mm", "precipitation_cv_pct")
BOUNDS = ((-12000, 10000), (-90, 60), (0, 4000), (0, 25000), (0, 600))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path, help="terrain-diffusion-models/conditioning/<signed seed>.tdcm")
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--origin", type=int, nargs=2, required=True, metavar=("X", "Z"))
    parser.add_argument("--size", type=int, nargs=2, required=True, metavar=("WIDTH", "HEIGHT"))
    parser.add_argument("--step", type=int, default=1, help="positive spacing in coarse conditioning grid cells")
    parser.add_argument("--feather", type=int, help="edge blend width in raster sample intervals (default one when possible)")
    args = parser.parse_args()
    width, height = args.size
    feather = int(min(width, height) >= 3) if args.feather is None else args.feather
    if min(width, height) < 2 or width * height > 4194304 or args.step < 1 or not 0 <= 2 * feather < min(args.size):
        parser.error("invalid grid dimensions, spacing or edge blend")
    if args.output.name != f"{args.seed}.tdcm":
        parser.error("output filename must match the world seed")
    args.output.parent.mkdir(exist_ok=True, parents=True)
    temporary = None
    try:
        with args.input.open(encoding="utf-8-sig", newline="") as source, tempfile.NamedTemporaryFile(
                dir=args.output.parent, delete=False) as target:
            temporary = Path(target.name)
            rows = csv.DictReader(source)
            if tuple(rows.fieldnames or ()) != COLUMNS:
                parser.error("expected columns " + ",".join(COLUMNS))
            target.write(struct.pack(">4siq6i", b"TDCM", 1, args.seed, *args.origin, args.step, width, height, feather))
            for z in range(height):
                for x in range(width):
                    row = next(rows, None)
                    point = (args.origin[0] + x * args.step, args.origin[1] + z * args.step)
                    if row is None or (int(row["x"]), int(row["z"])) != point:
                        parser.error(f"missing or unordered east/south raster sample {point}")
                    values = [float(row[name]) for name in COLUMNS[2:]]
                    if not all(math.isfinite(v) and lo <= v <= hi for v, (lo, hi) in zip(values, BOUNDS)):
                        parser.error(f"out-of-range channel at {point}")
                    target.write(struct.pack(">5f", *values))
            if next(rows, None) is not None:
                parser.error("unexpected samples after the declared extent")
        temporary.replace(args.output)
        with args.output.open("rb") as source:
            print("tdcm-v1:" + hashlib.file_digest(source, "sha256").hexdigest())
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
