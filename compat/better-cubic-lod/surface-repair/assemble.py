"""Build the surface repair add-on against the installed 1.21.1 dependencies."""

from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile
import json
import os
import subprocess


PROJECT = Path(__file__).resolve().parent
ROOT = PROJECT.parents[2]
PRISM = Path(os.environ["APPDATA"]) / "PrismLauncher"
MODS = PRISM / "instances/1.21.1 neoforge rpg/minecraft/mods"
MODDEV = ROOT / "build/og-regional/neoforge/build/moddev"


def main():
    bcc, = MODS.glob("bettercubicchunks-neoforge-1.21.1-0.1.10.jar")
    td, = MODS.glob("NeoForge-terrain-diffusion-mc-*.jar")
    classpath = [MODDEV / "artifacts/neoforge-21.1.264.jar", bcc, td]
    classpath.extend(Path(line) for line in (MODDEV / "serverLegacyClasspath.txt").read_text(encoding="utf-8")
                     .splitlines() if line)
    for path in classpath:
        if not path.is_file():
            raise FileNotFoundError(path)

    javac = PRISM / "java/java-runtime-delta/bin/javac.exe"
    sources = sorted((PROJECT / "src/main/java").rglob("*.java"))
    output = PROJECT / "build/libs/td-cubic-surface-repair-1.0.1.jar"
    with TemporaryDirectory(prefix="td-cubic-surface-") as directory:
        work = Path(directory)
        classes = work / "classes"
        classes.mkdir()
        args = work / "classpath.args"
        args.write_text('-classpath "' + os.pathsep.join(path.as_posix() for path in classpath) + '"', encoding="utf-8")
        subprocess.run([javac, "-J-Dfile.encoding=UTF-8", "-encoding", "UTF-8", "-proc:none", "--release", "21",
                        "-d", classes, f"@{args}", *sources], check=True, timeout=60)
        built = work / output.name
        resources = PROJECT / "src/main/resources"
        with ZipFile(built, "w", ZIP_DEFLATED) as jar:
            for base in (classes, resources):
                for path in sorted(base.rglob("*")):
                    if path.is_file():
                        jar.write(path, path.relative_to(base).as_posix())
        with ZipFile(built) as jar:
            if jar.testzip() is not None:
                raise ValueError("Packed add-on has a damaged entry")
            mixins = json.loads(jar.read("td_cubic_surface_repair.mixins.json"))
            prefix = mixins["package"].replace(".", "/")
            for mixin in mixins["mixins"] + mixins["client"]:
                jar.getinfo(f"{prefix}/{mixin}.class")
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_bytes(built.read_bytes())
    print(output)


if __name__ == "__main__":
    main()
