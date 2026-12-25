"""Retire completed diagnostic runtime copies into a shared, checked object store."""
from __future__ import annotations

import argparse
from contextlib import contextmanager, nullcontext
import json
import ntpath
import os
from pathlib import Path, PureWindowsPath
import re
import shutil
import stat
import sys
import uuid

from build_evidence import sha256
from probe_storage import (FAMILIES, GUARD, MANAGED, MODELS, PIN, RUNTIME_ARCHIVE_SCHEMA,
                           _atomic, _legacy_protected, _link, _read, _regular, _root, _validation)
from probe_store import object_path as store_object
from probe_suite import exclusive_lock


KIND = "client-runtime-inputs"
TEMPLATE_KIND = "fps-runtime-template"
STORE = "runtime-objects"
CACHE = re.compile(r"(?:base|coarse|decoder)-(?:unknown|[0-9.]+)-[0-9a-f]{16}\.onnx")
HEX = re.compile(r"[0-9a-f]{64}")
PHOTON = Path("photon-waving-9chunks-20261029/client-probe/runs")
CHUNK_EXTRA_DIRS = {
    ("config", "super_resolution", "libraries"): ".dll",
    (".sable", "natives"): ".dll",
    ("resourcepacks",): ".zip",
    ("shaderpacks",): ".zip",
}


def require_live_inputs(source):
    if os.path.lexists(source / GUARD):
        raise ValueError(f"restore this source using the restore_command in {source / GUARD}")


def reserved_chunk_filename(name):
    if hasattr(ntpath, "isreserved"):
        return ntpath.isreserved(name)
    return PureWindowsPath(name).is_reserved() or re.search(r'[<>"|?*\x00-\x1f]', name) is not None


def category(name, *, chunk=False):
    if not isinstance(name, str) or "\\" in name:
        return None
    p = Path(name)
    if p.is_absolute() or p.drive or p.as_posix() != name or ".." in p.parts or ":" in name:
        return None
    parts = p.parts
    if len(parts) == 2 and parts[0] in ("models", "terrain-diffusion-models") and p.name in MODELS:
        return "model"
    if len(parts) == 3 and parts[0] in ("models", "terrain-diffusion-models") and parts[1] == "onnx-cache" and CACHE.fullmatch(p.name):
        return "cache"
    if len(parts) == 2 and parts[0] == "mods" and p.name.lower().endswith((".jar", ".jar.disabled")):
        return "mod"
    if len(parts) >= 2 and parts[0] in ("natives", "restart-natives", "purescale_natives") and p.suffix.lower() == ".dll":
        return "native"
    if (chunk and CHUNK_EXTRA_DIRS.get(parts[:-1]) == p.suffix.lower()
            and not reserved_chunk_filename(p.name)):
        return "chunk-extra"
    return None


def chunk_run(root, run):
    return run.parent == root / "build/chunk-profile"


def chunk_extra_paths(root, run):
    names = set()
    for parts in CHUNK_EXTRA_DIRS:
        directory = _regular(run.joinpath(*parts), root)
        if directory.is_dir():
            names.update(name for entry in directory.iterdir()
                         if category(name := entry.relative_to(run).as_posix(), chunk=True) == "chunk-extra")
    return names


def client_layout(root, run):
    build = _regular(root / "build", root)
    run = _regular(run, root)
    parts = run.relative_to(root).parts
    if len(parts) == 5 and parts[0] == ".tmp" and parts[2:4] == ("build", "chunk-profile"):
        checkout = root / parts[0] / parts[1]
        if _regular(checkout / "settings.gradle", root).is_file():
            build = checkout / "build"
    parent = run.parent.relative_to(build)
    if parent == Path("chunk-profile"):
        return "input-manifest.json", "files", "launch-result.json"
    if parent == PHOTON:
        return "prepare-receipt.json", "files_sha256", "launch-receipt.json"
    if parent.as_posix() in FAMILIES:
        return "input-manifest.json", "sha256", "validation-evidence.json"
    if parent.parts and parent.parts[0] == "inference-bench":
        if (run / "capture-preparation.json").is_file():
            return "capture-preparation.json", "models", "capture-run-receipt.json"
        if (run / "preparation.json").is_file():
            return "preparation.json", "models", "status.json"
    reserved = {"world", "saves", "template", "mods", "config", "probe-inputs", ".git"}
    if (run.parent.name == "runs" and not reserved.intersection(s.lower() for s in parent.parts)
            and _regular(run / "manifest.json", build).is_file()):
        return "input-receipt.json", "files_sha256", "launch-result.json"
    raise ValueError(f"unsupported completed client fixture: {run}")


def independent(path):
    s = path.stat(follow_symlinks=False)
    if not stat.S_ISREG(s.st_mode) or s.st_nlink != 1:
        raise ValueError(f"expected an independent file: {path}")
    return s


def confirm(path, row):
    if independent(path).st_size != row["bytes"] or sha256(path) != row["sha256"]:
        raise ValueError(f"archive content differs: {path}")


def copy_input(source, dest, row):
    temp = dest.with_name("." + dest.name + "." + uuid.uuid4().hex + ".tmp")
    try:
        with source.open("rb") as src, temp.open("xb") as dst:
            shutil.copyfileobj(src, dst, 8 * 1024 * 1024)
            dst.flush()
            os.fsync(dst.fileno())
        confirm(temp, row)
        os.utime(temp, ns=(row["mtime_ns"], row["mtime_ns"]))
        if os.name == "nt":
            os.rename(temp, dest)  # Refuses an existing destination.
        else:
            os.link(temp, dest)  # Atomic publication of the independent temporary copy.
    finally:
        temp.unlink(missing_ok=True)


def object_path(root, row, *, chunk=False, write=False):
    key = row["sha256"]
    kind = category(row["path"], chunk=chunk)
    if (not kind or not isinstance(key, str) or not HEX.fullmatch(key)
            or type(row.get("bytes")) is not int or row["bytes"] <= 0
            or type(row.get("mtime_ns")) is not int or row["mtime_ns"] < 0):
        raise ValueError("invalid archived input")
    pools = {"model": ("models",), "cache": (STORE, "chunk-profile-onnx-cache")}
    pool = row["pool"]
    if pool not in pools.get(kind, (STORE,)):
        raise ValueError("invalid restoration pool")
    return store_object(root, pool, key, write=write)


def normalized_hashes(hashes, *, chunk=False):
    if not isinstance(hashes, dict):
        raise ValueError("invalid prepared input hashes")
    normalized = {}
    for name, expected in hashes.items():
        name = name.replace("\\", "/")
        if chunk:
            folded = os.path.normcase(name).replace("\\", "/")
            if category(folded, chunk=True) == "chunk-extra":
                name = folded
        if name in normalized and normalized[name] != expected:
            raise ValueError(f"conflicting prepared input hashes: {name}")
        normalized[name] = expected
    return normalized


def stage_inputs(root, run, hashes, *, exempt=(), server=False, declared_only=False,
                 model_dir="terrain-diffusion-models", chunk=False):
    """Stage verified objects before writing a guard. Undeclared server files stay local."""
    hashes = normalized_hashes(hashes, chunk=chunk)
    names = {key for key in hashes if category(key) and (not server or category(key) in ("mod", "cache"))}
    if not server and not declared_only:
        names.update(model_dir + "/" + name for name in MODELS)
        for folder in (model_dir + "/onnx-cache", "natives", "restart-natives"):
            directory = _regular(run / folder, root)
            if directory.is_dir():
                for current, dirs, files in os.walk(directory, followlinks=False):
                    dirs[:] = [d for d in dirs if not _link(Path(current) / d)]
                    names.update((Path(current) / f).relative_to(run).as_posix() for f in files)
    if chunk:
        names.update(chunk_extra_paths(root, run))
    return stage_files(root, run, names.difference(exempt), hashes, chunk=chunk)


def stage_files(root, run, names, hashes, *, chunk=False):
    rows, verified, created = [], set(), 0
    for name in sorted(names):
        kind = category(name, chunk=chunk)
        if not kind:
            continue
        path = _regular(run / name, root)
        if not path.is_file():
            continue
        s = path.stat(follow_symlinks=False)
        if (not stat.S_ISREG(s.st_mode) or s.st_nlink != 1 or s.st_size == 0
                or getattr(s, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_READONLY", 1)):
            continue
        key = sha256(path)
        hash_name = os.path.normcase(name).replace("\\", "/") if kind == "chunk-extra" else name
        expect = hashes.get(hash_name)
        if isinstance(expect, dict):
            expect = expect.get("sha256")
        if hash_name in hashes and key != expect:
            continue
        pool = "models" if kind == "model" else STORE
        if kind == "cache" and store_object(root, "chunk-profile-onnx-cache", key, write=True).is_file():
            pool = "chunk-profile-onnx-cache"
        row = {"path":name, "sha256":key, "bytes":s.st_size, "mtime_ns":s.st_mtime_ns, "pool":pool}
        obj = object_path(root, row, chunk=chunk, write=True)
        if obj not in verified:
            if os.path.lexists(obj):
                confirm(obj, row)
            else:
                obj.parent.mkdir(parents=True, exist_ok=True)
                copy_input(path, obj, row)
                created += s.st_size
            verified.add(obj)
        rows.append(row)
    return rows, created


def remove_inputs(root, run, rows, *, recheck_objects=False, chunk=False):
    if recheck_objects:
        for row in rows:
            confirm(object_path(root, row, chunk=chunk), row)
    for row in rows:
        object_path(root, row, chunk=chunk)
        path = _regular(run / row["path"], root)
        if os.path.lexists(path):
            confirm(path, row)
            path.unlink()


def restore_inputs(root, run, rows, *, chunk=False):
    pending = []
    for row in rows:
        obj = object_path(root, row, chunk=chunk)
        confirm(obj, row)
        dest = _regular(run / row["path"], run)
        if os.path.lexists(dest):
            confirm(dest, row)
        else:
            pending.append((obj, dest, row))
    for obj, dest, row in pending:
        dest.parent.mkdir(parents=True, exist_ok=True)
        copy_input(obj, dest, row)
    return len(pending)


def historical_paths(root):
    """Some early cleanup plans use a file inside a run as their restoration master."""
    build = root / "build"
    paths = set(_legacy_protected(root))
    for plan in build.glob("cleanup-*/plan.json"):
        paths.update(row["path"] for row in _read(plan).get("preserved", []) if "path" in row)
    for plan in build.glob("cleanup-*-runtime/*files.json"):
        paths.update(row[0] for row in _read(plan).get("references", {}).values())
    return tuple(Path(path) for path in paths)


def historical_source(root, run, paths=None):
    relative = run.relative_to(root)
    if paths is None:
        paths = historical_paths(root)
    return any(relative.is_relative_to(path) or path.is_relative_to(relative) for path in paths)


def terminal_inputs(run, manifest, launch):
    evidence = _read(run / launch)
    if launch == "validation-evidence.json":
        if (evidence.get("kind") != "probe-validation" or type(evidence.get("processExit")) is not int
                or not evidence.get("finished") or evidence.get("inputManifestSha256") != sha256(run / "input-manifest.json")):
            raise ValueError("server validation does not identify a finished run with these inputs")
    elif launch == "capture-run-receipt.json":
        if (manifest.get("kind") != "decoder_input_capture_preparation" or evidence.get("kind") != "decoder_input_capture_run"
                or type(evidence.get("exitCode")) is not int or evidence.get("timedOut") is not False
                or evidence.get("stdoutSha256") != sha256(run / "capture-stdout.log")):
            raise ValueError("missing terminal decoder capture")
    elif launch == "status.json":
        if (manifest.get("kind") != "pipeline_device_benchmark_preparation" or evidence.get("state") != "success"
                or not evidence.get("completedUtc") or _read(run / "summary.json").get("success") is not True):
            raise ValueError("pipeline benchmark has not finished")
    elif type(evidence.get("exit_code")) is not int:
        raise ValueError("client process has no terminal exit record")


def extend_server_archive(root, run, record, hashes):
    """Add bulk files to an older model-only archive without changing its restoration command."""
    _validation(run)
    managed = _read(run / MANAGED)
    if (record.get("schema") not in (1, RUNTIME_ARCHIVE_SCHEMA)
            or record.get("fixture") != run.relative_to(root).as_posix()
            or not record.get("models") or record["models"] != managed.get("models")):
        raise ValueError("invalid managed server archive")
    for model in record["models"]:
        if model["name"] not in MODELS or not HEX.fullmatch(model["sha256"]):
            raise ValueError("invalid managed model")
        obj = store_object(root, "models", model["sha256"])
        confirm(obj, model)
    if "runtime_inputs" in record:
        remove_inputs(root, run, record["runtime_inputs"], recheck_objects=True)
        if record["schema"] == 1 and record["runtime_inputs"]:
            _atomic(run / GUARD, {**record, "schema":RUNTIME_ARCHIVE_SCHEMA})
        return {"status":"already-archived"}
    rows, created = stage_inputs(root, run, hashes, server=True)
    if rows:
        _atomic(run / GUARD, {**record, "schema":RUNTIME_ARCHIVE_SCHEMA, "runtime_inputs":rows})
        remove_inputs(root, run, rows)
    return {"status":"archived", "files":len(rows), "net_bytes":sum(row["bytes"] for row in rows)-created}


def extend_chunk_archive(root, run, record, hashes):
    """Append only the extra chunk inputs; do not reconsider old mod exemptions."""
    if record.get("schema") != 1:
        raise ValueError("unrecognized chunk input archive schema")
    existing = set()
    for row in record["files"]:
        confirm(object_path(root, row, chunk=True), row)
        path = _regular(run / row["path"], run)
        if os.path.lexists(path):
            confirm(path, row)
        existing.add(os.path.normcase(row["path"]))

    hashes = normalized_hashes(hashes, chunk=True)
    names = {name for name in chunk_extra_paths(root, run) if os.path.normcase(name) not in existing}
    rows, created = stage_files(root, run, names, hashes, chunk=True)
    if rows:
        files = record["files"] + rows
        _atomic(run / GUARD, {**record, "files":files, "input_bytes":sum(row["bytes"] for row in files),
                              "new_object_bytes":record.get("new_object_bytes", 0) + created})
    # If an unlink fails, the published guard already covers every staged input.
    remove_inputs(root, run, record["files"] + rows, chunk=True)
    result = {"status":"archived", "files":len(record["files"]) + len(rows)}
    if rows:
        result["net_bytes"] = sum(row["bytes"] for row in rows) - created
    return result


def write_archive(root, run, rows, created, kind, *, chunk=False, **metadata):
    if not rows:
        return {"status":"no-bulk-inputs"}
    relative = run.relative_to(root).as_posix()
    record = {"schema":1, "kind":kind, "fixture":relative, "files":rows, **metadata,
              "new_object_bytes":created, "input_bytes":sum(row["bytes"] for row in rows),
              "restore_command":f'python -B tools/runtime_inputs.py restore "{relative}"'}
    _atomic(run / GUARD, record)
    remove_inputs(root, run, rows, chunk=chunk)
    return {"status":"archived", "files":len(rows), "net_bytes":record["input_bytes"] - created}


def template_inputs(root, template):
    relative = _regular(template, root).relative_to(root / "build")
    reserved = {"world", "saves", "template", "runs", "mods", "config", "probe-inputs", ".git"}
    if (template.name != "template" or len(relative.parts) < 2
            or reserved.intersection(p.lower() for p in relative.parts[:-1])):
        raise ValueError(f"unsupported FPS template directory: {template}")
    path = _regular(template / "manifest.json", root)
    manifest = _read(path)
    hashes = manifest.get("files_sha256")
    if manifest.get("complete") is not True or not manifest.get("world") or not isinstance(hashes, dict):
        raise ValueError(f"incomplete FPS snapshot: {template}")
    hashes = {name.replace("\\", "/"): key for name, key in hashes.items()}
    for required in ("source-instance.cfg", "saves/fps-scene/level.dat"):
        if required not in hashes or sha256(_regular(template / required, root)) != hashes[required]:
            raise ValueError(f"FPS snapshot differs from its manifest: {required}")
    return hashes


def template_archive(root, template, hashes):
    record = _read(_regular(template / GUARD, root))
    if (record.get("kind") != TEMPLATE_KIND or record.get("schema") != 1
            or record.get("fixture") != template.relative_to(root).as_posix()
            or record.get("manifestSha256") != sha256(template / "manifest.json")
            or any(row["sha256"] != hashes.get(row["path"]) for row in record["files"])):
        raise ValueError(f"check the original restore_command in {template / GUARD}")
    return record


def archive_template(root, template, *, keep=False, release_pin=False):
    root = _root(root)
    hashes = template_inputs(root, template)
    pin = _regular(template / PIN, root)
    if historical_source(root, template) or (os.path.lexists(pin) and not release_pin):
        return {"status":"protected"}
    if release_pin and pin.exists():
        if _read(pin).get("kind") != "probe-input-pin":
            raise ValueError(f"unrecognized pin: {pin}")
        pin.unlink()
    marker = _regular(template / GUARD, root)
    if keep:
        if os.path.lexists(marker):
            restore_client(root, template)
        _atomic(pin, {"schema":1, "kind":"probe-input-pin"})
        return {"status":"pinned"}
    if os.path.lexists(marker):
        record = template_archive(root, template, hashes)
        remove_inputs(root, template, record["files"], recheck_objects=True)
        return {"status":"already-archived"}
    rows, created = stage_inputs(root, template, hashes, declared_only=True)
    return write_archive(root, template, rows, created, TEMPLATE_KIND, manifestSha256=sha256(template / "manifest.json"))


def finish_template(root, template, *, keep=False):
    if template.is_relative_to(root / "build"):
        with exclusive_lock(root):
            archive_template(root, template, keep=keep)


def is_fps_template(run):
    return run.name == "template" and run.parent.name != "runs" and (run / "source-instance.cfg").is_file()


def copy_fps_template(root, template, target):
    """Copy an FPS scene into a new trial with its own verified, writable inputs."""
    root = _root(root)
    template = _root(template)
    target = _regular(target.absolute(), target.absolute().parent)
    if target.is_relative_to(template):
        raise ValueError("the new FPS trial must be outside its source template")
    managed = template.is_relative_to(root / "build")
    with exclusive_lock(root) if managed else nullcontext():
        rows = []
        if os.path.lexists(template / GUARD):
            if not managed:
                require_live_inputs(template)
            rows = template_archive(root, template, template_inputs(root, template))["files"]
        target.mkdir(parents=True, exist_ok=False)
        identity = target.stat()
        try:
            def skip_storage_markers(directory, names):
                return {GUARD, PIN}.intersection(names) if Path(directory) == template else set()
            shutil.copytree(template, target, dirs_exist_ok=True, ignore=skip_storage_markers)
            restore_inputs(root, target, rows)
        except BaseException:
            if _regular(target, target.parent).resolve(strict=True) == target and os.path.samestat(identity, target.stat()):
                shutil.rmtree(target)
            raise


def retire(root, run, *, keep=False, release_pin=False):
    root = _root(root)
    if is_fps_template(run):
        return archive_template(root, run, keep=keep, release_pin=release_pin)
    manifest_name, field, launch = client_layout(root, run)
    chunk = chunk_run(root, run)
    relative = run.relative_to(root).as_posix()
    if historical_source(root, run) or (os.path.lexists(run / PIN) and not release_pin):
        return {"status":"protected"}
    if launch == "launch-result.json" and manifest_name == "input-manifest.json" and os.path.lexists(run / "restart-process.json"):
        launch = "restart-launch-result.json"
    manifest = _read(run / manifest_name)
    terminal_inputs(run, manifest, launch)
    server = launch == "validation-evidence.json"
    if server and os.path.lexists(run / MANAGED) and not os.path.lexists(run / GUARD):
        return {"status":"suite-managed"}
    if release_pin and os.path.lexists(run / PIN):
        pin = _regular(run / PIN, root)
        if _read(pin).get("kind") != "probe-input-pin":
            raise ValueError(f"unrecognized pin: {pin}")
        pin.unlink()
    if keep:
        _atomic(run / PIN, {"schema":1, "kind":"probe-input-pin"})
        return {"status":"pinned"}
    marker = _regular(run / GUARD, root)
    if os.path.lexists(marker):
        record = _read(marker)
        if server and record.get("kind") == "probe-input-archive":
            return extend_server_archive(root, run, record, manifest.get("sha256", {}))
        if record.get("kind") != KIND or record.get("fixture") != relative:
            return {"status":"existing-archive"}
        if chunk:
            return extend_chunk_archive(root, run, record, manifest.get(field, {}))
        remove_inputs(root, run, record["files"], recheck_objects=True)
        return {"status":"archived", "files":len(record["files"])}
    hashes = manifest.get(field, {})
    if not isinstance(hashes, dict):
        raise ValueError("invalid prepared input hashes")
    exempt = set()
    model_dir = "terrain-diffusion-models"
    if field == "models":
        model_dir = "models"
        hashes = {"models/" + name: value for name, value in hashes.items()}
        if launch == "capture-run-receipt.json":
            # Decoder-only benchmarks read this model directly from the completed capture.
            exempt.add("models/decoder_model.onnx")
    if server:
        hashes = {**{model_dir + "/" + k: v for k, v in manifest.get("modelAssets", {}).items()}, **hashes}
    for name in (manifest.get("probe_jar"), (manifest.get("terrain_diffusion_artifact") or {}).get("source_filename")):
        if isinstance(name, str):
            exempt.add("mods/" + name)
    rows, created = stage_inputs(root, run, hashes, exempt=exempt, model_dir=model_dir, chunk=chunk)
    return write_archive(root, run, rows, created, KIND, chunk=chunk)


def restore_client(root, run):
    root = _root(root)
    marker = _regular(run / GUARD, root)
    if is_fps_template(run):
        record = template_archive(root, run, template_inputs(root, run))
    else:
        record = _read(marker)
        if "idle_manifest" in record:
            from idle_inputs import layout
            _, manifest = layout(root, run)
            if (record["idle_manifest"] != manifest or
                    sha256(_regular(run / manifest, root)) != record["idle_manifest_sha256"]):
                raise ValueError("idle fixture manifest changed")
            if any(category(row["path"]) not in ("model", "cache") for row in record["files"]):
                raise ValueError("unexpected idle model path")
        else:
            client_layout(root, run)
        if record.get("kind") != KIND or record.get("fixture") != run.relative_to(root).as_posix():
            raise ValueError(f"follow the original restore_command in {marker}")
    count = restore_inputs(root, run, record["files"], chunk=chunk_run(root, run))
    marker.unlink()
    return {"restored":count}


def archived_model_sources(root, directory):
    """Supply verified source files for a new private copy without expanding the old capture."""
    run = directory.parent
    if not os.path.lexists(run / GUARD):
        return {}
    root = _root(root)
    client_layout(root, run)
    marker = _read(run / GUARD)
    if marker.get("kind") != KIND or marker.get("fixture") != run.relative_to(root).as_posix():
        require_live_inputs(run)
    sources = {}
    for row in marker["files"]:
        short = Path(row["path"])
        if short.parts[0] != directory.name or category(row["path"]) not in ("model", "cache"):
            continue
        stored = object_path(root, row)
        confirm(stored, row)
        path = _regular(run / short, root)
        if os.path.lexists(path):
            confirm(path, row)
        sources[short.relative_to(directory.name).as_posix()] = stored
    return sources


@contextmanager
def finished_client(root, run, result_name, *, keep=False, locked=False, restart=False, enabled=True):
    """Only retire the invocation that actually produced a fresh process exit."""
    result = run / result_name
    if not enabled or not run.is_relative_to(root / "build") or os.path.lexists(result):
        yield
        return
    hydrated = restart and os.path.lexists(run / GUARD) and not os.path.lexists(run / "restart-process.json")
    if hydrated:
        restore_client(root, run)  # Chunk restarts already hold the suite lock.
    try:
        yield
    finally:
        failure = sys.exc_info()[1]
        try:
            ended = result.is_file() and type(_read(result).get("exit_code")) is int
            if ended or (hydrated and not os.path.lexists(run / "restart-process.json")):
                with nullcontext() if locked else exclusive_lock(root):
                    retire(root, run, keep=keep)
        except (OSError, ValueError, RuntimeError, KeyError) as error:
            if failure is None:
                raise
            failure.add_note(f"Runtime cleanup also failed: {error}")
            print(f"Runtime cleanup pending for {run}: {error}", file=sys.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("archive", "archive-idle", "restore", "unpin"))
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    root = _root(Path(__file__).absolute().parents[1])
    with exclusive_lock(root):
        run = root / args.fixture
        if args.action == "archive-idle":
            from idle_inputs import archive
            result = archive(root, run)
        elif args.action == "restore":
            result = restore_client(root, run)
        else:
            result = retire(root, run, release_pin=args.action == "unpin")
    print(json.dumps(result))
