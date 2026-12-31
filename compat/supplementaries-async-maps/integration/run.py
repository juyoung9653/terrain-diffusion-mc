"""Check a trade and both lighting sites in an isolated copy of the affected world."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.optimization_bench import launch
from tools.structure_placement import prepare_fixture
from tools.probe_suite import exclusive_lock, is_link, utc_now
from tools.chunk_profile.run import _instance_java_settings
from tools.runtime_inputs import retire

launch.NEO = "21.1.268"
GAME = launch.DEFAULT_INSTANCE
JAVA = launch.PRISM / "java/temurin-25.0.5.1+2/bin/javaw.exe"
JAVAC = launch.PRISM / "java/java-runtime-delta/bin/javac.exe"
SCHEMA = "supplementaries-async-maps-1"
WORLD = "TD-Map-Test"
PROBE = "td-map-test.jar"
sha = launch.sha256


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def write(path, data):
    temp = path.with_name(path.name + ".tmp")
    with temp.open("x", encoding="utf-8") as stream:
        json.dump(data, stream, indent=2, ensure_ascii=False)
        stream.write("\n")
    temp.replace(path)


def mod_hashes(game):
    return {p.name: sha(p) for p in sorted((game / "mods").glob("*.jar"))}


def build_probe(target):
    cp = launch.compile_classpath(launch.DEFAULT_LIBRARIES)
    for prefix in ("moonlight-", "supplementaries-", "bettercubicchunks-", "visibletraders-"):
        jar, = (GAME / "mods").glob(prefix + "*.jar")
        cp += os.pathsep + str(jar)
    cp += os.pathsep + str(GAME / "mods/voxy-0.2.12-alpha.jar")
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as scratch:
        subprocess.run([JAVAC, "--release", "21", "-proc:none", "-encoding", "UTF-8", "-classpath", cp,
                        "-d", scratch, HERE / "TradeProbe.java", HERE / "LightProbe.java",
                        HERE / "VoxySlabProbe.java"], check=True)
        with ZipFile(target, "x") as z:
            for path in Path(scratch).rglob("*.class"):
                z.write(path, path.relative_to(scratch).as_posix())
            z.writestr("META-INF/neoforge.mods.toml", '''modLoader="javafml"
loaderVersion="[4,)"
license="All Rights Reserved"
[[mods]]
modId="td_map_test"
version="1.0.0"
displayName="Isolated trade and lighting test"
[[dependencies.td_map_test]]
modId="supplementaries_async_maps"
type="required"
ordering="AFTER"
versionRange="[1.0.0,)"
side="BOTH"
''')
            # Limit this single diagnostic run to an overworld random-spread target.
            z.writestr("data/supplementaries/tags/worldgen/structure/adventure_map_destinations.json",
                       json.dumps({"replace": True, "values": ["minecraft:shipwreck"]}))


def copy_tree(source, target, *, skip_locks=False, skip_pack=None):
    require(source.is_dir() and not is_link(source), f"Missing or linked input {source}")
    hashes = {}
    for path in prepare_fixture._walk_files(source):
        if skip_locks and path.name in ("LOCK", "session.lock"):
            continue
        relative = path.relative_to(source)
        if relative.parts[0] == skip_pack:
            continue
        out = target / relative
        out.parent.mkdir(parents=True, exist_ok=True)
        expected = sha(path)
        if not out.exists():
            shutil.copy2(path, out)
        require(not is_link(out) and out.stat().st_nlink == 1 and sha(out) == expected,
                f"Copy verification failed for {relative}")
        hashes[relative.as_posix()] = expected
    return hashes


def stage(args, run):
    source = GAME / "saves" / args.world
    require(Path(args.world).name == args.world and source.resolve().parent == (GAME / "saves").resolve()
            and not is_link(source) and (source / "level.dat").is_file(), "Expected a closed local save")
    mods = mod_hashes(GAME)
    require(args.jar.name != args.light_jar.name and not {args.jar.name, args.light_jar.name, PROBE} & mods.keys(),
            "Use two uninstalled candidates with distinct names")
    require(not run.exists(), "Use a fresh run name")
    print("Copying the installed mods, models, settings and world metadata", flush=True)
    with tempfile.TemporaryDirectory(dir=ROOT / "build", prefix="map-source-") as folder:
        tmp = Path(folder)
        for name in prepare_fixture.DIRECTORIES:
            (tmp / name).mkdir()
            if name == "mods":
                for jar in mods:
                    shutil.copy2(GAME / name / jar, tmp / name / jar)
            elif (GAME / name).is_dir():
                copy_tree(GAME / name, tmp / name)
        for jar in (args.jar, args.light_jar):
            shutil.copy2(jar, tmp / "mods" / jar.name)
        build_probe(tmp / "mods" / PROBE)
        for name in prepare_fixture.METADATA:
            path = source / name
            if path.is_file():
                out = tmp / "world" / name
                out.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, out)
        for name in ("datapacks", "streamsreflowing"):
            if (source / name).is_dir():
                copy_tree(source / name, tmp / "world" / name)
        # The fixture helper requires these controls, the integrated server never reads them.
        (tmp / "server.properties").write_text("level-name=world\n")
        (tmp / "eula.txt").write_text("eula=false\n")
        prepare_fixture.prepare(tmp, run)
    manifest = run / "input-manifest.json"
    files = json.loads(manifest.read_text(encoding="utf-8"))["sha256"]
    original = {key[5:]: value for key, value in files.items() if key.startswith("mods/")}
    extras = {args.jar.name: sha(args.jar), args.light_jar.name: sha(args.light_jar), PROBE: sha(run / "mods" / PROBE)}
    require(original == mods | extras, "Unexpected fixture JARs")
    print("Restoring all saved chunks and pending writes into the isolated copy", flush=True)
    dest = run / "saves" / WORLD
    dest.parent.mkdir()
    require((run / "world").resolve().parent == run and dest.resolve().is_relative_to(run), "Invalid fixture")
    (run / "world").rename(dest)
    world_hashes = copy_tree(source, dest, skip_locks=True)
    require(any(p.startswith("cubes/") for p in world_hashes) and any(p.startswith("region/") for p in world_hashes),
            "Test requires existing cubic chunks")
    saved = {name: sum(path.startswith(name + "/") for path in world_hashes) for name in ("cubes", "region", "voxy")}
    saved["pending"] = sum(path.endswith(".pending") for path in world_hashes)
    print("Copied world:", saved, flush=True)
    shutil.copy2(GAME / "options.txt", run / "options.txt")
    inputs = {"mode": "copied world including cubes, columns, pending writes and existing caches",
              "world": world_hashes, "worldCounts": saved, "mods": mods, "extras": extras,
              "manifestSha256": sha(manifest), "optionsSha256": sha(run / "options.txt"),
              "loader": launch.NEO, "probeSources": {p.name: sha(p) for p in HERE.glob("*.java")}}
    skip = "resource_explorer" if "resource_explorer" not in launch.selected_packs(run) else None
    inputs["excludedInactiveResourcePack"] = skip
    for name in ("resourcepacks", "shaderpacks", "globalresources", "datapacks", "moonlight-global-datapacks",
                 "villagerpacks", "purescale_natives"):
        if (GAME / name).is_dir():
            inputs[name] = copy_tree(GAME / name, run / name, skip_pack=skip if name == "resourcepacks" else None)
    write(run / "map-test-inputs.json", inputs)
    return inputs


def check(run, evidence):
    receipt = run / "trade-receipt.json"
    log = run / "launcher-output.txt"
    require(evidence["exitCode"] == 0 and receipt.is_file() and receipt.stat().st_mtime_ns >= evidence["startedNs"],
            "Client failure or no fresh completed receipt")
    for path in (log, run / "logs/latest.log"):
        text = path.read_text(encoding="utf-8", errors="replace")
        require(text and not re.search(r"AccessDeniedException|ZipException|ZipError|/FATAL|MixinApplyError|InvalidInjectionException",
                                       text, re.I), f"Runtime error in {path.name}")
        pending = text.rfind("[trade-test] pending")
        if pending >= 0:
            require("A single server tick has taken" not in text[pending:], f"Stalled tick in {path.name}")
    obj = json.loads(receipt.read_text(encoding="utf-8"))
    require(obj["status"] == "passed" and obj["light"]["status"] == "passed"
            and obj["pendingBlocked"] is True and obj["readyAvailable"] is True and obj["duplicateRejected"] is True
            and obj["endTick"] > obj["startTick"] and obj["pendingTicks"] >= 1
            and obj["mapId"] >= 0 and 0 <= obj["requestMillis"] < 1000 and obj["maxTickGapMillis"] < 40000,
            "Invalid diagnostic measurements")
    photos = {}
    for name in ("snow", "grass"):
        section = obj["light"][name]
        photo = run / "screenshots" / f"td-check-{name}.png"
        require(section["filename"] == photo.name and len(section["chunks"]) == 4
                and photo.stat().st_mtime_ns >= evidence["startedNs"]
                and photo.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"), f"Missing fresh {name} evidence")
        photos[name] = sha(photo)
    evidence.update(receipt=obj, receiptSha256=sha(receipt), logSha256=sha(log), photos=photos)


def execute(args, run, inputs):
    require(mod_hashes(run) == inputs["mods"] | inputs["extras"], "Staged mods changed")
    require(inputs["manifestSha256"] == sha(run / "input-manifest.json"), "Input manifest changed")
    require(sha(args.jar) == inputs["extras"][args.jar.name] and sha(args.light_jar) == inputs["extras"][args.light_jar.name],
            "Candidate changed after preparation")
    require(inputs["probeSources"] == {p.name: sha(p) for p in HERE.glob("*.java")}, "Probe changed")
    cfg = dict(line.split("=", 1) for line in (GAME.parent / "instance.cfg").read_text(encoding="utf-8").splitlines()
               if "=" in line)
    flags = cfg["JvmArgs"]
    surface = ' -Dtd.rivers.surface=true"'
    collector, properties = _instance_java_settings(flags.removesuffix(surface) + '"' if flags.endswith(surface) else flags)
    if flags.endswith(surface):
        properties.append("td.rivers.surface=true")
    args = argparse.Namespace(**vars(args), libraries=launch.DEFAULT_LIBRARIES, assets=launch.DEFAULT_ASSETS,
                              java=JAVA, heap_min_mib=int(cfg["MinMemAlloc"]), heap_max_mib=int(cfg["MaxMemAlloc"]),
                              collector=collector, width=2560, height=1440, timeout=1200,
                              property=[*properties, f"td.mapProbe.dir={run}"])
    _, native_jars, _ = launch.production_libraries(args.libraries)
    launch.extract_natives(native_jars, run / "natives")
    cmd = launch.make_command(args, run, run / "natives")
    evidence = dict(schema=SCHEMA, kind="probe-validation", inputManifestSha256=inputs["manifestSha256"],
                    status="failed", mods=inputs["mods"], manifestSha256=inputs["manifestSha256"],
                    inputsSha256=sha(run / "map-test-inputs.json"), jarSha256=sha(args.jar),
                    lightJarSha256=sha(args.light_jar), startedNs=time.time_ns(), mode="integrated-server")
    path = run / "validation-evidence.json"
    try:
        with (run / "launcher-output.txt").open("x", encoding="utf-8") as output:
            process = subprocess.Popen(cmd, cwd=run, stdout=output, stderr=subprocess.STDOUT,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
            write(run / "process.json", {"pid": process.pid, "startedNs": evidence["startedNs"]})
            print(f"Isolated client PID {process.pid}", flush=True)
            try:
                evidence["exitCode"] = process.wait(timeout=args.timeout)
            except subprocess.TimeoutExpired:
                process.kill()
                evidence["exitCode"] = process.wait()
                raise
        check(run, evidence)
        require(mod_hashes(run) == inputs["mods"] | inputs["extras"], "Runtime mods changed")
        evidence["status"] = "passed"
    finally:
        evidence["finished"] = utc_now()
        evidence["finishedNs"] = time.time_ns()
        evidence["processExit"] = evidence.get("exitCode")
        write(path, evidence)
    for jar in (args.jar, args.light_jar):
        write(Path(str(jar) + ".validation.json"), dict(schema=SCHEMA, jarSha256=inputs["extras"][jar.name],
              evidenceSha256=sha(path), validation=path.relative_to(ROOT).as_posix()))
    print(path, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--light-jar", type=Path, required=True)
    parser.add_argument("--world", required=True)
    args = parser.parse_args()
    require(re.fullmatch(r"[A-Za-z0-9_-]+", args.name), "Invalid run name")
    require(not (launch.WORK / "hold-new-launches").exists()
            and not any(os.getenv(k) == "1" for k in ("MC_TEST_PLAN", "MC_TEST_OFFLINE_ONLY")), "Launch held")
    for jar in (args.jar, args.light_jar):
        require(jar.suffix == ".jar" and jar.resolve(strict=True).is_relative_to(ROOT) and not is_link(jar),
                "Candidates must be local workspace JARs")
    run = ROOT / "build/structure-density" / args.name
    inputs = stage(args, run)
    with exclusive_lock(ROOT):
        try:
            execute(args, run, inputs)
        finally:
            evidence = run / "validation-evidence.json"
            if evidence.exists() and type(json.loads(evidence.read_bytes()).get("exitCode")) is int:
                print(retire(ROOT, run), flush=True)


if __name__ == "__main__":
    main()
