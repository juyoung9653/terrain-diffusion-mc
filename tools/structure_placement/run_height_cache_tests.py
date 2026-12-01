"""Compile and run the bounded raw structure-height cache without Minecraft."""

if __package__:
    from .java_test_support import run_structure_test
else:
    from java_test_support import run_structure_test


if __name__ == "__main__":
    run_structure_test("structure-placement/height-cache-tests", "StructureHeightCacheTest", "StructureHeightCache")
