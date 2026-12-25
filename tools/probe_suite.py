"""Small, exclusive runner for prepared Gradle/CUDA probe worlds."""

from __future__ import annotations

from contextlib import contextmanager, nullcontext
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import time
from typing import Callable, Iterator
from build_evidence import PROBE_RECEIPT, input_fingerprint, sha256, source_fingerprint
import probe_reuse


NAME = re.compile(r"[A-Za-z0-9_-]+\Z")
ARCHIVED_MODEL_INPUTS = "archived-model-inputs.json"


def is_link(path: Path) -> bool:
    return path.is_symlink() or (hasattr(path, "is_junction") and path.is_junction())


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat()


def atomic_json(path: Path, value: object) -> None:
    if is_link(path):
        raise ValueError(f"refusing symlinked status path: {path}")
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    if is_link(temporary):
        raise ValueError(f"refusing symlinked temporary status path: {temporary}")
    try:
        temporary.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


@contextmanager
def exclusive_lock(root: Path) -> Iterator[None]:
    """Use an OS lock; the persistent file is harmless after a crash."""
    path = root / "build/probe-suite.lock"
    if is_link(path):
        raise ValueError(f"refusing symlinked lock path: {path}")
    path.parent.mkdir(exist_ok=True)
    with path.open("a+b") as stream:
        stream.seek(0, os.SEEK_END)
        if stream.tell() == 0:
            stream.write(b"0")
            stream.flush()
        stream.seek(0)
        if os.name == "nt":
            import msvcrt
            try:
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError as exc:
                raise RuntimeError(f"another probe suite holds {path}") from exc
        else:
            import fcntl
            try:
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError as exc:
                raise RuntimeError(f"another probe suite holds {path}") from exc
        try:
            yield
        finally:
            stream.seek(0)
            if os.name == "nt":
                msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(stream, fcntl.LOCK_UN)


def prepared_run(root: Path, family: str, raw: str, marker: str) -> Path:
    """Accept only a direct, real child of the selected build output family."""
    base = root / "build" / family
    candidate = Path(raw)
    if ".." in candidate.parts or "." in candidate.parts:
        raise ValueError(f"run path cannot contain traversal components: {raw}")
    if not candidate.is_absolute():
        candidate = root / candidate
    # Resolve without trusting an intervening symlink, including one within build.
    lexical = Path(os.path.abspath(candidate))
    expected = Path(os.path.abspath(base))
    if lexical.parent != expected or not NAME.fullmatch(lexical.name):
        raise ValueError(f"run must be a direct child of {base}")
    for part in (root / "build", base, lexical):
        if is_link(part):
            raise ValueError(f"refusing symlinked run path: {part}")
    if not lexical.is_dir() or not (lexical / marker).is_file():
        raise ValueError(f"run is not prepared ({marker} missing): {lexical}")
    # Do not parse this marker. Its presence prevents a historical fixture from
    # being mutated by downloading or regenerating missing archived inputs.
    if os.path.lexists(lexical / ARCHIVED_MODEL_INPUTS):
        raise ValueError("model inputs archived; restore using the marker's archive instructions before launching")
    if is_link(lexical / marker) or lexical.resolve(strict=True) != lexical:
        raise ValueError(f"refusing symlinked prepared run: {lexical}")
    for name in ("world", "config", "defaultconfigs", "mods", "terrain-diffusion-models"):
        path = lexical / name
        if is_link(path):
            raise ValueError(f"refusing linked world or fixture directory: {path}")
    # A real top-level world can still contain a region/playerdata junction.
    # Inspect before os.walk descends, and include files such as linked configs.
    for directory, folders, files in os.walk(lexical, followlinks=False):
        for name in folders + files:
            path = Path(directory) / name
            if is_link(path):
                raise ValueError(f"refusing linked fixture descendant: {path}")
    return lexical


def unique_runs(runs: list[Path]) -> None:
    if len(runs) != len(set(runs)):
        raise ValueError("duplicate or overlapping output runs in suite")


def gradle_command(root: Path, options: list[str], daemon: bool,
                   neoforge_version: str = "21.1.249") -> list[str]:
    wrapper = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not wrapper.is_file():
        raise ValueError(f"missing Gradle wrapper: {wrapper}")
    if not re.fullmatch(r"\d+\.\d+\.\d+", neoforge_version):
        raise ValueError("NeoForge version must use numeric major.minor.patch form")
    args = [str(wrapper), ":neoforge:runServer", "--offline", "--console=plain"]
    if daemon:
        args.append("--daemon")
    args.extend(["-PuseCuda=true", f"-Pneoforge_version={neoforge_version}", *options])
    # A batch wrapper is parsed by cmd.exe even with shell=False. Reject cmd
    # metacharacters rather than attempting fragile second-layer quoting.
    if os.name == "nt" and any(re.search(r'[&|<>^%!"\r\n]', arg) for arg in args):
        raise ValueError("Windows batch arguments contain cmd.exe metacharacters")
    return args


def environment(java_home: str | None, gradle_user_home: str | None) -> dict[str, str]:
    env = os.environ.copy()
    for key, value in (("JAVA_HOME", java_home), ("GRADLE_USER_HOME", gradle_user_home)):
        if value is not None:
            path = Path(value).expanduser().resolve()
            if not path.is_dir():
                raise ValueError(f"{key} directory does not exist: {path}")
            env[key] = str(path)
    return env


def default_java_home() -> str | None:
    """Keep run.ps1's Windows JDK default when no Java environment is configured."""
    if os.environ.get("JAVA_HOME"):
        return None
    legacy = Path("C:/Program Files/Java/jdk-21")
    return str(legacy) if os.name == "nt" and legacy.is_dir() else None


def default_gradle_user_home(root: Path) -> str | None:
    if os.environ.get("GRADLE_USER_HOME"):
        return None
    shared = root / ".gradle-user-home"
    return str(shared) if shared.is_dir() else None


def density_receipt(path: Path) -> str:
    try:
        row = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        return f"invalid_receipt:{type(exc).__name__}"
    return "success" if isinstance(row, dict) and row.get("success") is True else "not_success"


def streams_receipt(path: Path) -> str:
    try:
        rows = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        return f"invalid_receipt:{type(exc).__name__}"
    if not rows or any(not isinstance(row, dict) for row in rows):
        return "invalid_receipt:shape"
    terminal = [row for row in rows if row.get("event") == "complete"]
    return "success" if len(terminal) == 1 and terminal[0].get("status") == "success" else "not_success"


def diagnostic_input_names(root: Path, inputs: tuple[Path, ...]) -> list[str]:
    """Canonical repository-relative names recorded with probe evidence."""
    root = root.resolve()
    names: list[str] = []
    for raw in inputs:
        path = (raw if raw.is_absolute() else root / raw).resolve()
        if not path.is_relative_to(root):
            raise ValueError(f"diagnostic input outside workspace: {raw}")
        names.append(path.relative_to(root).as_posix())
    return names


@dataclass(frozen=True)
class Job:
    run: Path
    command: list[str]
    receipt: Path
    check_receipt: Callable[[Path], str]
    prepare: Callable[[], None] | None = None
    # Probe-only sources, such as diagnostic Java or a Gradle init script.
    diagnostic_inputs: tuple[Path, ...] = ()
    preflight_only: Callable[[], None] | None = None


def run_suite(root: Path, family: str, jobs: list[Job], env: dict[str, str], heartbeat_seconds: int = 30,
              *, keep_inputs: bool = False, on_success: Callable[[], None] | None = None,
              request: dict | None = None, force: bool = False, offline_only: bool = False,
              plan: bool = False) -> int:
    """Run in order, retaining failure evidence and publishing one atomic status."""
    if not jobs:
        raise ValueError("suite needs at least one run")
    unique_runs([job.run for job in jobs])
    status = root / "build" / family / "suite-status.json"
    if is_link(status):
        raise ValueError(f"refusing symlinked status path: {status}")
    completed: list[dict[str, object]] = []
    force, offline_only, plan = probe_reuse.modes(force, offline_only, plan)
    with nullcontext() if plan else exclusive_lock(root):
        suite_source_before = source_fingerprint(root)
        reused = []
        pending = []
        signatures = {}
        runtime = None
        # Never substitute a cached result for an explicit before/after restart,
        # a recording finalizer, or an arbitrary stateful callback.
        opts = (request or {}).get("options", {})
        for job in jobs:
            if os.path.lexists(job.run / ARCHIVED_MODEL_INPUTS):
                raise ValueError("model inputs archived; restore using the marker's archive instructions before launching")
            standard = job.prepare is None and job.check_receipt in (density_receipt, streams_receipt)
            eligible = (on_success is None and not opts.get("verify_restart") and not opts.get("replay_terrain")
                        and (request is not None or standard))
            if eligible:
                if runtime is None:
                    runtime = probe_reuse.runtime_identity(env)
                signatures[job.run] = probe_reuse.signature(
                    family, job, runtime, request, suite_source_before, input_fingerprint(root, job.diagnostic_inputs))
            hit = eligible and not force and probe_reuse.reusable(
                root, family, job, suite_source_before, signatures[job.run])
            if hit:
                reused.append(job.run.name)
            else:
                pending.append(job)
        if plan or offline_only or reused:
            print(json.dumps({"suite": family, "status": "planned" if plan else "offline" if offline_only
                              else "reused" if not pending else "partial", "reused": reused,
                              "pending": [job.run.name for job in pending]}), flush=True)
        if plan:
            return 0
        if offline_only:
            for job in pending:
                if job.preflight_only is not None:
                    job.preflight_only()
                elif job.prepare is not None:
                    job.prepare()
            return 0
        if reused and keep_inputs:
            from probe_storage import maintain
            maintain(root, family, [j.run for j in jobs if j.run.name in reused], keep_inputs=True)
        if not pending:
            return 0
        jobs = pending
        for job in jobs:
            if job.run in signatures:
                memo = probe_reuse.record_path(root, family, job)
                memo.parent.mkdir(exist_ok=True)
                # Invalidate before preflight. A failed forced attempt must not
                # fall back to the previous success, even if no child started.
                atomic_json(memo, {"schema": 1, "status": "pending"})
        # Freeze probe-only sources before any preflight can compile or alter them.
        diagnostic_before = [input_fingerprint(root, job.diagnostic_inputs) for job in jobs]
        # Validate every job before launching any child, while fixture state is locked.
        for job in jobs:
            if os.path.lexists(job.run / ARCHIVED_MODEL_INPUTS):
                raise ValueError("model inputs archived; restore using the marker's archive instructions before launching")
            if job.prepare is not None:
                job.prepare()
        for index, job in enumerate(jobs):
            if input_fingerprint(root, job.diagnostic_inputs) != diagnostic_before[index]:
                raise ValueError(f"diagnostic inputs changed during preflight: {job.run.name}")
        if source_fingerprint(root) != suite_source_before:
            raise ValueError("production sources changed during preflight")
        suite_started = utc_now()
        suite_begun = time.monotonic()
        for index, job in enumerate(jobs):
            if is_link(job.receipt) or is_link(job.receipt.parent):
                raise ValueError(f"refusing symlinked receipt: {job.receipt}")
            log = job.run / "launcher-output.txt"
            if is_link(log):
                raise ValueError(f"refusing symlinked launcher log: {log}")
            prior = job.receipt.stat().st_mtime_ns if job.receipt.exists() else None
            source_before = suite_source_before
            diagnostic_before_job = diagnostic_before[index]
            manifest = job.run / "input-manifest.json"
            manifest_before = sha256(manifest) if manifest.is_file() else None
            started_ns = time.time_ns()
            begun = time.monotonic()
            started = utc_now()
            active = {"name": job.run.name, "started": started, "elapsedSeconds": 0}
            atomic_json(status, {"started": suite_started, "active": active, "completed": completed})
            if source_fingerprint(root) != suite_source_before:
                raise ValueError(f"production sources changed before probe: {job.run.name}")
            if input_fingerprint(root, job.diagnostic_inputs) != diagnostic_before_job:
                raise ValueError(f"diagnostic inputs changed before probe: {job.run.name}")
            code: int | None = None
            launch_error: str | None = None
            try:
                with log.open("wb") as output:
                    # A file descriptor streams child output without buffering it in RAM.
                    flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
                    with subprocess.Popen(job.command, cwd=root, env=env, stdout=output,
                                          stderr=subprocess.STDOUT, shell=False,
                                          creationflags=flags) as process:
                        while True:
                            try:
                                code = process.wait(timeout=heartbeat_seconds)
                                break
                            except subprocess.TimeoutExpired:
                                active["elapsedSeconds"] = round(time.monotonic() - begun, 1)
                                atomic_json(status, {"started": suite_started, "active": active,
                                                     "completed": completed,
                                                     "elapsedSeconds": round(time.monotonic() - suite_begun, 1)})
            except OSError as exc:
                launch_error = f"launch_error:{type(exc).__name__}: {exc}"
                with log.open("ab") as output:
                    output.write((launch_error + "\n").encode("utf-8", errors="replace"))
            if is_link(job.receipt) or is_link(job.receipt.parent):
                receipt_status = "invalid_receipt:symlink"
            elif not job.receipt.is_file():
                receipt_status = "missing_receipt"
            else:
                modified = job.receipt.stat().st_mtime_ns
                if modified < started_ns or (prior is not None and modified <= prior):
                    receipt_status = "stale_receipt"
                else:
                    try:
                        receipt_status = job.check_receipt(job.receipt)
                    except (ValueError, OSError, UnicodeError) as exc:
                        receipt_status = f"invalid_receipt:{type(exc).__name__}: {exc}"
            if source_fingerprint(root) != source_before:
                receipt_status = "production_sources_changed_during_probe"
            if input_fingerprint(root, job.diagnostic_inputs) != diagnostic_before_job:
                receipt_status = "diagnostic_inputs_changed_during_probe"
            if (sha256(manifest) if manifest.is_file() else None) != manifest_before:
                receipt_status = "fixture_manifest_changed_during_probe"
            ok = code == 0 and receipt_status == "success"
            summary: dict[str, object] = {"name": job.run.name, "processExit": code,
                                          "probeStatus": receipt_status, "success": ok,
                                          "started": started, "finished": utc_now(),
                                          "elapsedSeconds": round(time.monotonic() - begun, 1),
                                          "log": str(log)}
            if launch_error:
                summary["error"] = launch_error
            atomic_json(job.run / PROBE_RECEIPT, {
                **summary, "schema": 1, "kind": "probe-validation",
                "sourceFingerprint": source_before, "inputManifestSha256": manifest_before,
                **({"diagnosticInputsSha256": diagnostic_before_job,
                    "diagnosticInputs": diagnostic_input_names(root, job.diagnostic_inputs)}
                   if job.diagnostic_inputs else {}),
                "receipt": str(job.receipt.relative_to(job.run)),
                "receiptSha256": sha256(job.receipt) if job.receipt.is_file() else None,
                "command": job.command, "javaHome": env.get("JAVA_HOME"),
            })
            completed.append(summary)
            print(json.dumps(summary), flush=True)
            atomic_json(status, {"started": suite_started, "active": None,
                                 "completed": completed,
                                 "elapsedSeconds": round(time.monotonic() - suite_begun, 1)})
        success = all(row["success"] for row in completed)
        storage: dict[str, object] = {"status": "skipped", "reason": "suite_failed"}
        finalization_error = None
        if success:
            # Restart checks have already completed in receipt callbacks. Terrain
            # recordings must also be sealed before any historical inputs retire.
            try:
                if on_success is not None:
                    on_success()
            except (OSError, ValueError, RuntimeError) as exc:
                success = False
                finalization_error = f"{type(exc).__name__}: {exc}"
                storage = {"status": "skipped", "reason": "finalization_failed"}
            if success:
                try:
                    from probe_storage import maintain
                    storage = maintain(root, family, [job.run for job in jobs], keep_inputs=keep_inputs)
                except (OSError, ValueError, RuntimeError) as exc:
                    success = False
                    storage = {"status": "failed", "error": f"{type(exc).__name__}: {exc}"}
        elif not keep_inputs:
            # Never advance the successful-run retention window after a failure.
            # Only reclaim verified duplicates from an exited, failed job.
            from idle_inputs import archive
            for job, row in zip(jobs, completed):
                if row["success"] or row["processExit"] is None or not (job.run / "input-manifest.json").is_file():
                    continue
                try:
                    row["idleStorage"] = archive(root, job.run, failed_only=True)
                except (KeyError, OSError, ValueError, RuntimeError, TypeError) as exc:
                    row["idleStorage"] = {"status": "failed", "error": str(exc)}
        final = {"started": suite_started, "finished": utc_now(), "active": None,
                 "completed": completed, "success": success, "storage": storage,
                 "elapsedSeconds": round(time.monotonic() - suite_begun, 1)}
        if finalization_error is not None:
            final["finalizationError"] = finalization_error
        if reused:
            final["reused"] = reused
        # A failed sibling does not invalidate a completed independent fixture.
        # Never certify a failed run or a batch with broken storage/finalization.
        if (signatures and (success or storage.get("reason") == "suite_failed")
                and source_fingerprint(root) == suite_source_before and probe_reuse.runtime_identity(env) == runtime):
            for job, row in zip(jobs, completed):
                if (not row["success"] or job.run not in signatures
                        or os.path.lexists(job.run / ARCHIVED_MODEL_INPUTS)):
                    continue
                latest = probe_reuse.signature(family, job, runtime, request, suite_source_before,
                                               input_fingerprint(root, job.diagnostic_inputs))
                if latest != signatures[job.run]:
                    continue
                memo = probe_reuse.record_path(root, family, job)
                atomic_json(memo, probe_reuse.binding(root, job, suite_source_before, latest))
        atomic_json(status, final)
        print(json.dumps({"suite": family, "success": success, "storage": storage,
                          **({"finalizationError": finalization_error} if finalization_error else {})}), flush=True)
    return 0 if success else 1
