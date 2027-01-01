"""Compare terrain reservation rules offline using the local NeoForge build dependencies."""

import argparse
import os
import tempfile

from java_test_support import HERE, ROOT, STRUCTURE, java_bin, run
from run_legacy_placement_block_tags_tests import runtime_inputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--benchmark", action="store_true", help="Time the two rules after warmup")
    args = parser.parse_args()
    runtimes, libraries = runtime_inputs()
    sources = ["StructureTerrain", "StructurePlacementRuntime", "PlacementGeometry", "ComponentGeometry",
               "StructurePieceOccupancy", "StructureColumnSampler", "StructureColumnRules",
               "InstanceStructureCompatibility", "StructureDesigns", "ZenStructureResources",
               "../river/WorldOrogenyRiverState"]
    with tempfile.TemporaryDirectory(prefix="grade-bounds-", dir=ROOT / "build") as tmp:
        cp = os.pathsep.join(map(str, [tmp, ROOT / "neoforge/build/classes/java/main",
                                      ROOT / "common/build/classes/java/main", runtimes[0], *libraries]))
        # The merged NeoForge JAR contains both classes and sources. Only
        # recompile the explicit inputs, not NeoForge's embedded source tree.
        run([java_bin() / "javac", "--release", "21", "-proc:none", "-sourcepath", tmp, "-encoding", "UTF-8",
             "-cp", cp, "-d", tmp, *(STRUCTURE / (name + ".java") for name in sources),
             HERE / "GradeBoundsTest.java", HERE / "StructureDesignsTest.java"])
        run([java_bin() / "java", "-ea", "-cp", cp,
             "com.github.xandergos.terraindiffusionmc.world.structure.StructureDesignsTest"])
        run([java_bin() / "java", "-Xms256m", "-Xmx256m", "-cp", cp,
             "com.github.xandergos.terraindiffusionmc.world.structure.GradeBoundsTest",
             *(["--benchmark"] if args.benchmark else [])])


if __name__ == "__main__":
    main()
