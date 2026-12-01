"""Compile and run the production pure geometry without starting Minecraft."""

if __package__:
    from .java_test_support import run_structure_test
else:
    from java_test_support import run_structure_test


if __name__ == "__main__":
    run_structure_test("structure-placement-tests", "PlacementGeometryTest", "PlacementGeometry", encoding=False)
