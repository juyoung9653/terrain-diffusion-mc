"""Exercise TD reservations with the installed Moog's placement without starting a game."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_test_support import HERE, ROOT, STRUCTURE, java_bin, run
from run_legacy_placement_block_tags_tests import CLIENT_RESOURCES, runtime_inputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("library", type=Path, help="Moog's Structure Lib 4.1.1 NeoForge JAR")
    parser.add_argument("temples", type=Path, help="Moog's Temples Reimagined 2.1.1 JAR")
    args = parser.parse_args()
    runtimes, dependencies = runtime_inputs()
    resources = runtimes[0].with_name(runtimes[0].name.removesuffix("-merged.jar") + CLIENT_RESOURCES)
    compiled = ROOT / "common/build/classes/java/main"
    with tempfile.TemporaryDirectory(prefix="td-moog-") as temp:
        cp = os.pathsep.join(map(str, (temp, args.library.absolute(), runtimes[1], resources, compiled, *dependencies)))
        run([java_bin() / "javac", "-proc:none", "--release", "21", "-encoding", "UTF-8",
             "-sourcepath", temp, "-cp", cp, "-d", temp, STRUCTURE / "StructureReservations.java", HERE / "MoogSpreadTest.java"])
        subprocess.run([java_bin() / "java", "-ea", "-cp", cp, "MoogSpreadTest", args.temples.absolute()],
                       cwd=temp, check=True)


if __name__ == "__main__":
    main()
