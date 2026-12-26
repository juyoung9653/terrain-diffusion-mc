"""Build the reviewed RPG add-on pair for a compatible TD JAR. Never installs anything.

Keep all tested native and Java implementations. Recompile only the five exact-file
checks from the local mob-optimization checkout and verify the resulting bytecode.
"""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from uuid import uuid4
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT.parent / "mob-optimization"
PRISM = Path(os.environ.get("APPDATA", ".")) / "PrismLauncher"
MODS = PRISM / "instances/1.21.1 neoforge rpg/minecraft/mods"
TD = "NeoForge-terrain-diffusion-mc-2.3.0-cuda+1.21.1.jar"
STREAMS = "StreamsReflowing-1.21.1-neoforge-3.0.0-pre218.jar"
TERRAIN = "rpg-terrain-0.1.0.jar"
LANE = "rpg-lane-0.1.0.jar"
PIN = {
    TD: "444882aa62db40735cd5a934d5fd654ea7c4d5fbddfcd48bc348958b41d0409d",
    STREAMS: "d021190b5fc6375aaf17f8b5270a62a70ef914dd0a8335b13719d597898b37db",
    TERRAIN: "ba4dc1ae7aa1848ceaffccf6e5287d48a438dbe723ee9fba9c332f23c18de9f0",
    LANE: "395639d874036e71262abb6cb8ab8d86eb6fdee621d18d8bb2304078062d6e82",
}
# Relative to PIN[TD], the reviewed differences are coastal habitat, banks,
# plant guards and client tints. Re-review the actual changes for any new build.
REVIEWED_CHANGES = {
    "6fdf5aeff99710df225e76b12727ee54f78324556d4c54b960d81b1583c65109",
}
GATES = {
    TERRAIN: {"dev/rpgterrain/TerrainGate": "modules/terrain-native"},
    LANE: {
        "dev/rpglane/LaneGate": "modules/terrain-lane",
        "dev/rpgprep/PrepGate": "modules/inference-prep",
        "dev/decoderstorage/StorageGate": "experiments/decoder-storage",
        "dev/rpgclimate/ClimateGate": "experiments/terrain-climate",
    },
}
PREFIX = "com.github.xandergos.terraindiffusionmc."
TARGETS = [
    PREFIX + suffix for suffix in (
        "pipeline.InferenceExecutor", "pipeline.InferenceExecutor$TrackedTask",
        "pipeline.LocalTerrainProvider", "pipeline.LocalTerrainProvider$CacheKey",
        "pipeline.MacroBiomeContext", "pipeline.WorldPipeline", "pipeline.EcologyDataCache",
        "pipeline.EcologyRustCodec", "pipeline.WetlandTerrain", "infinitetensor.InfiniteTensor",
        "infinitetensor.MemoryTileStore", "world.TerrainDiffusionDensityFunction")
] + ["net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator"]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def contents(path):
    with ZipFile(path) as jar:
        names = [item.filename for item in jar.infolist() if not item.is_dir()]
        if len(names) != len(set(names)):
            raise ValueError(f"Duplicate entries in {path}")
        return {name: hashlib.sha256(jar.read(name)).hexdigest() for name in names}


def review(old, new):
    before, after = contents(old), contents(new)
    if not before.keys() <= after.keys():
        raise ValueError("Missing TD entries")
    for name in TARGETS:
        if name.startswith(PREFIX):
            entry = name.replace(".", "/") + ".class"
            if before[entry] != after[entry]:
                raise ValueError("RPG target changed: " + name)
    changes = {n: after[n] for n in sorted(after) if before.get(n) != after[n]}
    key = hashlib.sha256("".join(f"{n}:{v}\n" for n, v in changes.items()).encode()).hexdigest()
    if key not in REVIEWED_CHANGES:
        raise ValueError(f"Review TD changes before building: {key} {list(changes)}")
    return changes


def module(source):
    spec = importlib.util.spec_from_file_location(source.stem, source)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def quote(value):
    return '"' + str(value).replace("\\", "/").replace('"', '\\"') + '"'


def compile_checks(inputs, output, name, expected, jdk, cp, scratch):
    # The second JAR's two checks of RPG Terrain bind to the first JAR's new hash.
    sources = []
    classes = scratch / name.removesuffix(".jar")
    classes.mkdir()
    for gate, project in GATES[name].items():
        source = PACK / project / "src/main/java" / (gate + ".java")
        text = source.read_text(encoding="utf8")
        for dep in expected:
            text = text.replace(PIN[dep], expected[dep])
        staged = classes / source.name
        staged.write_text(text, encoding="utf8")
        sources.append(staged)
    flags = classes / "javac.args"
    args = ["--release", "21", "-proc:none", "-encoding", "UTF-8", "-classpath", cp, "-d", classes, *sources]
    flags.write_text("\n".join(map(quote, args)), encoding="utf8")
    subprocess.run([jdk / "bin/javac.exe", "@" + str(flags)], cwd=scratch, timeout=60, check=True)
    checked = set()
    with ZipFile(inputs / name) as base, ZipFile(output / name, "w") as new:
        for entry in base.infolist():
            path = entry.filename
            data = base.read(entry)
            if path.removesuffix(".class") in GATES[name]:
                # Compare against the approved original class, including all control
                # flow, exception paths and disabled states, with only the new pins.
                wanted = data
                for dep in expected:
                    wanted = wanted.replace(PIN[dep].encode(), expected[dep].encode())
                data = (classes / path).read_bytes()
                if data != wanted or expected[TD].encode() not in data:
                    raise ValueError("Unreviewed gate bytecode: " + path)
                checked.add(path.removesuffix(".class"))
            new.writestr(entry, data)
    if checked != GATES[name].keys():
        raise ValueError("Incomplete gate set: " + name)
    return digest(output / name)


def check_links(output, td, jdk, cp, scratch):
    # The shared harness creates its working folder next to its source. Stage it
    # locally so this run does not write to the neighbouring checkout.
    for filename in ("OfflineMixins.java", "mixin_check.py"):
        shutil.copyfile(PACK / "tools/mixin-check" / filename, scratch / filename)
    neo = PRISM / "libraries/net/neoforged/neoforge/21.1.264/neoforge-21.1.264-universal.jar"
    extras = scratch / "mixinextras.jar"
    with ZipFile(neo) as jar:
        extras.write_bytes(jar.read("META-INF/jarjar/mixinextras-neoforge-0.5.5.jar"))
    addons = []
    for name in GATES:
        with ZipFile(output / name) as jar:
            addons.extend((output / name, n) for n in jar.namelist() if n.endswith(".mixins.json"))
    if len(addons) != 5:
        raise ValueError("Expected five RPG configurations")
    from types import SimpleNamespace
    builder = SimpleNamespace(argfile_quote=quote, classpath=lambda: os.pathsep.join([str(td), str(extras), cp]))
    module(scratch / "mixin_check.py").verify(
        builder=builder, jdk=jdk, addons=addons, targets=TARGETS,
        test=PACK / "modules/terrain-lane/src/test/LaneTest.java")


def check_storage(output, td, jdk, cp, scratch):
    # Check the actual decoder consumers, memory thresholds and disabled states,
    # then compare synthetic predictions using the production post-model loop.
    tests = PACK / "experiments/decoder-storage/test"
    terrain, lane = output / TERRAIN, output / LANE
    classpath = os.pathsep.join([str(scratch), str(lane), str(terrain), str(td), cp])
    flags = scratch / "storage.args"
    args = ["--release", "21", "-encoding", "UTF-8", "-proc:none", "-cp", classpath,
            "-d", scratch, tests / "Prepare.java", tests / "StorageCheck.java"]
    flags.write_text("\n".join(map(quote, args)), encoding="utf8")
    subprocess.run([jdk / "bin/javac.exe", "@" + str(flags)], cwd=scratch, check=True, timeout=60)
    java = [jdk / "bin/java.exe", "-ea", "-Xmx512m", "-cp", classpath]
    for main in (["dev.decoderstorage.Prepare", td, terrain, lane], ["dev.decoderstorage.StorageCheck"]):
        subprocess.run([*java, *main], cwd=scratch, check=True, timeout=60)


def build(td, jdk):
    td = td.resolve(strict=True)
    for name, sha in PIN.items():
        if digest(MODS / name) != sha:
            raise ValueError(f"Unexpected baseline: {name}")
    target = digest(td)
    changes = review(MODS / TD, td)
    destination = ROOT / "build/rpg-compat" / target[:12]
    destination.parent.mkdir(parents=True, exist_ok=True)
    cp = module(PACK / "build_inputs.py").game_classpath()
    with TemporaryDirectory(dir=destination.parent) as tmp:
        scratch = Path(tmp)
        output = scratch / "pair"
        output.mkdir()
        terrain = compile_checks(MODS, output, TERRAIN, {TD: target}, jdk, cp, scratch)
        lane = compile_checks(MODS, output, LANE, {TD: target, TERRAIN: terrain}, jdk, cp, scratch)
        check_links(output, td, jdk, cp, scratch)
        check_storage(output, td, jdk, cp, scratch)
        if digest(td) != target or any(digest(MODS / n) != sha for n, sha in PIN.items()):
            raise ValueError("Build input changed during verification")
        report = dict(status="passed", scope="offline-links-and-lane", baseline=PIN, td=target,
                      changes=changes, targets=TARGETS, outputs={TERRAIN: terrain, LANE: lane})
        (output / "compatibility.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
        if destination.exists():
            if contents_for_pair(destination) != contents_for_pair(output):
                raise ValueError("Conflicting earlier build at " + str(destination))
        else:
            # Renames out of a private Windows temporary folder preserve its
            # restrictive permissions. Copy to a regular sibling before publish.
            staging = destination.with_name(".staging-" + uuid4().hex)
            staging.mkdir()
            try:
                for name in (TERRAIN, LANE, "compatibility.json"):
                    shutil.copyfile(output / name, staging / name)
                if contents_for_pair(staging) != contents_for_pair(output):
                    raise ValueError("Published bytes differ from tested pair")
                staging.rename(destination)
            finally:
                if staging.exists():
                    for path in staging.iterdir():
                        path.unlink()
                    staging.rmdir()
    print("Verified", destination)


def contents_for_pair(directory):
    return {name: digest(directory / name) for name in (TERRAIN, LANE, "compatibility.json")}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--td", required=True, type=Path, help="TD mod JAR to check against the installed baseline")
    parser.add_argument("--jdk", type=Path, default=PRISM / "java/temurin-25.0.5.1+2")
    args = parser.parse_args()
    build(args.td, args.jdk.resolve())
