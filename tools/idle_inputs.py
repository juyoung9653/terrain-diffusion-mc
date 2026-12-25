"""Retire only model files already recoverable from a verified shared object.

Called under the suite lock. Prepared jobs are selected explicitly, never swept.
"""
from __future__ import annotations

import os
import stat
from pathlib import Path

import probe_storage as ps
import runtime_inputs as rt


def layout(root: Path, run: Path):
    """Return the kind and manifest for a single recognized model input directory."""
    ps._regular(run, root)
    parts = run.relative_to(root).parts
    if len(parts) == 5 and parts[0] == ".tmp" and parts[2] == "build" and parts[3] in ps.FAMILIES:
        checkout = ps._regular(run.parents[2], root)
        if ps._regular(checkout / "settings.gradle", root).is_file():
            return "server", "input-manifest.json"
    if len(parts) == 3 and parts[0] == "build":
        if parts[1] in ps.FAMILIES:
            return "server", "input-manifest.json"
        if parts[1].startswith("research-") and parts[2] == "pipeline-snapshot":
            return "snapshot", "preparation.json"
    if len(parts) >= 3 and parts[:2] == ("build", "inference-bench"):
        return "capture", "capture-preparation.json"
    if len(parts) >= 3 and parts[0] == "build" and parts[1].startswith("research-"):
        return "measurement", "provenance.json"
    raise ValueError("unsupported idle fixture")


def _declared(run, kind, manifest, *, failed_only):
    if kind == "server":
        if os.path.lexists(run / ps.PROBE_RECEIPT):
            rt.terminal_inputs(run, manifest, ps.PROBE_RECEIPT)
            evidence = ps._read(run / ps.PROBE_RECEIPT)
            if evidence.get("success") is not False:
                raise ValueError("successful runs are handled by suite retention")
            receipt = evidence.get("receipt")
            if evidence.get("receiptSha256"):
                if not receipt or Path(receipt).is_absolute():
                    raise ValueError("invalid diagnostic receipt")
                if ps.sha256(ps._regular(run / receipt, run)) != evidence["receiptSha256"]:
                    raise ValueError("changed diagnostic receipt")
        elif failed_only or any(os.path.lexists(run / name) for name in (
                "launcher-output.txt", "logs", "runtime-preflight.json", ps.MANAGED)):
            raise ValueError("no confirmed server exit")
        hashes = rt.normalized_hashes(manifest.get("sha256", {}))
        for name, asset in manifest.get("modelAssets", {}).items():
            key = "terrain-diffusion-models/" + name
            if key in hashes and hashes[key] != asset["sha256"]:
                raise ValueError("conflicting prepared model hashes")
            hashes[key] = asset["sha256"]
        return hashes
    if failed_only:
        raise ValueError("expected a failed server run")
    if any(os.path.lexists(run / name) for name in (
            "manifest.json", "capture-run-receipt.json", "capture-stdout.log", "status.json")):
        raise ValueError("expected an unused preparation")
    if kind == "capture":
        if manifest.get("kind") != "decoder_input_capture_preparation":
            raise ValueError("invalid capture preparation")
        return {"models/" + name: key for name, key in manifest["models"].items()}
    if kind == "measurement":
        result = ps._read(run / "measurement.json")
        if (result.get("success") is not True
                or result.get("provenanceSha256") != ps.sha256(run / "provenance.json")
                or result.get("samplesSha256") != ps.sha256(ps._regular(run / "samples.csv", run))):
            raise ValueError("research measurement does not match its inputs")
        return {"models/" + name: key for name, key in manifest["archiveModelFiles"].items()}
    if not manifest.get("src") or not manifest.get("release"):
        raise ValueError("invalid pipeline preparation")
    return {}


def archive(root: Path, run: Path, *, failed_only=False):
    """Reclaim byte-identical duplicates. Never promote a failed run to a successful one."""
    root = ps._root(root)
    kind, manifest_name = layout(root, run)
    if (os.path.lexists(run / ps.PIN) or os.path.lexists(run / ps.GUARD)
            or rt.historical_source(root, run)):
        return {"status": "protected"}
    if run.relative_to(root).parts[0] == ".tmp" and rt.historical_source(run.parents[2], run):
        return {"status": "protected"}
    manifest = run / manifest_name
    original = ps.sha256(ps._regular(manifest, root))
    declared = _declared(run, kind, ps._read(manifest), failed_only=failed_only)
    folder = "terrain-diffusion-models" if kind == "server" else "models"
    files = [folder + "/" + name for name in ps.MODELS]
    cache = ps._regular(run / folder / "onnx-cache", root)
    if cache.is_dir():
        files.extend(ps._rel(run, p) for p in sorted(cache.iterdir()) if rt.CACHE.fullmatch(p.name))

    rows = []
    for name in files:
        path = ps._regular(run / name, root)
        if not path.is_file():
            continue
        s = rt.independent(path)
        if not s.st_size or getattr(s, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_READONLY:
            continue
        key = ps.sha256(path)
        expected = declared.get(name)
        if isinstance(expected, dict):
            expected = expected["sha256"]
        if expected is not None and expected != key:
            raise ValueError("changed prepared input: " + name)
        is_model = rt.category(name) == "model"
        if is_model and kind != "snapshot" and name not in declared:
            continue
        pools = ("models",) if is_model else ("chunk-profile-onnx-cache", rt.STORE)
        for pool in pools:
            row = dict(path=name, sha256=key, bytes=s.st_size, mtime_ns=s.st_mtime_ns, pool=pool)
            obj = rt.object_path(root, row)
            if os.path.lexists(obj):
                rt.confirm(obj, row)
                rows.append(row)
                break

    if not rows:
        return {"status": "no-duplicates"}
    if (os.path.lexists(run / ps.PIN) or os.path.lexists(run / ps.GUARD)
            or ps.sha256(manifest) != original):
        raise ValueError("fixture protection or preparation changed")
    return rt.write_archive(root, run, rows, 0, rt.KIND, idle_manifest=manifest_name,
                            idle_manifest_sha256=original)
