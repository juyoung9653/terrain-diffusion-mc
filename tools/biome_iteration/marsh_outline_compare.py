"""Compare a frozen R2 marsh outline report with a later candidate.

This is deliberately stricter than the older cliff-face check: it requires the
photographed low shore *outline* to change, while leaving water-continuity and
the separate outlet/pond checks to their dedicated scripts.
"""
from __future__ import annotations
import argparse
import json
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from marsh_outline import longest_constant_width_run


def metrics(data: dict, site: str) -> dict:
    return data["sites"][site]["metrics"]


def compare(baseline: dict, candidate: dict) -> dict:
    rows = {}
    for site, max_run in (("river-notch-outline", 4), ("swamp-mouth-outline", 6)):
        before, after = metrics(baseline, site), metrics(candidate, site)
        rows[site] = {"baseline": before, "candidate": after,
                      "passes": after["pairedLowShoreLedges"] == 0 and after["maxLowShoreRun"] <= max_run,
                      "rule": {"maxLowShoreRun": max_run, "pairedLowShoreLedges": 0}}
    before_profile, after_profile = baseline["swampMouthProfile"], candidate["swampMouthProfile"]
    before_run = longest_constant_width_run(before_profile, 2)
    after_run = longest_constant_width_run(after_profile, 2)
    # The original two-wide band was eleven x-columns. A real taper must break
    # that visual rail; merely dropping its banks leaves it at eleven.
    rows["swamp-mouth-width"] = {"baselineTwoWideRun": before_run,
                                 "candidateTwoWideRun": after_run,
                                 "passes": after_run <= 5,
                                 "rule": {"maxTwoWideRun": 5}}
    return {"schema": 1, "kind": "marsh-outline-comparison", "baseline": baseline["world"],
            "candidate": candidate["world"], "checks": rows,
            "passes": all(row["passes"] for row in rows.values())}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.output.exists(): parser.error("output must be new")
    result = compare(json.loads(args.baseline.read_text(encoding="utf-8")),
                     json.loads(args.candidate.read_text(encoding="utf-8")))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: row["passes"] for key, row in result["checks"].items()}))


if __name__ == "__main__":
    main()
