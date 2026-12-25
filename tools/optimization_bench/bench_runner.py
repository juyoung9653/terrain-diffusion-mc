"""Evidence contract for the stationary optimization benchmark CLI."""
from __future__ import annotations

from copy import copy
import csv
from datetime import datetime
import json
import os
from pathlib import Path
import sys
from uuid import uuid4
import zipfile

if __package__:
    from . import analyze, launch
else:
    import analyze
    import launch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(launch.ROOT.parent / "실험자료/test-runner"))
try:
    import mc_test_runner as runner
finally:
    sys.path.pop(0)

INDEX = "benchmark-evidence.json"
PROBE = "optimization-bench-1.0.0.jar"
FAMILY = "optimization-bench"
INVALID = (OSError, ValueError, KeyError, TypeError, IndexError, RuntimeError, AttributeError)


def selected_mods(args):
    jars = {p.name: p for p in launch.mod_jars(args.template / "mods", [])}
    if not jars:
        raise ValueError("시험용 모드 폴더가 비어 있습니다")
    for replacement in args.replace_mod:
        name, sep, source = replacement.partition("=")
        if not sep or name not in jars:
            raise ValueError(f"교체할 모드가 없습니다: {name}")
        jars[name] = Path(source).resolve()
    for jar in (args.probe_jar, *args.extra_mod):
        if jar.suffix.lower() != ".jar" or jar.name.casefold() in {n.casefold() for n in jars}:
            raise ValueError(f"중복되거나 잘못된 JAR 이름입니다: {jar.name}")
        jars[jar.name] = jar
    excluded = tuple(n.casefold() for n in args.exclude_prefix)
    active = {n: p for n, p in jars.items() if not n.casefold().startswith(excluded)}
    if args.probe_jar.name not in active:
        raise ValueError("시험 모드는 제외할 수 없습니다")
    return active


def inputs_for(args, context, memo=None):
    """Share common large file reads only within one offline scheduling pass."""
    if memo is None:
        memo = {}

    def fingerprint(paths):
        selection = tuple(paths)
        if selection not in memo:
            memo[selection] = runner.fingerprint(selection)
        return memo[selection]

    def digest(path):
        if path not in memo:
            memo[path] = runner.sha256(path)
        return memo[path]

    template = args.template
    launch.json_file(template / "manifest.json")
    selected = launch.selected_packs(template)
    roots = [p for p in template.iterdir() if p.name not in ("mods", "manifest.json", "resourcepacks")]
    roots.extend(p for p in (template / "resourcepacks").glob("*") if p.name in selected)
    roots.extend(p for p in (template / "mods").iterdir() if p.suffix.lower() != ".jar")
    extra_folders = list(launch.runtime_folders(args, template))
    mods = {name: digest(path) for name, path in selected_mods(args).items()}
    cp, natives, _ = launch.production_libraries(args.libraries)
    runtime = [args.java, *cp, *natives, args.assets / "indexes" / (launch.ASSET_INDEX + ".json")]
    home = args.java.parent.parent
    runtime.extend(home / rel for rel in ("bin/server/jvm.dll", "lib/modules", "release")
                   if (home / rel).is_file())
    # The launcher stages the instance. Analysis and reuse code do not change
    # game inputs. Always validate the raw evidence under today's rules.
    code = [HERE / "launch.py"]
    placeholder = launch.RUNS / "__measurement__"
    return dict(code=fingerprint(code), command=launch.make_command(args, placeholder, placeholder / "natives"),
                template=fingerprint(roots), additions=fingerprint(extra_folders),
                runtime=fingerprint(runtime), mods=mods, timeout=args.timeout,
                settings=args.config_line, excluded=args.exclude_prefix, order=context,
                environment={k: os.environ.get(k) for k in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")})


def properties(args):
    return dict(item.split("=", 1) for item in args.property)


def preflight(args):
    """Reject bad or conflicting inputs before making a private game copy."""
    props = properties(args)
    if (args.template == args.instance.resolve() or launch.RUNS.resolve().is_relative_to(args.template)
            or (args.template / "launch-receipt.json").exists()):
        raise ValueError("원본이나 이미 측정한 폴더 대신 별도의 시험용 복사본을 지정하세요")
    if not 0 <= int(props.get("optbench.terrainRadius", 0)) <= 8:
        raise ValueError("지형 측정 반경은 0~8 청크입니다")
    if props.get("optbench.output", "optbench-receipt.json") != "optbench-receipt.json":
        raise ValueError("측정 기록은 시험 폴더 안에 저장해야 합니다")
    launch.safe_name(props.get("optbench.world", "optbench-stationary"))
    if min(int(props.get("optbench.warmup", 30)), int(props.get("optbench.seconds", 60))) < 1:
        raise ValueError("준비와 측정 시간은 각각 1초 이상이어야 합니다")
    if (args.width, args.height) != (1920, 1080):
        raise ValueError("이 측정 모드는 1920x1080에서만 성공을 기록합니다")
    for spec in args.config_line:
        path, sep, assignment = spec.partition(":")
        name, eq, value = assignment.partition("=")
        if (not sep or not eq or not name or Path(path).parent != Path("config")
                or Path(path).suffix not in (".properties", ".txt") or "\n" in value or "\r" in value):
            raise ValueError(f"잘못된 설정입니다: {spec}")
    try:
        with zipfile.ZipFile(args.probe_jar) as jar:
            jar.getinfo("com/terrain/optimizationbench/BenchmarkClient.class")
            jar.getinfo("META-INF/neoforge.mods.toml")
    except (zipfile.BadZipFile, KeyError) as exc:
        raise ValueError("벤치마크 측정 JAR을 확인하세요") from exc
    for file in selected_mods(args).values():
        if not zipfile.is_zipfile(file):
            raise ValueError(f"열 수 없는 모드입니다: {file.name}")


def files(run, smoke):
    names = ["run-manifest.json", "launch-receipt.json", "optbench-receipt.json", "resources.csv",
             "frametimes.csv", "render-work.csv", "logs/launcher-stdout-stderr.log",
             "screenshots/optimization-bench-scene.png"]
    if smoke:
        names.append("screenshots/optimization-bench-model-smoke.png")
    names.extend(p for p in ("logs/latest.log", "logs/debug.log") if (run / p).exists())
    return {name: runner.sha256(run / name) for name in names}


def samples_match(run, probe, field, count, file, header):
    values = probe[field]
    if not isinstance(values, list) or not values or len(values) != probe[count]:
        return False
    if any(type(ns) is not int or ns <= 0 for ns in values):
        return False
    with (run / file).open(encoding="utf-8") as stream:
        return (stream.readline().strip() == header
                and all(stream.readline().strip() == f"{ns / 1e6:.6f}" for ns in values)
                and not stream.readline())


def verify(run, args, inputs, identity):
    """Cross-check process, exact staged mods and command, probe and raw samples."""
    before = launch.json_file(run / "run-manifest.json")
    after = launch.json_file(run / "launch-receipt.json")
    probe = launch.json_file(run / "optbench-receipt.json")
    props = properties(args)
    start, finish = (datetime.fromisoformat(after[k]) for k in ("started_utc", "finished_utc"))
    if not start <= datetime.fromisoformat(probe["createdAt"]) <= finish:
        return False
    if (after["exit_code"] != 0 or after["timed_out"] is not False
            or after["measurement_key"] != identity or after["staged_mod_sha256"] != inputs["mods"]
            or after["command"] != launch.make_command(args, run, run / "natives")
            or after["timeout_seconds"] != args.timeout or not before
            or (after["width"], after["height"]) != (args.width, args.height)
            or any("config:" + spec not in after["runtime_inputs"] for spec in args.config_line)
            or before != {k:v for k,v in after.items() if k not in ("exit_code", "timed_out", "finished_utc")}):
        return False
    expected = dict(success=True, status="ok", failures=[], sceneReady=True, accepted_item_frames=150,
                    seed=0x4F505442454E4348, world=props.get("optbench.world", "optbench-stationary"),
                    terrain_diffusion_world=props.get("optbench.terrainDiffusionWorld", "false").lower() == "true",
                    terrain_radius_chunks=int(props.get("optbench.terrainRadius", 0)),
                    model_smoke_requested=props.get("optbench.modelSmoke", "false").lower() == "true",
                    warmupSeconds=int(props.get("optbench.warmup", 30)), sampleSeconds=int(props.get("optbench.seconds", 60)),
                    framebuffer=f"{args.width}x{args.height}", expected_resolution=True, sample_invalid_frames=0,
                    sample_invalid_state_observed=False, sample_inactive_frames=0, screenshot_exists=True,
                    effectiveVsync=False, effectiveFpsLimit=260)
    if any(type(probe.get(k)) is not type(v) or probe[k] != v for k, v in expected.items()):
        return False
    if (probe["frame_count"] < max(30, probe["sampleSeconds"] * 10)
            or not samples_match(run, probe, "frameTimesNs", "frame_count", "frametimes.csv", "frame_ms")
            or not samples_match(run, probe, "renderWorkNs", "render_work_count", "render-work.csv", "render_ms")
            or not 0.95e9 * probe["sampleSeconds"] <= sum(probe["frameTimesNs"]) <= 1.01e9 * probe["sampleSeconds"]):
        return False
    if props.get("optbench.verifyOptimizations", "false").lower() == "true":
        checks = ("preflight_voxy_world_engine", "preflight_voxy_world_section",
                  "preflight_yung_aquifer_override_mask", "yung_aquifer_mask_empty",
                  "terrain_diffusion_optimized_model_bytes_released", "template_position_interner_identity")
        if any(not probe["runtime_checks"].get(name, "").startswith("pass:") for name in checks):
            return False
    if expected["model_smoke_requested"] and probe["model_smoke_screenshot_exists"] is not True:
        return False
    for name in ("launcher-stdout-stderr.log", "latest.log", "debug.log"):
        path = run / "logs" / name
        if path.exists():
            with path.open("rb") as stream:
                if any(b"AccessDeniedException" in line for line in stream):
                    return False
    # Recheck sample coverage directly. A failure in a derived summary must
    # surface to the analyst rather than invalidate a successful game.
    required = ("heap_start_used_bytes", "heap_end_used_bytes", "heap_end_committed_bytes",
                "gcCollectionsDelta", "gcTimeMillisDelta", "startup_client_world_ready_ms", "processCpuNanosDelta")
    if not probe.get("glRenderer") or any(type(probe.get(k)) is not int for k in required):
        return False
    lower, upper, _ = analyze.log_anchored_sample_window(run, after, probe)
    if lower is None or upper is None:
        return False
    covered = False
    with (run / "resources.csv").open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            elapsed, rss = float(row["elapsed_seconds"]), int(row["rss_bytes"])
            covered |= lower <= elapsed <= upper and rss > 0
    return covered


def prepare(args, context=None, memo=None):
    """Build one request. Suites first check every request, then run only misses."""
    args = copy(args)
    args.template = args.template.resolve()
    args.probe_jar = (args.probe_jar or launch.WORK / PROBE).resolve()
    launch.safe_name(args.name)
    plan = getattr(args, "plan", False) or os.getenv("MC_TEST_PLAN") == "1"
    try:
        inputs = inputs_for(args, context, memo)
    except (OSError, RuntimeError, ValueError) as exc:
        if not plan:
            raise
        missing = dict(status="planned", key=None, source=None, missing=str(exc))
        return lambda **kwargs: missing
    identity = runner.key(dict(family=FAMILY, inputs=inputs))
    smoke = properties(args).get("optbench.modelSmoke", "false").lower() == "true"

    def validate(source):
        try:
            run = (launch.RUNS / launch.safe_name(source["run"])).resolve()
            return (run.parent == launch.RUNS.resolve() and run.name == source["run"]
                    and source["key"] == identity and launch.json_file(run / INDEX) == source
                    and files(run, smoke) == source["files"] and verify(run, args, inputs, identity))
        except INVALID:
            return False

    def discover():
        if memo is not None and "records" in memo:
            yield from memo["records"].get(identity, ())
            return
        records = {}
        for path in sorted(launch.RUNS.glob("*/" + INDEX), reverse=True):
            try:
                candidate = launch.json_file(path)
                if candidate["run"] == path.parent.name:
                    records.setdefault(candidate["key"], []).append(candidate)
            except INVALID:
                continue
        if memo is not None:
            memo["records"] = records
        yield from records.get(identity, ())

    def action():
        if (launch.RUNS / args.name).exists():
            args.name = args.name[:65] + "-" + uuid4().hex[:12]
        run = launch.fresh_run(args.name)
        args.measurement_key, args.expected_mods = identity, inputs["mods"]
        try:
            launch.run(args)
        except SystemExit as result:
            if result.code != 0:
                raise RuntimeError(f"시험 프로세스 종료 코드 {result.code}: {run}") from result
        if inputs_for(args, context) != inputs:
            raise RuntimeError(f"측정 중 시험 입력이 바뀌었습니다: {run}")
        if not verify(run, args, inputs, identity):
            raise RuntimeError(f"게임 실행 기록 또는 프레임 검증에 실패했습니다: {run}")
        source = dict(key=identity, run=run.name, files=files(run, smoke))
        with (run / INDEX).open("x", encoding="utf-8") as stream:
            json.dump(source, stream, indent=2)
        return source

    def invoke(*, check_only=False, ready=False, refresh=False):
        if refresh and inputs_for(args, context) != inputs:
            raise RuntimeError(f"사전 검사 이후 입력이 바뀌었습니다: {args.name}")
        # On a miss, reacquire the common lock and check for another process's
        # newly completed receipt. No second discovery scan or offline command.
        return runner.execute(store=launch.WORK / "verified", family=FAMILY, inputs=inputs,
                              action=action, validate=validate, discover=None if ready else discover,
                              offline=None if ready else lambda: preflight(args),
                              force=getattr(args, "force", False),
                              offline_only=check_only or getattr(args, "offline_only", False), plan=plan)
    return invoke


def execute(args, context=None):
    return prepare(args, context)()
