"""Run one dependency-free structure check. The default remains placement."""

import argparse
from pathlib import Path
from tempfile import TemporaryDirectory

if __package__:
    from .java_test_support import HERE, STRUCTURE, compile_and_run
else:
    from java_test_support import HERE, STRUCTURE, compile_and_run


# Compilation and verification must use the same list of production inputs.
# Each row has the Java harness, production classes and required log markers.
PURE_TESTS = {
    "placement": ("PlacementGeometry", ["PlacementGeometry"], ["PlacementGeometryTest:", "assertions passed"]),
    "village": ("VillageDistribution", ["PlacementGeometry", "VillageDistributionGeometry"],
                ["VillageDistributionTest:", "assertions passed"]),
    "height-cache": ("StructureHeightCache", ["StructureHeightCache"], ["PASS StructureHeightCacheTest"]),
    "foundation-support": ("FoundationSupport", ["FoundationSupport"], ["FoundationSupportTest: PASS"]),
    "structure-column": ("StructureColumnRules", ["StructureHeightCache", "StructureColumnRules"],
                         ["PASS StructureColumnRulesTest heights=", "supportWindows=", "nativeFallbacks="]),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("check", choices=PURE_TESTS, nargs="?", default="placement")
    check = parser.parse_args().check
    harness, classes, _ = PURE_TESTS[check]
    test = harness + "Test"
    files = [STRUCTURE / (name + ".java") for name in classes]
    files.append(HERE / (test + ".java"))
    if check == "structure-column":
        test = "com.github.xandergos.terraindiffusionmc.world.structure." + test
    with TemporaryDirectory(prefix=f"td-{check}-") as output:
        compile_and_run(Path(output), files, test, encoding=check != "placement")


if __name__ == "__main__":
    main()
