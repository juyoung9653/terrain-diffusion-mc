"""Check Streams identity and request a new river audit only for changed inputs."""
from __future__ import annotations

import json
from pathlib import Path

from build_evidence import sha256


def diagnostic_inputs(root: Path) -> tuple[Path, ...]:
    return (
        root / "tools/streams_probe/java",
        root / "tools/streams_probe/resources",
        root / "tools/streams_probe/probe.init.gradle",
        root / "tools/probe_suite.py",
        root / "tools/build_evidence.py",
        *sorted((root / "tools/streams_probe").glob("*.py")),
    )


def require_streams_coverage(entries: list[dict], *, root: Path,
                             installed_mods: Path | None = None) -> None:
    from streams_probe.compat_preflight import STREAMS_300, STREAMS_300_SHA256, find_streams_jar

    # Legacy versions keep their existing validation routes; future versions
    # need an explicit policy instead of silently inheriting a previous port.
    supported = {"2.13.1", "2.13.5", "2.13.8", "2.15.2", "2.16.2", "2.17.1", "2.17.3", STREAMS_300}
    required: set[str] = set()
    candidates = []
    for entry in entries:
        fixture = Path(entry["path"]).parent
        selected = find_streams_jar(fixture / "mods")
        manifest_path = fixture / "input-manifest.json"
        manifest = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.is_file() else {}
        declared = manifest.get("streamsVersion")
        manifest_streams = any("streamsreflowing" in str(name).lower()
                               for name in manifest.get("sha256", {}))
        manifest_streams |= any("streamsreflowing" in str(record.get("file", "")).lower()
                                for record in manifest.get("mods", []) if isinstance(record, dict))
        if (declared or manifest_streams) and not selected:
            raise ValueError(f"Streams validation fixture JAR missing: {fixture}")
        if not selected:
            continue
        jar, version = selected
        if declared and declared != version:
            raise ValueError(f"Streams fixture metadata/version mismatch: {fixture}")
        if version not in supported:
            raise ValueError(f"Streams release policy not audited for {version}")
        if version in {"2.17.3", STREAMS_300}:
            digest = sha256(jar)
            if version == STREAMS_300 and digest != STREAMS_300_SHA256:
                raise ValueError("Streams 3 JAR differs from the reviewed distribution")
            # Bind to prepared bytes, not just whichever JAR is there today.
            records = manifest.get("mods", [])
            hashed = manifest.get("sha256", {})
            expected = next((row.get("sha256") for row in records
                             if isinstance(row, dict) and row.get("file") == jar.name), None)
            expected = expected or hashed.get("mods/" + jar.name)
            if expected != digest:
                raise ValueError(f"Streams JAR differs from prepared inputs: {jar}")
            required.add(digest)
            candidates.append((digest, entry))
    if installed_mods is not None:
        selected = find_streams_jar(installed_mods)
        if selected:
            jar, version = selected
            if version not in supported:
                raise ValueError(f"Streams installation version not audited: {version}")
            if version in {"2.17.3", STREAMS_300}:
                destination = sha256(jar)
                if version == STREAMS_300 and destination != STREAMS_300_SHA256:
                    raise ValueError("Installed Streams 3 differs from the reviewed distribution")
                if required and destination not in required:
                    raise ValueError("Installed Streams differs from the selected Streams JAR")
                required.add(destination)
    if not required:
        return

    from river_baseline import matches, remember

    covered = set()
    for digest, entry in candidates:
        if digest == STREAMS_300_SHA256:
            from streams_probe.run_suite import native_streams_receipt
            row = entry["result"]
            args = row.get("command", [])
            if "-PtdProbe.nativeStreamsAudit=true" not in args:
                continue
            counts = [arg.split("=", 1)[1] for arg in args if arg.startswith("-PtdProbe.maxChunks=")]
            inputs = {p.relative_to(root).as_posix() for p in diagnostic_inputs(root)}
            receipt = Path(entry["path"]).parent / row["receipt"]
            if ("-PtdProbe.settleWater=true" not in args or not row.get("diagnosticInputsSha256")
                    or not inputs.issubset(row.get("diagnosticInputs", []))
                    or len(counts) != 1 or not 1 <= int(counts[0]) <= 16
                    or native_streams_receipt(receipt, count=int(counts[0])) != "success"):
                raise ValueError("Streams 3 requires settled native channel evidence with frozen diagnostic inputs")
            covered.add(digest)
            continue
        if "-PtdProbe.riverRegressionAudit=true" not in entry["result"].get("command", []):
            continue
        # An explicitly supplied failed audit must never be masked by an earlier pass.
        remember(root, Path(entry["path"]), digest)
        covered.add(digest)
    if STREAMS_300_SHA256 in required - covered:
        raise ValueError("Streams 3 requires --native-streams-audit --settle-water evidence")
    if any(not matches(root, digest) for digest in required - covered):
        raise ValueError("Streams 2.17.3 release with changed or unknown river inputs "
                         "requires --river-regression-audit --settle-water "
                         "evidence with frozen diagnostic inputs and the selected Streams JAR")
