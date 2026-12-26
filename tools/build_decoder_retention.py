"""Rebuild the reviewed decoder retention trial for the exact 2k RPG/TD pair."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from uuid import uuid4
from zipfile import ZipFile

if __package__:
    from . import build_rpg_compat as compat
else:
    import build_rpg_compat as compat


CANDIDATE = {
    compat.TD: "f2134d7be6521ef36b5ba585eb2a16dad04a861daff694467863dd23a22d8dd9",
    compat.TERRAIN: "2ce07f3f6e30749698afdd2e7339639ee6eefbcafaa11e5dc30e7f112ac59112",
    compat.LANE: "10a3dd631dee83c315279e0e0e3736b8102e04c71ae63378f486361a0567c4e7",
}
KEY = CANDIDATE[compat.TD][:12]
JAR_NAME = "decoder-retention-0.1.0.jar"
RETENTION_DIR = compat.PACK / "experiments/decoder-retention"
TEMPLATE = RETENTION_DIR / "build" / JAR_NAME
TEMPLATE_SHA256 = "6fd9ff4aef4025d84b9a8245d67b268917cabe05fa2474a053a44eacbbe7a359"
GATE = "dev/decoderretention/RetentionGate.class"
GATE_SOURCE = "experiments/decoder-retention/src/main/java/dev/decoderretention/RetentionGate.java"
CONFIG = "decoder_retention.mixins.json"
DESTINATION = compat.ROOT / "build/decoder-retention" / KEY
PAIR = compat.ROOT / "build/rpg-compat" / KEY
DEFAULT_TD = compat.ROOT / "neoforge/build/libs" / compat.TD
NEO = compat.PRISM / "libraries/net/neoforged/neoforge/21.1.264/neoforge-21.1.264-universal.jar"
TARGETS = [
    compat.PREFIX + "infinitetensor.MemoryTileStore",
    compat.PREFIX + "infinitetensor.InfiniteTensor",
    "dev.rpgterrain.DecoderCacheBudget",
]
HARNESS = {
    "build_inputs.py": "19437617d9ce31b11bf2820c3fdcfaf5c2d3766fe53091bb0e2d4311e0f33d0c",
    "build-inputs.json": "ebf315b89b9659125b3ff2f60977e2b4ef9c606c7bc31879d3125b486f0d46d3",
    GATE_SOURCE: "642caa0f72afd73a9f069cb596d5606b545a2caa8a9ac69f76af83722b180799",
    "tools/mixin-check/mixin_check.py": "7c2766479a73a266d25aba8d897661d4e4bd8d57ebff1899a32bdbad6ab4996c",
    "tools/mixin-check/OfflineMixins.java": "ed1b17bf989e0ae3fa98cec1fbdd8b6dcad41dec0ccec37460db5aa3dafb425d",
    "experiments/decoder-retention/test/WovenCheck.java":
        "ed554f4244067a96ba3f3c68de00306da5b15dd40f743dba3d5926263439febf",
}


def verify_digest(path: Path, expected: str) -> None:
    if compat.digest(path) != expected:
        raise ValueError(f"Input SHA-256 differs from the reviewed version: {path}")


def verify_changed_entries(original: Path, candidate: Path, allowed: set[str]) -> None:
    before, after = compat.contents(original), compat.contents(candidate)
    if before.keys() != after.keys():
        raise ValueError(f"Archive entries changed unexpectedly: {candidate}")
    changed = {name for name, old_sha in before.items() if after[name] != old_sha}
    if changed != allowed:
        raise ValueError(f"Unreviewed payload changes in {candidate}: {sorted(changed ^ allowed)}")


def verify_inputs(td: Path, pair: Path, installed: Path) -> None:
    for filename, expected in compat.PIN.items():
        verify_digest(installed / filename, expected)
    for filename, expected in CANDIDATE.items():
        verify_digest(td if filename == compat.TD else pair / filename, expected)
    verify_digest(TEMPLATE, TEMPLATE_SHA256)
    for filename, expected in HARNESS.items():
        verify_digest(compat.PACK / filename, expected)

    report = json.loads((pair / "compatibility.json").read_text(encoding="utf-8"))
    if (report.get("status") != "passed" or report.get("scope") != "offline-links-and-lane"
            or report.get("baseline") != compat.PIN or report.get("td") != CANDIDATE[compat.TD]
            or report.get("outputs") != {name: CANDIDATE[name] for name in (compat.TERRAIN, compat.LANE)}):
        raise ValueError("Missing a matching offline RPG compatibility receipt")

    td_prefix = compat.PREFIX.replace(".", "/")
    with ZipFile(installed / compat.TD) as original, ZipFile(td) as candidate:
        for suffix in ("infinitetensor/InfiniteTensor", "infinitetensor/MemoryTileStore",
                       "infinitetensor/FloatTensor", "pipeline/WorldPipeline",
                       "pipeline/LocalTerrainProvider"):
            entry = td_prefix + suffix + ".class"
            if original.read(entry) != candidate.read(entry):
                raise ValueError(f"Retention or decoder storage target changed: {entry}")
    for name in (compat.TERRAIN, compat.LANE):
        verify_changed_entries(installed / name, pair / name,
                               {gate + ".class" for gate in compat.GATES[name]})


def rebind_gate(data: bytes, old_pins: dict[str, str], new_pins: dict[str, str]) -> bytes:
    if not data.startswith(b"\xca\xfe\xba\xbe") or old_pins.keys() != new_pins.keys():
        raise ValueError("Invalid retention gate or pin set")
    updated = data
    for name, old in old_pins.items():
        new = new_pins[name]
        if len(old) != 64 or len(new) != 64 or old == new:
            raise ValueError(f"Invalid SHA-256 replacement for {name}")
        old_token, new_token = (b"\x01\x00\x40" + value.encode("ascii") for value in (old, new))
        if updated.count(old_token) != 1 or new_token in updated:
            raise ValueError(f"Expected one original constant-pool entry for {name}")
        updated = updated.replace(old_token, new_token)
    return updated


def compile_gate(jdk: Path, libraries: str, scratch: Path,
                 old_pins: dict[str, str], new_pins: dict[str, str]) -> bytes:
    source = (compat.PACK / GATE_SOURCE).read_text(encoding="utf-8")
    for name, old in old_pins.items():
        if source.count(old) != 1 or new_pins[name] in source:
            raise ValueError(f"Expected one original source pin for {name}")
        source = source.replace(old, new_pins[name])
    staged = scratch / "RetentionGate.java"
    staged.write_text(source, encoding="utf-8")
    flags = scratch / "compile-gate.args"
    args = ["--release", "21", "-encoding", "UTF-8", "-proc:none", "-cp", libraries, "-d", scratch, staged]
    flags.write_text("\n".join(map(compat.quote, args)), encoding="utf-8")
    subprocess.run([jdk / "bin/javac.exe", "@" + str(flags)], cwd=scratch, check=True, timeout=60)
    return (scratch / GATE).read_bytes()


def write_trial(template: Path, candidate: Path, gate: bytes,
                old_pins: dict[str, str], new_pins: dict[str, str]) -> None:
    with ZipFile(template) as original:
        if original.namelist().count(GATE) != 1:
            raise ValueError("Expected one compiled retention gate")
        if gate != rebind_gate(original.read(GATE), old_pins, new_pins):
            raise ValueError("Compiled gate differs beyond the three reviewed hash updates")
        with ZipFile(candidate, "x") as output:
            for entry in original.infolist():
                output.writestr(entry, gate if entry.filename == GATE else original.read(entry))
    verify_changed_entries(template, candidate, {GATE})


def check_woven_trial(candidate: Path, td: Path, pair: Path, jdk: Path,
                      libraries: str, scratch: Path) -> None:
    for filename in ("OfflineMixins.java", "mixin_check.py"):
        shutil.copyfile(compat.PACK / "tools/mixin-check" / filename, scratch / filename)
    extras = scratch / "mixinextras.jar"
    with ZipFile(NEO) as jar:
        extras.write_bytes(jar.read("META-INF/jarjar/mixinextras-neoforge-0.5.5.jar"))

    # This offline loader explicitly selects mixins and validates the runtime gate separately.
    # Keep the exact project checks for the budget hook, packed windows, and retention order.
    config = "rpgterrain.mixins.json"
    budget_jar = scratch / "rpg-budget-config.jar"
    with ZipFile(pair / compat.TERRAIN) as original, ZipFile(budget_jar, "x") as output:
        mixins = json.loads(original.read(config))
        if "DecoderCacheMixin" not in mixins["mixins"]:
            raise ValueError("Missing RPG Terrain decoder budget hook")
        mixins["mixins"] = ["DecoderCacheMixin"]
        output.writestr(config, json.dumps(mixins))

    classpath = os.pathsep.join(map(str, (td, pair / compat.TERRAIN, pair / compat.LANE, extras, libraries)))
    builder = SimpleNamespace(argfile_quote=compat.quote, classpath=lambda: classpath)
    compat.module(scratch / "mixin_check.py").verify(
        builder=builder, jdk=jdk,
        addons=[(budget_jar, config), (pair / compat.LANE, "decoder_storage.mixins.json"), (candidate, CONFIG)],
        targets=TARGETS, test=RETENTION_DIR / "test/WovenCheck.java",
    )


def publish_trial(candidate: Path, report: dict) -> None:
    if DESTINATION.exists():
        existing = json.loads((DESTINATION / "validation.json").read_text(encoding="utf-8"))
        if existing != report or compat.digest(DESTINATION / JAR_NAME) != report["artifact_sha256"]:
            raise ValueError(f"Conflicting earlier build at {DESTINATION}")
        return
    staging = DESTINATION.with_name(".staging-" + uuid4().hex)
    staging.mkdir()
    try:
        shutil.copyfile(candidate, staging / JAR_NAME)
        verify_digest(staging / JAR_NAME, report["artifact_sha256"])
        (staging / "validation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        staging.rename(DESTINATION)
    finally:
        if staging.exists():
            for path in staging.iterdir():
                path.unlink()
            staging.rmdir()


def build(td: Path, pair: Path, jdk: Path) -> None:
    verify_inputs(td, pair, compat.MODS)
    libraries = compat.module(compat.PACK / "build_inputs.py").game_classpath()
    old_pins = {name: compat.PIN[name] for name in CANDIDATE}
    DESTINATION.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="retention-build-", dir=DESTINATION.parent) as directory:
        scratch = Path(directory)
        candidate = scratch / JAR_NAME
        gate = compile_gate(jdk, libraries, scratch, old_pins, CANDIDATE)
        write_trial(TEMPLATE, candidate, gate, old_pins, CANDIDATE)
        artifact = compat.digest(candidate)
        check_woven_trial(candidate, td, pair, jdk, libraries, scratch)
        verify_digest(candidate, artifact)
        verify_inputs(td, pair, compat.MODS)
        publish_trial(candidate, {
            "status": "passed",
            "scope": "offline-woven-check",
            "artifact_sha256": artifact,
            "template_sha256": TEMPLATE_SHA256,
            "runtime_pins": CANDIDATE,
            "installed_baseline_pins": compat.PIN,
            "harness_pins": HARNESS,
            "changed_jar_entries": [GATE],
        })
    print("Verified", DESTINATION / JAR_NAME)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--td", type=Path, default=DEFAULT_TD, help="exact TD candidate JAR")
    parser.add_argument("--pair", type=Path, default=PAIR, help="reviewed RPG compatibility directory")
    parser.add_argument("--jdk", type=Path, default=compat.PRISM / "java/java-runtime-delta")
    parser.add_argument("--check-only", action="store_true", help="read-only SHA and payload checks, without Java")
    args = parser.parse_args()
    td, pair = args.td.resolve(), args.pair.resolve()
    if args.check_only:
        verify_inputs(td, pair, compat.MODS)
        print("Verified installed and candidate inputs", KEY)
    else:
        build(td, pair, args.jdk.resolve())


if __name__ == "__main__":
    main()
