"""Remember the river inputs of a successful, source-bound Streams audit.

The original probe receipt remains the evidence. An index entry is never
submitted as a validation of a later build.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import tempfile

from build_evidence import read_validation, sha256, source_fingerprint
from river_impact import river_inputs


def _index(root: Path, streams: str) -> Path:
    return root / "build/river-baselines" / (streams + ".json")


def _inputs_digest(root: Path) -> str:
    inputs = river_inputs(root)
    return hashlib.sha256(json.dumps(inputs, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def _passed(proof: Path, row: dict, streams: str) -> bool:
    from streams_probe.run_suite import native_water_settlement_receipt, river_regression_receipt

    args = row["command"]
    chunks = [arg.split("=", 1)[1] for arg in args if arg.startswith("-PtdProbe.chunks=")]
    if (len(chunks) != 1 or "-PtdProbe.riverRegressionAudit=true" not in args
            or "-PtdProbe.settleWater=true" not in args or not row.get("diagnosticInputsSha256")
            or not row.get("diagnosticInputs")):
        return False
    fixture = proof.parent
    manifest = fixture / "input-manifest.json"
    receipt = (fixture / row["receipt"]).resolve()
    if (not receipt.is_relative_to(fixture) or sha256(receipt) != row["receiptSha256"]
            or sha256(manifest) != row["inputManifestSha256"]):
        return False
    inputs = json.loads(manifest.read_bytes())
    hashes = set(inputs.get("sha256", {}).values())
    hashes.update(mod.get("sha256") for mod in inputs.get("mods", []))
    expected = set(chunks[0].split(";"))
    return (streams in hashes
            and native_water_settlement_receipt(receipt, expected=expected) == "success"
            and river_regression_receipt(receipt, expected=expected) == "success")


def remember(root: Path, proof: Path, streams: str) -> None:
    """Only register a real audit of the current tree with its original frozen inputs."""
    from streams_probe.compat_preflight import find_streams_jar
    from streams_probe.release_checks import diagnostic_inputs

    proof = proof.resolve()
    source = source_fingerprint(root)
    entry = read_validation(proof, source, root)
    required = {p.relative_to(root).as_posix() for p in diagnostic_inputs(root)}
    selected = find_streams_jar(proof.parent / "mods")
    if (not selected or selected[1] != "2.17.3" or sha256(selected[0]) != streams
            or not required.issubset(entry["result"].get("diagnosticInputs", []))
            or not _passed(proof, entry["result"], streams)):
        raise ValueError("River baseline requires --river-regression-audit --settle-water "
                         "with frozen diagnostic inputs and the selected Streams JAR")
    record = dict(schema=1, streams=streams, riverInputs=_inputs_digest(root),
                  sourceFingerprint=source, proof=str(proof), proofSha256=entry["sha256"])
    if source_fingerprint(root) != source:
        raise ValueError("Production inputs changed while recording river baseline")
    _save(_index(root, streams), record)


def _save(target: Path, record: dict) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(record, indent=2).encode()
    if target.is_file() and target.read_bytes() == payload:
        return
    with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as temp:
        temp.write(payload)
    try:
        os.replace(temp.name, target)
    finally:
        Path(temp.name).unlink(missing_ok=True)


def matches(root: Path, streams: str) -> bool:
    """Reject missing, stale or corrupt references even if the input digest matches."""
    try:
        target = _index(root, streams)
        record = json.loads(target.read_bytes())
        if record["schema"] != 1 or record["streams"] != streams:
            return False
        current = _inputs_digest(root)
        # If file selection itself changed, only the exact audited production
        # tree can supply a new projection of the original, verified inputs.
        refresh = record["riverInputs"] != current
        if refresh and record["sourceFingerprint"] != source_fingerprint(root):
            return False
        proof = Path(record["proof"])
        if sha256(proof) != record["proofSha256"]:
            return False
        row = json.loads(proof.read_bytes())
        if (row["sourceFingerprint"] != record["sourceFingerprint"]
                or row["kind"] != "probe-validation" or row["success"] is not True
                or row["processExit"] != 0 or row["probeStatus"] != "success"
                or not _passed(proof, row, streams)):
            return False
        if refresh:
            record["riverInputs"] = current
            _save(target, record)
        return True
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return False
