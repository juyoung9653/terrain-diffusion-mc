"""Validate a Voxy replacement against a private copy of the installed RPG client."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[4]
BASE = ROOT / "compat/supplementaries-async-maps/integration/run.py"
spec = importlib.util.spec_from_file_location("integrated_fixture", BASE)
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
GAME, launch, sha = base.GAME, base.launch, base.sha
require, write = base.require, base.write
VOXY = "voxy-0.2.12-alpha.jar"
PROBE = "td-slab-test.jar"
SCHEMA = "voxy-slab-1"
EXPECTED_MODELS = {
    "Block{minecraft:grass_block}[snowy=false]": "41070707070707",
    "Block{terrain_slabs:grass_slab}[generated=true,snowy=false,type=bottom,waterlogged=false]": "1040404040a07",
    "Block{terrain_slabs:dirt_slab}[generated=true,type=top,waterlogged=false]": "4040404070a",
}


def build_probe(target, candidate):
    cp = launch.compile_classpath(launch.DEFAULT_LIBRARIES) + os.pathsep + str(candidate)
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as scratch:
        subprocess.run([base.JAVAC, "--release", "21", "-proc:none", "-encoding", "UTF-8", "-classpath", cp,
                        "-d", scratch, HERE / "SlabRuntimeProbe.java", HERE / "BiomeTintProbe.java"], check=True)
        with ZipFile(target, "x") as z:
            for path in Path(scratch).rglob("*.class"):
                z.write(path, path.relative_to(scratch).as_posix())
            z.writestr("META-INF/neoforge.mods.toml", '''modLoader="javafml"
loaderVersion="[4,)"
license="All Rights Reserved"
[[mods]]
modId="td_slab_test"
version="1.0.0"
displayName="Isolated Voxy slab test"
''')


def sources():
    return {p.name: sha(p) for p in [*HERE.glob("*.java"), Path(__file__)]}


def prepare(args, run):
    src = GAME / "saves" / args.world
    require(src.resolve().parent == (GAME / "saves").resolve() and src.name == args.world
            and not base.is_link(src) and (src / "level.dat").is_file(), "Invalid source save")
    installed = base.mod_hashes(GAME)
    require(PROBE not in installed and VOXY in installed and installed[VOXY] != sha(args.jar),
            "Expected unmodified Voxy and an uninstalled candidate")
    require(not run.exists(), "Use a fresh test directory")
    print("Staging the Voxy candidate and the installed modpack", flush=True)
    with tempfile.TemporaryDirectory(dir=ROOT / "build", prefix="slab-source-") as folder:
        tmp = Path(folder)
        for name in base.prepare_fixture.DIRECTORIES:
            (tmp / name).mkdir()
            if name == "mods":
                for filename in installed:
                    source = args.jar if filename == VOXY else GAME / "mods" / filename
                    shutil.copy2(source, tmp / "mods" / filename)
            elif (GAME / name).is_dir():
                base.copy_tree(GAME / name, tmp / name)
        build_probe(tmp / "mods" / PROBE, args.jar)
        for name in base.prepare_fixture.METADATA:
            if (src / name).is_file():
                path = tmp / "world" / name
                path.parent.mkdir(exist_ok=True, parents=True)
                shutil.copy2(src / name, path)
        for name in ("datapacks", "streamsreflowing"):
            if (src / name).is_dir():
                base.copy_tree(src / name, tmp / "world" / name)
        (tmp / "server.properties").write_text("level-name=world\n")
        (tmp / "eula.txt").write_text("eula=false\n")
        base.prepare_fixture.prepare(tmp, run)

    manifest = run / "input-manifest.json"
    files = json.loads(manifest.read_bytes())["sha256"]
    expected = installed | {VOXY: sha(args.jar), PROBE: sha(run / "mods" / PROBE)}
    require({k[5:]: v for k, v in files.items() if k.startswith("mods/")} == expected, "Unexpected staged JARs")
    dest = run / "saves/TD-Slab-Test"
    dest.parent.mkdir()
    require((run / "world").resolve().parent == run and dest.resolve().is_relative_to(run), "Invalid copied world")
    (run / "world").rename(dest)
    world = base.copy_tree(src, dest, skip_locks=True)
    require(all(any(p.startswith(d + "/") for p in world) for d in ("region", "cubes", "voxy")),
            "Saved columns, cubes and Voxy data required")
    shutil.copy2(GAME / "options.txt", run / "options.txt")
    skip = "resource_explorer" if "resource_explorer" not in launch.selected_packs(run) else None
    inputs = dict(mode="copied saved world, including pending cube writes and Voxy cache", world=world,
                  mods=installed, runtimeMods=expected, manifestSha256=sha(manifest), loader=launch.NEO,
                  optionsSha256=sha(run / "options.txt"), excludedInactiveResourcePack=skip, probeSources=sources())
    for name in ("resourcepacks", "shaderpacks", "globalresources", "datapacks", "moonlight-global-datapacks",
                 "villagerpacks", "purescale_natives"):
        if (GAME / name).is_dir():
            inputs[name] = base.copy_tree(GAME / name, run / name, skip_pack=skip if name == "resourcepacks" else None)
    write(run / "slab-test-inputs.json", inputs)
    print(f"Verified {len(installed)} installed mods, {len(world)} copied save inputs", flush=True)
    return inputs


def command(run):
    cfg = dict(line.split("=", 1) for line in (GAME.parent / "instance.cfg").read_text(encoding="utf-8").splitlines()
               if "=" in line)
    flags = cfg["JvmArgs"]
    suffix = ' -Dtd.rivers.surface=true"'
    collector, props = base._instance_java_settings(flags.removesuffix(suffix) + '"' if flags.endswith(suffix) else flags)
    if flags.endswith(suffix):
        props.append("td.rivers.surface=true")
    runtime = argparse.Namespace(libraries=launch.DEFAULT_LIBRARIES, assets=launch.DEFAULT_ASSETS,
                                 java=base.JAVA, heap_min_mib=int(cfg["MinMemAlloc"]), heap_max_mib=int(cfg["MaxMemAlloc"]),
                                 collector=collector, width=2560, height=1440, timeout=900,
                                 property=[*props, f"td.slabProbe.dir={run}"])
    _, natives, _ = launch.production_libraries(runtime.libraries)
    launch.extract_natives(natives, run / "natives")
    return launch.make_command(runtime, run, run / "natives")


def expected_faces():
    # Geometric coverage of each source face. Inner slab surfaces are offset by half a block.
    return "".join("111" if visible else "000" for src in (1, 2, 3) for face in range(6)
                   for dst in range(4 if src == 1 else 2)
                   for visible in [dst == 0 or (src == 1 and dst == 2 and face != 1)
                                   or (src == 1 and dst == 3 and face != 0)
                                   or (src == 2 and face == 1) or (src == 3 and face == 0)])


def tint_counts(obj):
    materials = {"grass_block", "grass_slab", "leaves", "water"}
    palettes, world, mips, quads = [], [], [], []
    for name in ("shore", "grass", "snow"):
        site = obj[name]
        tint = site["biomeTint"]
        require(site["renderer"] is True and site["clientTicks"] >= 400 and tint["status"] == "sampled"
                and tint["paletteSamples"] and tint["worldSamples"], f"No fresh tint observations at {name}")
        palettes.extend(tint["paletteSamples"])
        for row in tint["worldSamples"]:
            if type(row.get("biomeMatches")) is bool and type(row.get("blockMatches")) is bool:
                world.append(row)
            require([m["lod"] for m in row["mips"]] == [1, 2, 3, 4], "Incomplete LOD sample")
            mips.extend(m for m in row["mips"] if type(m.get("childBlockAndBiomeMatch")) is bool)
        if name != "shore":
            cases = site["syntheticBiomeQuads"]
            require(len(cases) == 2 and all(0 < q["inputId"] < 512 for q in cases), "Missing nonzero biome cases")
            quads.extend(cases)
    palette = [p for p in palettes if p.get("baked") is True and type(p.get("rgbMatches")) is bool]
    require(all(len({p["biome"] for p in palette if p["material"] == material}) >= 2 for material in materials),
            "Missing material or second palette biome")
    require(world and mips, "No live voxel or parent-child comparisons")
    return dict(worldCount=len(world), worldBiomes=sorted({r["clientBiome"] for r in world}),
                worldMaterials=sorted({r["material"] for r in world}),
                worldBiomeDifferences=sum(not r["biomeMatches"] for r in world),
                worldBlockDifferences=sum(not r["blockMatches"] for r in world),
                paletteCount=len(palette), paletteDifferences=sum(not p["rgbMatches"] for p in palette),
                mipCount=len(mips), mipDifferences=sum(not m["childBlockAndBiomeMatch"] for m in mips),
                syntheticCount=len(quads), syntheticDifferences=sum(q["inputId"] != q["quadId"] for q in quads))


def validate(run, ev):
    receipt = run / "slab-receipt.json"
    log = run / "launcher-output.txt"
    require(ev["exitCode"] == 0 and receipt.is_file() and receipt.stat().st_mtime_ns >= ev["startedNs"],
            "No successful client exit and fresh Voxy receipt")
    obj = json.loads(receipt.read_bytes())
    ev.update(receipt=obj, receiptSha256=sha(receipt), logSha256=sha(log))
    for path in (log, run / "logs/latest.log"):
        text = path.read_text(encoding="utf-8", errors="replace")
        require(text and not re.search(r"AccessDeniedException|ZipException|ZipError|/FATAL|MixinApplyError|InvalidInjectionException",
                                       text, re.I), f"Runtime error in {path.name}")
    require(obj["status"] == "passed", obj.get("failure", "Unsuccessful slab check"))
    ev["tintObservations"] = tint_counts(obj)
    print("Tint observations", ev["tintObservations"], flush=True)
    require(all(v == 0 for key, v in ev["tintObservations"].items() if key.endswith("Differences")),
            "Voxel, palette, LOD or biome payload mismatch")
    for name in ("grass", "snow"):
        site = obj[name]
        require(site["renderer"] is True and site["checked"] == 144 and site["mismatches"] == 0
                and site["emitted"] == expected_faces() and site["clientTicks"] >= 400 and len(site["models"]) == 3
                and {row["state"]: row["hex"] for row in site["models"]} == EXPECTED_MODELS
                and isinstance(site["biomeTint"], dict), f"Invalid Voxy observations at {name}")


def execute(args, run, inputs):
    require(base.mod_hashes(run) == inputs["runtimeMods"] and sha(args.jar) == inputs["runtimeMods"][VOXY]
            and sources() == inputs["probeSources"] and sha(run / "input-manifest.json") == inputs["manifestSha256"],
            "Changed test inputs")
    cmd = command(run)
    ev = dict(schema=SCHEMA, kind="probe-validation", status="failed", mode="integrated-server",
              mods=inputs["mods"], manifestSha256=inputs["manifestSha256"], inputManifestSha256=inputs["manifestSha256"],
              inputsSha256=sha(run / "slab-test-inputs.json"), jarSha256=sha(args.jar), voxySha256=inputs["mods"][VOXY],
              startedNs=time.time_ns())
    path = run / "validation-evidence.json"
    try:
        with (run / "launcher-output.txt").open("x", encoding="utf-8") as log:
            process = subprocess.Popen(cmd, cwd=run, stdout=log, stderr=subprocess.STDOUT,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
            write(run / "process.json", dict(pid=process.pid, startedNs=ev["startedNs"]))
            print(f"Isolated client PID {process.pid}", flush=True)
            try:
                ev["exitCode"] = process.wait(timeout=900)
            except subprocess.TimeoutExpired:
                process.kill()
                ev["exitCode"] = process.wait()
                raise
        validate(run, ev)
        require(base.mod_hashes(run) == inputs["runtimeMods"], "Runtime JAR changed")
        ev["status"] = "passed"
    finally:
        ev.update(finished=base.utc_now(), finishedNs=time.time_ns(), processExit=ev.get("exitCode"))
        write(path, ev)
    write(Path(str(args.jar) + ".validation.json"), dict(schema=SCHEMA, jarSha256=ev["jarSha256"],
          evidenceSha256=sha(path), validation=path.relative_to(ROOT).as_posix()))
    print(path, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--world", required=True)
    args = parser.parse_args()
    require(re.fullmatch(r"[A-Za-z0-9_-]+", args.name) and args.jar.name == VOXY
            and args.jar.resolve(strict=True).is_relative_to(ROOT) and not base.is_link(args.jar), "Invalid run or JAR")
    require(not (launch.WORK / "hold-new-launches").exists()
            and not any(os.getenv(k) == "1" for k in ("MC_TEST_PLAN", "MC_TEST_OFFLINE_ONLY")), "Launch held")
    run = ROOT / "build/structure-density" / args.name
    inputs = prepare(args, run)
    with base.exclusive_lock(ROOT):
        try:
            execute(args, run, inputs)
        finally:
            evidence = run / "validation-evidence.json"
            if evidence.exists() and type(json.loads(evidence.read_bytes()).get("exitCode")) is int:
                print(base.retire(ROOT, run), flush=True)


if __name__ == "__main__":
    main()
