"""Reuse the completed server fixture only while its immutable evidence still matches."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
from build_evidence import PROBE_RECEIPT, input_fingerprint, read_validation, sha256


def add_controls(parser):
    parser.add_argument("--plan", action="store_true", help="inspect matching evidence without launching anything")
    parser.add_argument("--offline-only", action="store_true", help="check inputs without starting Minecraft")
    parser.add_argument("--force", action="store_true", help="ignore matching prior results; keep normal fixture checks")


def modes(force=False, offline_only=False, plan=False):
    return (force or os.getenv("MC_TEST_FORCE") == "1",
            offline_only or os.getenv("MC_TEST_OFFLINE_ONLY") == "1",
            plan or os.getenv("MC_TEST_PLAN") == "1")


def controls(args, caller):
    """CLI-only options and callback code matter even if the JVM command is the same."""
    ignore = {"name", "names", "runs", "keep_inputs", "force", "offline_only", "plan"}
    args_key = {k: v for k, v in vars(args).items() if k not in ignore}
    return dict(force=args.force, offline_only=args.offline_only, plan=args.plan,
                request={"caller": str(Path(caller).resolve()), "callerSHA": sha256(Path(caller)),
                         "options": json.loads(json.dumps(args_key, default=str))})


def runtime_identity(env):
    """Hash the effective Java installation once across jobs in the same suite."""
    runtime = {name: env.get(name) for name in ("JAVA_HOME", "GRADLE_USER_HOME", "JAVA_TOOL_OPTIONS",
               "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "_JAVA_OPTIONS", "GRADLE_OPTS",
               "CUDA_VISIBLE_DEVICES", "JAVA_OPTS")}
    home = env.get("JAVA_HOME")
    if not home and env.get("PATH"):
        java = shutil.which("java", path=env["PATH"])
        if java:
            home = Path(java).resolve().parents[1]
            runtime["resolved_java"] = str(home)
    if home:
        executable = ".exe" if os.name == "nt" else ""
        for file in ("release", "bin/java" + executable, "bin/javac" + executable,
                     "lib/modules", "bin/server/jvm.dll", "lib/server/libjvm.so", "lib/server/libjvm.dylib"):
            path = Path(home) / file
            runtime[file] = sha256(path) if path.is_file() else None
    return hashlib.sha256(json.dumps(runtime, sort_keys=True).encode()).hexdigest()


def signature(family, job, runtime, request, source, diagnostic):
    settings = dict(schema=1, family=family, command=job.command, request=request,
                    runtime=runtime, source=source, diagnostic=diagnostic,
                    validator=sha256(Path(__file__)), suite=sha256(Path(__file__).with_name("probe_suite.py")),
                    receipt=job.receipt.relative_to(job.run).as_posix())
    return hashlib.sha256(json.dumps(settings, ensure_ascii=False, sort_keys=True).encode()).hexdigest()


def record_path(root, family, job):
    directory = root / "build" / family / ".verified-tests"
    if (directory.is_symlink() or getattr(directory, "is_junction", lambda: False)()
            or directory.resolve() != directory.absolute()):
        raise ValueError("refusing redirected test evidence folder")
    return directory / (job.run.name + ".json")


def binding(root, job, source, signature):
    """A new game receipt must never be synthesized from old or offline data."""
    record = read_validation(job.run / PROBE_RECEIPT, source, root)
    row = record["result"]
    if (row["command"] != job.command or (job.run / row["receipt"]) != job.receipt
            or not (job.run / "launcher-output.txt").is_file()):
        raise ValueError("incomplete server test evidence")
    # Include all post-run evidence, world/config and mutable assets. The small
    # index lives outside the fixture and does not affect its fingerprint.
    return dict(schema=1, signature=signature, receipt=record["sha256"],
                fixture=input_fingerprint(root, (job.run,)))


def reusable(root, family, job, source, signature):
    path = record_path(root, family, job)
    if not path.is_file() or path.is_symlink():
        return False
    try:
        record = json.loads(path.read_bytes())
        return (record.get("signature") == signature
                and record == binding(root, job, source, signature))
    except (KeyError, ValueError, TypeError, OSError, AttributeError):
        return False
