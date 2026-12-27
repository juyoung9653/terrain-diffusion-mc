"""Run the legacy placement-tag test against a Fallen Adventurers JAR without launching Minecraft."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import tempfile

from java_test_support import HERE, MOD_SOURCE, ROOT, STRUCTURE, run


MODDEV = ROOT / "neoforge/build/moddev"
CLIENT_RESOURCES = "-client-extra-aka-minecraft-resources.jar"
DYNAMIC_DEPENDENCIES = (
    "io.github.llamalad7/mixinextras-common",
    "org.apache.commons/commons-compress",
    "commons-codec/commons-codec",
)


def runtime_inputs() -> tuple[list[Path], list[Path]]:
    classpath_file = MODDEV / "serverLegacyClasspath.txt"
    if not classpath_file.is_file():
        raise FileNotFoundError(f"Run the repository's standard NeoForge validation setup to generate {classpath_file}.")
    entries = [Path(line) for line in classpath_file.read_text(encoding="utf-8-sig").splitlines() if line.strip()]
    neoforge_resources = next(path for path in entries if path.name.endswith(CLIENT_RESOURCES))
    vanilla_version = next(
        line.split("=", 1)[1].strip()
        for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
        if line.startswith("neo_form_version=")
    )
    runtimes = [
        MODDEV / "artifacts" / (neoforge_resources.name.removesuffix(CLIENT_RESOURCES) + "-merged.jar"),
        ROOT / "common/build/moddev/artifacts" / f"vanilla-{vanilla_version}-merged.jar",
    ]
    dependencies = [path for path in entries if path != neoforge_resources]
    cache = next(parent for parent in dependencies[0].parents if parent.name == "files-2.1")
    for dependency in DYNAMIC_DEPENDENCIES:
        if any(path.name.startswith(dependency.split("/")[-1] + "-") for path in dependencies):
            continue
        jars = sorted((cache / dependency).glob("*/*/*.jar"))
        jars = [path for path in jars if not path.name.endswith(("-sources.jar", "-javadoc.jar"))]
        if not jars:
            raise FileNotFoundError(f"No cached JAR for {dependency} in {cache}.")
        dependencies.append(jars[-1])
    return runtimes, dependencies


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("realm_rpg_jar", type=Path, help="The original Fallen Adventurers 1.1.0 JAR")
    parser.add_argument("--java-home", type=Path, help="JDK 21 or newer. Defaults to JAVA_HOME or PATH.")
    args = parser.parse_args()
    java_home = args.java_home or (Path(os.environ["JAVA_HOME"]) if "JAVA_HOME" in os.environ else None)
    suffix = ".exe" if os.name == "nt" else ""
    java, javac = (
        str(java_home / "bin" / (name + suffix)) if java_home else shutil.which(name)
        for name in ("java", "javac")
    )
    if not java or not javac or not all(Path(path).is_file() for path in (java, javac)):
        parser.error("Set --java-home or JAVA_HOME to a JDK with java and javac.")
    runtimes, dependencies = runtime_inputs()
    for path in (args.realm_rpg_jar, *runtimes, *dependencies):
        if not path.is_file():
            parser.error(f"Required JAR does not exist: {path}")

    with tempfile.TemporaryDirectory(prefix="td-legacy-block-tags-") as temp:
        for runtime in runtimes:
            print(runtime.name, flush=True)
            classes = Path(temp) / runtime.stem
            classes.mkdir()
            classpath = os.pathsep.join(map(str, (classes, runtime, *dependencies)))
            run([javac, "-proc:none", "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                 "-d", classes, STRUCTURE / "LegacyPlacementBlockTags.java",
                 MOD_SOURCE / "mixin/LegacyPlacementBlockTagsMixin.java", HERE / "LegacyPlacementBlockTagsTest.java"])
            run([java, "-cp", classpath, "LegacyPlacementBlockTagsTest", args.realm_rpg_jar, classes / "override"])


if __name__ == "__main__":
    main()
