"""Check an original Villages Unbound 1.0.2 jar against the local Minecraft 1.21.1 NBT reader."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile

from java_test_support import HERE, ROOT, STRUCTURE, java_bin


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--gradle-home", type=Path, default=os.environ.get("GRADLE_USER_HOME", ROOT / ".gradle"))
    args = parser.parse_args()
    cache = args.gradle_home.resolve() / "caches"
    artifact = cache / "neoformruntime/artifacts"
    version = next(line.split("=", 1)[1] for line in (ROOT / "gradle.properties").read_text(
        encoding="utf-8").splitlines() if line.startswith("neoforge_version="))
    libraries = [ROOT / "neoforge/build/moddev/artifacts" / f"neoforge-{version}.jar"]
    manifest = json.loads((artifact / "minecraft_1.21.1_version_manifest.json").read_text(encoding="utf-8"))
    for lib in manifest["libraries"]:
        coords = lib["name"].split(":")
        if len(coords) == 3:
            file = lib["downloads"]["artifact"]
            jar = cache.joinpath("modules-2/files-2.1", *coords, file["sha1"], Path(file["path"]).name)
            if jar.is_file():
                libraries.append(jar)
    with tempfile.TemporaryDirectory(prefix="villages-unbound-") as tmp:
        cp = os.pathsep.join(map(str, [tmp, *libraries]))
        subprocess.run([java_bin() / "javac", "--release", "21", "-proc:none", "-encoding", "UTF-8",
                        "-d", tmp, "-cp", cp, STRUCTURE / "VillagesUnboundCompatibility.java",
                        HERE / "VillagesUnboundCompatibilityTest.java"], cwd=tmp, check=True)
        subprocess.run([java_bin() / "java", "-ea", "-cp", cp, "VillagesUnboundCompatibilityTest",
                        args.jar.resolve(), artifact / "minecraft_1.21.1_client.jar",
                        ROOT / "common/src/main/resources"], cwd=tmp, check=True)


if __name__ == "__main__":
    main()
