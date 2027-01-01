"""Offline absolute 451p experiment (JDK 21); never installs or enables game features."""
import argparse
from pathlib import Path

from compare_structure_routes import ROOT, run_comparison


# Independent calibration seeds 201..216. Do not fit on the 48+24 evaluation seeds.
DEFAULT_RATES = (0.28925297968114616, 0.30228170763481615, 0.2866133216554634, 0.6895257045732672)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config-dir", type=Path, required=True, help="Existing directory; empty uses defaults")
    parser.add_argument("--gson", type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "build/structure-placement/absolute.json")
    parser.add_argument("--rates", type=float, nargs=4, default=DEFAULT_RATES,
                        metavar=("PYRAMID", "IGLOO", "HUT", "VILLAGE"))
    parser.add_argument("--start", type=int, default=1, help="First seed (1..48 evaluation, 49..72 holdout)")
    parser.add_argument("--seeds", type=int, default=72, help="Number of consecutive seeds")
    parser.add_argument("--side", type=int, default=16384, help="Centered square width in blocks (multiple of 32)")
    parser.add_argument("--checks", action="store_true", help="Extra window, traversal, max-gap and cache stress checks")
    args = parser.parse_args()
    if not args.config_dir.is_dir():
        parser.error("--config-dir must be an existing directory")
    if args.side < 1024 or args.side % 32 or args.seeds < 1:
        parser.error("--side must be >= 1024 and divisible by 32; --seeds must be positive")
    if not all(0 <= p <= 1 for p in args.rates):
        parser.error("each --rates probability must lie in [0,1]")
    if not -(2**63) <= args.start <= 2**63 - args.seeds:
        parser.error("seed range must fit signed long")
    run_comparison(args, "AbsoluteStructureExperiment",
                   ("AbsoluteStructurePlanner.java", "AbsoluteStructureExperiment.java"),
                   (args.start, args.seeds, args.side, args.checks, *args.rates))


if __name__ == "__main__":
    main()
