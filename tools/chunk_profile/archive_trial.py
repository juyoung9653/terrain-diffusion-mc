"""Finish only the just-verified one-shot trial owned by the current runner."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re
import stat
import sys
import time
import uuid

from chunk_profile import compare_rpg as saved
from chunk_profile import reuse

try:
    import psutil
except ModuleNotFoundError:
    sys.path.insert(0, str(saved.ROOT.parent / "실험자료/test-runner/python-deps"))
    try:
        import psutil
    finally:
        sys.path.pop(0)


def _check(ok, message):
    if not ok:
        raise ValueError(message)


def _plain(path, directory=None):
    """Check the actual absolute entry and all resolved ancestors, including Windows junctions."""
    info = path.lstat()
    is_dir = stat.S_ISDIR(info.st_mode)
    _check(path.is_absolute() and not stat.S_ISLNK(info.st_mode)
           and not getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
           and (is_dir or stat.S_ISREG(info.st_mode) and info.st_nlink == 1)
           and (directory is None or is_dir == directory)
           and path.resolve(strict=True) == path, f"Unsafe profile entry: {path}")
    return info


def _tree(root):
    """Never descend into a redirected directory. Save identities for the final unlink checks."""
    found = {}
    stack = [root]
    while stack:
        entry = stack.pop()
        info = _plain(entry)
        _check(entry == root or root in entry.parents, f"Outside temporary world: {entry}")
        key = entry.relative_to(root)
        if stat.S_ISDIR(info.st_mode):
            _check(not entry.is_mount(), f"Mounted directory: {entry}")
            stack.extend(entry.iterdir())
            found[key] = (info.st_dev, info.st_ino, info.st_mode)
        else:
            found[key] = (info.st_dev, info.st_ino, info.st_mode, info.st_size, info.st_mtime_ns)
    return found


def _check_source(path, manifest):
    instance, source = Path(manifest["source"]), Path(manifest["source_world"])
    _check(instance.is_absolute() and source.is_absolute() and source.parent == instance / "saves"
           and instance.resolve(strict=True) == instance and source.resolve(strict=True) == source
           and not path.is_relative_to(instance) and not instance.is_relative_to(path.parent),
           "Source and profile must be separate")
    for name, digest in manifest["source_world_metadata_sha256"].items():
        file = source / name
        _check(file.is_relative_to(source) and file.resolve(strict=True) == file
               and hashlib.sha256(file.read_bytes()).hexdigest() == digest, "Source metadata changed")


def _validate(path):
    _check(path.is_absolute() and path.parent == saved.WORK
           and path.parent.is_relative_to(saved.ROOT / "build")
           and re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}", path.name), "Unexpected trial path")
    for parent in (saved.ROOT / "build", saved.WORK, path, path / "saves", path / saved.WORLD):
        _plain(parent, True)
    outputs = {saved.ARCHIVE, saved.CHECKSUM, saved.RIVER_ARCHIVE, saved.RIVER_ARCHIVE + ".sha256"}
    for entry in path.iterdir():
        _check(entry.name.lower() not in outputs and not entry.name.lower().startswith("restart-"),
               f"Archive or restart already present: {entry}")
    for name in (*saved.RECORDS, "logs/launcher.log"):
        _plain(path / name, False)
    m, p = (saved.read(path / name) for name in ("input-manifest.json", "process.json"))
    launch = saved.read(path / "launch-result.json")
    _check(m["complete"] is True and m["streams_setup"]["kind"] == "new-world-pre218"
           and m["terrain_diffusion_artifact"]["kind"] == "installed"
           and p["restart"] is False and not any(p.get(k) for k in (
               "biome_review_plan", "fastnoise_biome_audit", "wetland_terrain_review",
               "streams_ground_marine_audit", "generation_trace_sites", "generation_trace_only")),
           "Not a one-shot pre218 trial")
    _check(psutil.Process().create_time() <= p["start_epoch"] <= time.time()
           and not psutil.pid_exists(p["pid"]), "Trial is stale or the game process is still running")
    _check(launch["passed"] is True and launch["exit_code"] == 0 and launch["timed_out"] is False
           and launch["thread_dump_requests"] == [] and launch["source_world_metadata_unchanged"] is True
           and launch["receipt"] == saved.read(path / "receipt.json"), "Unverified launch")
    _check(all((path / name).stat().st_mtime >= p["start_epoch"] - 1
               for name in ("process.json", "launch-result.json", "receipt.json")), "Stale records")
    _check(not any((path / "logs").glob("*restart*")), "Restart evidence")
    _check_source(path, m)
    reuse.validate_log(path, p)
    return m, p, launch["receipt"]


def _archives(path, summary):
    for name, info in ((saved.ARCHIVE, summary), (saved.RIVER_ARCHIVE, summary["networks"])):
        archive, checksum = path / name, path / (name + ".sha256")
        _plain(archive, False)
        _plain(checksum, False)
        _check(info["file"] == name and info["sha256"] == checksum.read_text(encoding="ascii").strip()
               == hashlib.sha256(archive.read_bytes()).hexdigest(), "Archive or checksum changed")


def _remove(world, original):
    _check(_tree(world) == original, "World changed before cleanup")
    for relative in sorted(original, key=lambda p: len(p.parts), reverse=True):
        entry = world / relative
        _check(entry == world or world in entry.parents, "Outside cleanup directory")
        info = _plain(entry)
        identity = (info.st_dev, info.st_ino, info.st_mode)
        if stat.S_ISDIR(info.st_mode):
            _check(identity == original[relative], f"Replaced directory: {entry}")
            entry.rmdir()
        else:
            _check((*identity, info.st_size, info.st_mtime_ns) == original[relative], f"Replaced file: {entry}")
            entry.unlink()


def finish(path):
    """Called under the runner lock after strict validation of a newly completed measurement."""
    path = Path(path)
    manifest, process, receipt = _validate(path)
    world = path / saved.WORLD
    inventory = _tree(world)
    records = saved.provenance(path)
    wetland = process["wetland_spatial_audit"]
    coords = [tuple(row["chunk"]) for phase in receipt["phases"] for row in phase["chunks"]]
    _check(coords and len(set(coords)) == len(coords), "Missing or duplicate chunk requests")

    summary = saved.export_saved(path, require_wetland=wetland)
    _check(summary["status"] == "verified" and summary["run"] == path.name and summary["chunks"] == len(coords),
           "Unexpected archive summary")
    _archives(path, summary)
    source = saved.SavedInputs(path)
    source.validate(coords, wetland)
    expected = {"level.dat": source.level, **source.evidence,
                **{saved.chunk_name(coord): source.chunk(coord) for coord in coords}}

    def readback():
        _archives(path, summary)
        _check(saved.provenance(path) == records, "Trial evidence changed")
        restored = saved.SavedInputs(path)
        restored.validate(coords, wetland)
        _check(restored.entries == expected and restored.networks == source.networks,
               "Archive differs from the measured world")

    # Keep the original intact and recoverable until archive-only loading succeeds.
    _check_source(path, manifest)
    _check(_tree(world) == inventory and saved.provenance(path) == records, "Trial changed during export")
    parked = world.with_name(".retiring-" + uuid.uuid4().hex)
    _check(not os.path.lexists(parked) and parked.parent == path / "saves", "Unsafe temporary destination")
    world.rename(parked)
    try:
        readback()
        _remove(parked, inventory)
    except BaseException:
        if not os.path.lexists(world) and os.path.lexists(parked):
            _plain(parked, True)
            parked.rename(world)
        raise
    readback()
    return dict(summary, world_removed=True)
