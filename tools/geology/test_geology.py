"""Run one offline geology or underground-river profile check with Java 21."""
import argparse
import os
from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc/world/geology"
# Preserve each command's output directory so independent checks can run together.
CHECKS = {
    "geology": ("geology-test", "GeologyModelTest", ()),
    "geology-v2": ("geology-v2-test/current", "GeologyModelTest", ("--v2",)),
    "river-v3": ("underground-river-v3-test/v3-classes", "UndergroundRiverModelTest", ("--v3",)),
}


def run_check(name):
    directory, test_class, args = CHECKS[name]
    output = ROOT / "build" / directory
    output.mkdir(parents=True, exist_ok=True)
    homes = [os.environ.get("JAVA_HOME"), "C:/Program Files/Java/jdk-21",
             "C:/Program Files/Android/Android Studio/jbr"]
    suffix = ".exe" if os.name == "nt" else ""
    for home in homes:
        if home and (Path(home) / "bin" / ("javac" + suffix)).is_file():
            java = Path(home) / "bin"
            break
    else:
        raise SystemExit("Set JAVA_HOME to a JDK 21 installation")

    sources = [SOURCE / "GeologyModel.java", Path(__file__).with_name(test_class + ".java")]
    if name == "river-v3":
        sources.extend((SOURCE / "LegacyUndergroundRiverModel.java", SOURCE / "UndergroundRiverModel.java"))
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    commands = [
        [java / ("javac" + suffix), "--release", "21", "-encoding", "UTF-8", "-d", output, *sources],
        [java / ("java" + suffix), "-ea", "-cp", output, test_class, *args],
    ]
    for command in commands:
        result = subprocess.run(command, cwd=ROOT, creationflags=flags, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, errors="replace")
        print(result.stdout, end="", flush=True)
        result.check_returncode()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("check", nargs="?", choices=CHECKS, default="geology")
    run_check(parser.parse_args().check)
