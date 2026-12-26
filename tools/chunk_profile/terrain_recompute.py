"""Report decoder and terrain tile recomputation from completed chunk-profile runs."""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from analyze import delta, request_telemetry, stage_window_telemetry


DECODER_STAGE = "init_residual_map"
CACHE_EVENTS = ("[RPG Terrain] Decoder cache ", "[Decoder Storage] First shared gameplay window ",
                "[Decoder Retention] First gameplay shrink")


def read_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8-sig"))


def decoder_models(metrics: dict) -> dict:
    if not metrics.get("available"):
        return {}
    models = [counts for name, counts in metrics["modelRunMetrics"].items() if name.startswith("decoder/")]
    return {"calls": sum(counts["calls"] for counts in models),
            "nanos": sum(counts["nanos"] for counts in models)}


def totals(snapshot: dict) -> dict:
    stages = snapshot.get("windowTelemetry", {})
    decoder = stages.get(DECODER_STAGE)
    telemetry = snapshot.get("requestTelemetry", {})
    return {
        "decoder_windows": decoder.get("computedWindows") if decoder else None,
        "decoder_repeats": decoder.get("recomputedWindows") if decoder else None,
        "decoder_history_generation": decoder.get("historyGeneration") if decoder else None,
        "decoder_history_drops": decoder.get("historyDrops") if decoder else None,
        "tile_repeats": telemetry.get("sameKindRepeat", {}).get("count") if telemetry.get("enabled") else None,
        "tile_history_complete": telemetry.get("historyComplete") if telemetry.get("enabled") else None,
        "tile_evictions": snapshot.get("evictions"),
        "full_tiles": snapshot.get("fullTiles"),
        "ground_tiles": snapshot.get("groundTiles"),
    }


def phase_change(before: dict, after: dict) -> dict:
    before_active = before.get("requestTelemetry", {}).get("enabled")
    old_windows = before.get("windowTelemetry", {})
    new_stage = after.get("windowTelemetry", {}).get(DECODER_STAGE)
    if before_active and DECODER_STAGE not in old_windows and new_stage:
        old_generations = {values.get("historyGeneration") for values in old_windows.values()}
        if len(old_generations) <= 1:
            generation = next(iter(old_generations), new_stage.get("historyGeneration"))
            old_stage = {"computedWindows": 0, "recomputedWindows": 0, "trackedKeys": 0,
                         "historyDrops": 0, "historyGeneration": generation}
            before = dict(before, windowTelemetry={**old_windows, DECODER_STAGE: old_stage})
    stage = (stage_window_telemetry(before, after) or {}).get(DECODER_STAGE, {}) if new_stage else {}
    window_delta = stage.get("delta") or {}
    requests = request_telemetry(before, after) or {}
    work = requests.get("work_totals_delta", {}) if before_active and requests.get("enabled") else {}
    tile_repeats = work.get("sameKindRepeat", {}).get("count")
    return {
        "decoder_windows": window_delta.get("computedWindows"),
        "decoder_repeats": window_delta.get("recomputedWindows"),
        "decoder_history_complete": all(stage.get("history_complete_before_after", [])) if stage else None,
        "decoder_history_reset": not stage["delta_valid"] if stage else None,
        "tile_repeats": tile_repeats if tile_repeats is not None and tile_repeats >= 0 else None,
        "tile_history_complete": all(requests["history_complete_before_after"]) if work else None,
        "tile_evictions": delta(before, after).get("evictions"),
    }


def cache_log_events(path: Path) -> list[str]:
    log = path / "logs" / "launcher.log"
    if not log.is_file():
        return []
    with log.open(encoding="utf-8", errors="replace") as source:
        return [line[line.index(event):].rstrip() for line in source
                for event in CACHE_EVENTS if event in line]


def summarize(path: Path) -> dict:
    receipt = read_json(path / "receipt.json")
    launch = read_json(path / "launch-result.json")
    if receipt["status"] != "success" or launch["exit_code"] != 0 or not launch.get("passed"):
        raise ValueError("process or receipt did not succeed")
    if not launch.get("source_world_metadata_unchanged"):
        raise ValueError("source world preservation was not verified")
    inputs = read_json(path / "input-manifest.json")
    process = read_json(path / "process.json")
    phases = []
    for phase in receipt.get("phases", [receipt]):
        if phase["status"] != "success" or phase["target"]["count"] != len(phase["chunks"]):
            raise ValueError("incomplete phase")
        if not all(phase[key].get("available") for key in ("tdBefore", "tdAfter", "onnxBefore", "onnxAfter")):
            raise ValueError("phase is missing TD or ONNX counters")
        before, after = (phase[key]["snapshot"] for key in ("tdBefore", "tdAfter"))
        model_before, model_after = (decoder_models(phase[key]) for key in ("onnxBefore", "onnxAfter"))
        phases.append({
            "target": phase["target"],
            "elapsed_seconds": phase["elapsedSeconds"],
            "terrain_fingerprint": phase.get("terrainStructureFingerprint"),
            "before": dict(totals(before), decoder_model=model_before),
            "delta": dict(phase_change(before, after), decoder_model=delta(model_before, model_after)),
            "after": dict(totals(after), decoder_model=model_after),
        })
    if not phases:
        raise ValueError("no completed phases")
    return {
        "run": str(path),
        "seed": inputs.get("seed"),
        "scale": inputs.get("scale"),
        "td_jar_sha256": inputs.get("terrain_diffusion_artifact", {}).get("sha256"),
        "streams_jar_sha256": inputs.get("streams_setup", {}).get("artifact", {}).get("sha256"),
        "heap_max_mib": process.get("heap_max_mib"),
        "request_telemetry": process.get("request_telemetry"),
        "cache_log_events": cache_log_events(path),
        "phases": phases,
    }


def print_text(run: dict) -> None:
    def shown(value):
        return "n/a" if value is None else str(value)

    def measurements(entry):
        decoder = entry["decoder_model"]
        dropped = entry.get("decoder_history_drops")
        incomplete = entry.get("decoder_history_complete") is False or dropped not in (0, None)
        repeats = shown(entry["decoder_repeats"])
        if repeats != "n/a" and incomplete:
            repeats = ">=" + repeats
        tile_repeats = shown(entry["tile_repeats"])
        if tile_repeats != "n/a" and entry["tile_history_complete"] is False:
            tile_repeats = ">=" + tile_repeats
        return (f"decoder calls {shown(decoder.get('calls'))}, "
                f"windows {shown(entry['decoder_windows'])}, repeats {repeats}, "
                f"tile repeats {tile_repeats}, tile evictions {shown(entry['tile_evictions'])}")

    print(f"{run['run']}  seed={run['seed']} scale={run['scale']} heap={run['heap_max_mib']} MiB")
    for event in run["cache_log_events"]:
        print(f"  {event}")
    print("  Before the first phase: " + measurements(run["phases"][0]["before"]))
    for phase in run["phases"]:
        target = ",".join(map(str, phase["target"]["firstChunk"]))
        print(f"  Chunk {target}, {phase['target']['count']} FULL, {phase['elapsed_seconds']:.3f} s")
        print("    Phase: " + measurements(phase["delta"]))
        print("    Cumulative at end: " + measurements(phase["after"]))
        print("    Terrain fingerprint: " + shown(phase["terrain_fingerprint"]))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", type=Path, nargs="+", help="completed fixture directories")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    runs = []
    for path in args.runs:
        try:
            runs.append(summarize(path))
        except (OSError, KeyError, ValueError) as error:
            parser.error(f"{path}: {error}")
    if args.json:
        print(json.dumps(runs, indent=2))
    else:
        for run in runs:
            print_text(run)


if __name__ == "__main__":
    main()
