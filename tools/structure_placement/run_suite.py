"""Run prepared structure-density worlds in an exclusive, sequential suite."""

from __future__ import annotations

import argparse
from functools import partial
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
sys.path.insert(0, str(ROOT))
from probe_suite import (Job, default_gradle_user_home, default_java_home, density_receipt,
                         environment, gradle_command, is_link, prepared_run, run_suite)
from tools.structure_placement.terrain_snapshot import prepare_snapshot, seal_snapshot
import probe_reuse


def requested_receipt(path: Path, *, support: bool, well: bool, shore: bool,
                      namespaces: frozenset[str] = frozenset(),
                      underground: bool = False, terrain_mode: str = "full", snapshot_id: str | None = None) -> str:
    status = density_receipt(path)
    if status != "success":
        return status
    row = json.loads(path.read_text(encoding="utf-8"))
    evidence = row.get("support")
    def positive(value: object) -> bool:
        return type(value) is int and value > 0
    if (support or namespaces) and (not isinstance(evidence, dict) or not positive(evidence.get("featureSupport"))):
        return "missing_support_evidence"
    if namespaces:
        def chunk(value: object) -> bool:
            return isinstance(value, list) and len(value) == 2 and all(type(n) is int for n in value)
        identifier = evidence.get("id")
        owner = evidence.get("owner")
        if (not isinstance(identifier, str) or identifier.partition(":")[0] not in namespaces
                or not chunk(owner) or not chunk(evidence.get("featureChunk"))
                or not positive(evidence.get("pieces"))):
            return "missing_namespace_support_evidence"
        if not any(isinstance(start, dict) and start.get("id") == identifier and start.get("adapted") is True
                   and [start.get("x"), start.get("z")] == owner for start in row.get("starts", [])):
            return "missing_namespace_start"
        if not any(isinstance(check, dict) and check.get("id") == identifier and check.get("owner") == owner
                   and check.get("found") for check in row.get("nativeLocateChecks", [])):
            return "missing_namespace_locate_evidence"
    if well and (not isinstance(evidence, dict) or not positive(evidence.get("wellFloorBlocks"))):
        return "missing_well_evidence"
    foundation = row.get("foundationSupportChecks")
    if (support or namespaces) and (not isinstance(foundation, dict) or foundation.get("status") != "passed"
                    or not positive(foundation.get("restored"))
                    or not positive(foundation.get("rejected"))):
        return "missing_foundation_repair_evidence"
    if shore and not positive(row.get("shoreSamples")):
        return "missing_shore_evidence"
    evidence = row.get("underground")
    if underground and (not isinstance(evidence, dict)
                        or not positive(evidence.get("sampledChunks"))
                        or not positive(evidence.get("columns"))
                        or row.get("chunkCensusStatus") != "minecraft:full"):
        return "missing_underground_evidence"
    if terrain_mode != "full":
        replay = row.get("terrainReplay")
        if (row.get("terrainMode") != terrain_mode or not isinstance(replay, dict)
                or replay.get("mode") != terrain_mode or replay.get("snapshotId") != snapshot_id
                or type(replay.get("misses")) is not int or replay.get("misses") != 0
                or replay.get("failure")):
            return "invalid_terrain_replay_evidence"
        counter = "replayedTiles" if terrain_mode == "replay" else "recordedTiles"
        if not positive(replay.get(counter)):
            return "missing_terrain_replay_evidence"
    return "success"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    probe_reuse.add_controls(parser)
    parser.add_argument("runs", nargs="+", help="prepared build/structure-density/<name> directories")
    parser.add_argument("--java-home", default=default_java_home())
    parser.add_argument("--gradle-user-home", default=default_gradle_user_home(ROOT))
    parser.add_argument("--neoforge-version", default="21.1.249",
                        help="numeric NeoForge version supplied to the prepared server run")
    parser.add_argument("--daemon", action="store_true", help="opt in to Gradle daemon")
    parser.add_argument("--keep-inputs", action="store_true",
                        help="pin these runs so automatic model retention never archives them")
    parser.add_argument("--prefetch", type=int, help="density probe batch size (1-32)")
    parser.add_argument("--shore-audit", action="store_true", help="enable shore diagnostic mixin")
    parser.add_argument("--verify-support", action="store_true", help="require physical foundation checks in this server run")
    parser.add_argument("--verify-well-support", action="store_true", help="also require a basic village with a verified buried well")
    parser.add_argument("--underground-audit", action="store_true",
                        help="record bounded post-census material/cave/bedrock evidence")
    terrain = parser.add_mutually_exclusive_group()
    terrain.add_argument("--record-terrain", type=Path, metavar="SNAPSHOT", help="record terrain inputs during a full check (new build/terrain-replay/name)")
    terrain.add_argument("--replay-terrain", type=Path, metavar="SNAPSHOT", help="structure checks against sealed frozen terrain; excludes terrain/classifier validation")
    args = parser.parse_args(argv)
    try:
        if args.prefetch is not None and not 1 <= args.prefetch <= 32:
            raise ValueError("--prefetch must be between 1 and 32")
        terrain_mode = "record" if args.record_terrain else "replay" if args.replay_terrain else "full"
        snapshot = args.record_terrain or args.replay_terrain
        if snapshot and len(args.runs) != 1:
            raise ValueError("terrain recording/replay accepts one fresh fixture per invocation")
        if args.replay_terrain and args.shore_audit:
            raise ValueError("--shore-audit requires live terrain classification; cannot use --replay-terrain")
        runs = [prepared_run(ROOT, "structure-density", value, "server.properties") for value in args.runs]
        if any(not (run / "eula.txt").is_file() or is_link(run / "eula.txt") for run in runs):
            raise ValueError("each density run needs a real eula.txt")
        env = environment(args.java_home, args.gradle_user_home)
        _, offline, plan = probe_reuse.modes(args.force, args.offline_only, args.plan)
        snapshot_id = prepare_snapshot(ROOT, runs[0], snapshot, terrain_mode, dry_run=offline or plan) if snapshot else None
        jobs = []
        for run in runs:
            control = run / "verify-structure-namespace.txt"
            namespaces = frozenset(s.strip() for s in control.read_text(encoding="utf-8").split(",")) if control.exists() else frozenset()
            if any(not re.fullmatch(r"[a-z0-9_.-]+", name) for name in namespaces):
                raise ValueError(f"invalid structure namespace in {control}")
            well = args.verify_well_support or (run / "verify-well-support.txt").is_file()
            support = args.verify_support or well or bool(namespaces) or (run / "verify-support.txt").is_file()
            options = ["-I", "tools/structure_placement/density.init.gradle",
                       f"-PtdStructureProbeDir={run}"]
            if args.prefetch is not None:
                options.append(f"-PtdDensityPrefetch={args.prefetch}")
            if args.shore_audit:
                options.append("-PtdShoreAudit=true")
            if support:
                options.append("-PtdDensitySupport=true")
            if well:
                options.append("-PtdDensityWellSupport=true")
            if args.underground_audit:
                options.append("-PtdDensityUnderground=true")
            if snapshot:
                options.extend([f"-PtdTerrainMode={terrain_mode}",
                                f"-PtdTerrainSnapshotDir={snapshot.absolute()}",
                                f"-PtdTerrainSnapshotId={snapshot_id}"])
            jobs.append(Job(run, gradle_command(ROOT, options, args.daemon,
                                                neoforge_version=args.neoforge_version),
                            run / "world/density-audit.json",
                            partial(requested_receipt, support=support, well=well, shore=args.shore_audit,
                                    underground=args.underground_audit, namespaces=namespaces,
                                    terrain_mode=terrain_mode, snapshot_id=snapshot_id),
                            diagnostic_inputs=tuple(ROOT / "tools/structure_placement" / name
                                                    for name in ("density.init.gradle", "probe-java", "probe-resources",
                                                                 "terrain_snapshot.py", "run_suite.py"))))
        finalize = partial(seal_snapshot, args.record_terrain, jobs[0].receipt) if args.record_terrain else None
        return run_suite(ROOT, "structure-density", jobs, env,
                         keep_inputs=args.keep_inputs, on_success=finalize, **probe_reuse.controls(args, __file__))
    except (OSError, ValueError, RuntimeError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    raise SystemExit(main())
