"""Check the production contour pass against the exact 48 frozen K inputs offline."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from run_edges import totals
from run_routes import BRIDGE, HERE, ROOT, require, sha


HYDRO = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc/hydrology"
OLD = ROOT.parent / "og-plain/build/edge-sim"
OUTPUT = ROOT / "build/contour-production/results.json"


def run(args, temporary):
    java_homes = [args.java_home, os.getenv("JAVA_HOME"),
                  Path(os.getenv("APPDATA", ".")) / "PrismLauncher/java/java-runtime-delta"]

    def executable(name):
        filename = name + (".exe" if os.name == "nt" else "")
        return next((Path(path) / "bin" / filename for path in java_homes
                     if path and (Path(path) / "bin" / filename).is_file()), shutil.which(name) or name)

    def jar(supplied, pattern):
        caches = [ROOT / ".gradle", ROOT.parent.parent / ".gradle",
                  Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle"))]
        path = supplied or next((file for cache in caches
                                 for file in cache.glob("caches/modules-2/files-2.1/" + pattern)), None)
        require(path and path.is_file(), "Missing local jar " + pattern)
        return str(path)

    classpath = os.pathsep.join((jar(args.gson, "com.google.code.gson/gson/*/*/gson-2.10.1.jar"),
                                 jar(args.slf4j, "org.slf4j/slf4j-api/*/*/slf4j-api-2.0.9.jar")))
    names = ("ValleyRoute", "ValleyBanks", "RouteExperiment", "EdgeExperiment", "EdgeFlowBridge",
             "ContourBanks", "EdgeHoldout", "ContourProductionCheck")
    bank_sim = HERE.parent / "BankFlowSimulation.java"
    inputs = [*sorted(HYDRO.glob("*.java")), HYDRO.parent / "pipeline/FastNoiseLite.java",
              bank_sim, *(HERE / (name + ".java") for name in names)]
    hashes = {path.relative_to(ROOT).as_posix(): sha(path) for path in (*inputs, Path(__file__).resolve())}
    source_dir = temporary / "source"
    source_dir.mkdir()
    snapshots = []
    for original in inputs:
        snapshot = source_dir / original.name
        require(not snapshot.exists(), "Duplicate test source " + original.name)
        shutil.copyfile(original, snapshot)
        require(sha(snapshot) == hashes[original.relative_to(ROOT).as_posix()], "Source changed during copy")
        snapshots.append(snapshot)

    # Use the same one-update wrapper already verified against the 20-update solver in EdgeFlowBridge.
    bridge = source_dir / "ValleyFlowBridge.java"
    bridge.write_text(BRIDGE, encoding="utf8")
    step = source_dir / "EdgeWaterSteps.java"
    original = (source_dir / "BankFlowSimulation.java").read_text(encoding="utf8")
    require(original.count("step<20;step++") == 1, "Flow solver batching changed")
    step.write_text(original.replace("BankFlowSimulation", "EdgeWaterSteps").replace("step<20;step++", "step<1;step++"),
                    encoding="utf8")
    output = temporary / "geometry.json"
    classes = temporary / "classes"
    classes.mkdir()
    subprocess.run([executable("javac"), "-proc:none", "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                    "-d", classes, *snapshots, bridge, step], check=True)
    subprocess.run([executable("java"), "-cp", str(classes) + os.pathsep + classpath,
                    "ContourProductionCheck", output, *(("live",) if args.live else ())], check=True)
    changed = [name for name, checksum in hashes.items() if sha(ROOT / name) != checksum]
    return json.loads(output.read_bytes()), hashes, changed


def historical(directory):
    comparison = directory / "results.json"
    holdout_path = directory / "holdout.json"
    scenes = directory / "scenes.json"
    previous = json.loads(comparison.read_bytes())
    holdout = json.loads(holdout_path.read_bytes())
    require(previous["scenesSha256"] == sha(scenes), "Saved experiment geometry hash differs")
    rows = {}
    for row in previous["scenes"] + previous["variations"]:
        rows[(row["id"], row["version"])] = row
    for row in holdout["trials"]:
        rows[(row["id"], row["phase"])] = row
    require(len(rows) == 48, "Expected 18 reference and 30 holdout reaches")
    return rows, {path.name: sha(path) for path in (comparison, holdout_path, scenes)}


def evaluate(observed, expected):
    cues = ("wetBanksPeak", "disconnectedAt80", "uphillSteps", "settledUphillStepsAt80")
    pending = set(expected)
    observed_ground = set()
    findings = []
    historical_metrics = []
    for row in observed["trials"]:
        key = (row["id"], row["phase"])
        require(key in pending, "Unexpected or duplicate reach " + str(key))
        pending.remove(key)
        saved = expected[key]
        if "groundSha256" in saved:
            require(row["groundSha256"] == saved["groundSha256"], "Holdout input hash differs " + str(key))
            observed_ground.add(row["groundSha256"])
        require(row["width"] == saved["channelWidth"], "Channel width differs " + str(key))
        old = saved["metrics"]["K"]
        mismatch = [metric for metric, value in old.items() if row["experimental"].get(metric) != value]
        require(not mismatch, f"The historical K result was not reproduced {key}, {mismatch}")
        historical_metrics.append(old)
        for mode in ("production", "withSeal"):
            measured = row[mode]
            require(all(measured[metric] == old[metric] for metric in ("endpointChanges", "riverColumns", "sourceBlocks",
                                                                       "minDepth", "maxDepth", "fullBedCut")),
                    "Production changed the fixed route " + str(key))
            changes = {name: measured[name] for name in cues if measured[name]}
            if changes:
                findings.append({"id": key[0], "phase": key[1], "mode": mode, "observations": changes})
    require(not pending and len(observed_ground) == 30, "Incomplete or repeated historical terrain inputs")
    groups = ("experimental", "production", "withSeal")
    figures = totals([{"metrics": row} for row in observed["trials"]], groups)
    shapes = [row["geometry"] for row in observed["trials"]]
    seal = [row["seal"] for row in observed["trials"]]
    report = {
        "historicalCasesReproduced": len(historical_metrics), "figures": figures, "observations": findings,
        "geometry": {
            "differentDryColumns": sum(m["differentDryColumns"] for m in shapes),
            "differentTrials": sum(m["differentDryColumns"] > 0 for m in shapes),
            "maxDryDifference": max(m["maxDryDifference"] for m in shapes),
        },
        "seal": {
            "blocks": sum(m["blocks"] for m in seal), "columns": sum(m["columns"] for m in seal),
            "maxHeight": max(m["maxHeight"] for m in seal), "outsideContours": sum(m["outsideContours"] for m in seal),
            "cappedFaces": sum(m["cappedFaces"] for m in seal),
        },
    }
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path, default=OLD)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--live", action="store_true", help="Also compare the complete v3 and v4 generation entry points")
    for flag in ("java-home", "gson", "slf4j"):
        parser.add_argument("--" + flag, type=Path)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    expected, receipts = historical(args.previous)
    with tempfile.TemporaryDirectory(dir=args.output.parent, prefix="contour-check-") as temp:
        data, hashes, changed = run(args, Path(temp))
    summary = evaluate(data, expected)
    if args.live:
        require(len(data["live"]) == 48, "Missing production pipeline cases")
        changes = ("movedCrossSections", "changedSourceHeights", "changedDepths", "changedBedHeights", "v3SealBlocks", "v4SealBlocks")
        summary["live"] = {name: sum(row[name] for row in data["live"]) for name in changes}
        for mode in ("v3Bare", "v4Bare", "v3WithSeal", "v4WithSeal"):
            rows = [row[mode] for row in data["live"]]
            metrics = {name: sum(row[name] for row in rows) for name in rows[0]}
            metrics["wetTrials"] = sum(row["wetBanksPeak"] > 0 for row in rows)
            metrics["disconnectedTrials"] = sum(row["disconnectedPeak"] > 0 for row in rows)
            summary["live"][mode] = metrics
        summary["live"]["spatial"] = {}
        for mode in ("spatial", "spatialWithSeal"):
            rows = [row[mode] for row in data["live"]]
            require(all(entry["differentColumns"] == len(entry["positions"]) for entry in rows), "Incomplete location report")
            keys = ("checkedColumns", "differentColumns", "waterColumns", "bedColumns", "dryColumns")
            summary["live"]["spatial"][mode] = {name: sum(row[name] for row in rows) for name in keys}
            summary["live"]["spatial"][mode]["matchingTrials"] = sum(row["differentColumns"] == 0 for row in rows)
    report = dict(schema=1, sources=hashes, sourcesChangedDuringRun=changed, priorReceipts=receipts,
                  summary=summary, **data)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
    print("Historical K trials reproduced:", summary["historicalCasesReproduced"])
    print("Dry geometry differences:", summary["geometry"])
    print("Simulated final seal:", summary["seal"])
    print("Rotations and reflection:", data["orientations"])
    print("Controls:", data["controls"])
    for mode, figures in summary["figures"].items():
        print(mode, {key: figures[key] for key in ("bankCuts", "bankFill", "longestRaisedBank", "higherDrySteps",
                                                   "settledBankGap2", "wetTrials", "wetBanksPeak", "disconnectedAt80")})
    print("Regressions:", summary["observations"])
    if args.live:
        print("Full production entry points:", summary["live"])
    print("Sources changed after snapshot:", changed)
    if args.live and any(row[mode]["differentColumns"] for row in data["live"] for mode in ("spatial", "spatialWithSeal")):
        raise SystemExit("Production v4 differs from experimental K at recorded coordinates")


if __name__ == "__main__":
    main()
