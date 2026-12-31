"""Check the 1.21.1 structure repairs against original mod jars, without starting Minecraft."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_test_support import HERE, ROOT, STRUCTURE, java_bin
from run_legacy_placement_block_tags_tests import runtime_inputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mods", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, default=java_bin().parent)
    args = parser.parse_args()
    jars = [ROOT / ".gradle/caches/neoformruntime/artifacts/minecraft_1.21.1_client.jar"]
    for prefix in ("epic-structures-villages-", "epic-structures-dungeons-", "Epic Witch Huts ",
                   "t_and_t-", "Terralith_", "Structory_", "HopoBetterUnderwaterRuins-", "YungsBetterDungeons-"):
        candidates = list(args.mods.resolve().glob(prefix + "*.jar"))
        if len(candidates) != 1:
            parser.error(f"Expected one {prefix}*.jar, found {candidates}")
        jars.extend(candidates)
    runtimes, dependencies = runtime_inputs()
    java = args.java_home.resolve() / "bin"
    with tempfile.TemporaryDirectory(prefix="structure-resource-repairs-") as tmp:
        cp = os.pathsep.join(map(str, [tmp, runtimes[0], *dependencies]))
        subprocess.run([java / "javac", "--release", "21", "-proc:none", "-encoding", "UTF-8",
                        "-cp", cp, "-d", tmp, STRUCTURE / "StructureResourceRepairs.java",
                        HERE / "StructureResourceRepairsTest.java"], check=True, cwd=tmp)
        subprocess.run([java / "java", "-ea", "-cp", cp, "StructureResourceRepairsTest", *jars],
                       check=True, cwd=tmp)


if __name__ == "__main__":
    main()
