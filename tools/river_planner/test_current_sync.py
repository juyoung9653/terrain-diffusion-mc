"""Offline after a NeoForge compile: python -B tools/river_planner/test_current_sync.py --neoforge 21.1.249"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.github.xandergos.terraindiffusionmc"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--neoforge", required=True, help="NeoForge version used to compile this build")
    parser.add_argument("--java-home", type=Path, default=os.environ.get("JAVA_HOME", "C:/Program Files/Java/jdk-21"))
    parser.add_argument("--gradle-home", type=Path, default=os.environ.get("GRADLE_USER_HOME", ROOT / ".gradle"))
    args = parser.parse_args()
    cache = args.gradle_home.resolve() / "caches"
    java = args.java_home.resolve() / "bin"
    build = ROOT / "neoforge/build"
    classes = build / "classes/java/main"
    neo = build / "moddev/artifacts" / f"neoforge-{args.neoforge}.jar"
    if not neo.is_file() or not (classes / PACKAGE.replace(".", "/") / "SurfaceRiverCurrentSync.class").is_file():
        parser.error("Compile the matching NeoForge sources before running the current checks")
    # Use the exact Minecraft dependencies resolved by NeoForm, including Netty's real buffer and codec.
    manifest = cache / "neoformruntime/artifacts/minecraft_1.21.1_version_manifest.json"
    libs = [classes, neo]
    modules = cache / "modules-2/files-2.1"
    neo_modules = modules / "net.neoforged/neoforge" / args.neoforge
    with ZipFile(next(neo_modules.glob("*/*-userdev.jar"))) as userdev:
        for dep in json.loads(userdev.read("config.json"))["libraries"]:
            group, name, version, *suffix = dep.split(":")
            jarname = "-".join([name, version, *suffix]) + ".jar"
            libs.extend((modules / group / name / version).glob("*/" + jarname))
    for lib in json.loads(manifest.read_text(encoding="utf-8"))["libraries"]:
        parts = lib["name"].split(":")
        if len(parts) != 3:
            continue
        artifact = lib["downloads"]["artifact"]
        jar = cache.joinpath("modules-2/files-2.1", *parts, artifact["sha1"], Path(artifact["path"]).name)
        if jar.is_file():
            libs.append(jar)
    tests = {
        PACKAGE + ".world.river.SurfaceRiverCurrentSyncTest": ROOT / "common/src/test/java"
        / PACKAGE.replace(".", "/") / "world/river/SurfaceRiverCurrentSyncTest.java",
        PACKAGE + ".SurfaceRiverCurrentPacketTest": Path(__file__).with_name("SurfaceRiverCurrentPacketTest.java"),
        **{PACKAGE + ".client." + name: ROOT / "neoforge/src/test/java" / PACKAGE.replace(".", "/")
           / "client" / (name + ".java") for name in ("RiverPlayerDriftTest", "RiverCrestTest")},
    }
    with tempfile.TemporaryDirectory(dir=build) as tmp:
        cp = os.pathsep.join(map(str, [tmp, *libs]))
        subprocess.run([java / "javac", "--release", "21", "-proc:none", "-encoding", "UTF-8",
                        "-d", tmp, "-cp", cp, *tests.values()], check=True, cwd=tmp)
        for test in tests:
            subprocess.run([java / "java", "-ea", "-cp", cp, test], check=True, cwd=tmp)


if __name__ == "__main__":
    main()
