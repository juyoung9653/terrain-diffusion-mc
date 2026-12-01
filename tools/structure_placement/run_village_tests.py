"""Compile the production village seed geometry without a Minecraft process."""

if __package__:
    from .java_test_support import run_structure_test
else:
    from java_test_support import run_structure_test


if __name__ == "__main__":
    run_structure_test("village-distribution-tests", "VillageDistributionTest", "PlacementGeometry", "VillageDistributionGeometry")
