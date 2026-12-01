"""Compile and run the pure Better Ocean Monuments site-compatibility guard."""

if __package__:
    from .java_test_support import run_structure_test
else:
    from java_test_support import run_structure_test


if __name__ == "__main__":
    run_structure_test("structure-site-compatibility-tests", "StructureSiteCompatibilityTest", "StructureSiteCompatibility")
