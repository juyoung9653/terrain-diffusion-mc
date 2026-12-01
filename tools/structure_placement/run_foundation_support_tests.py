"""Compile and exercise the bounded natural-floor repair admission policy."""

if __package__:
    from .java_test_support import run_structure_test
else:
    from java_test_support import run_structure_test


if __name__ == "__main__":
    run_structure_test("foundation-support-tests", "FoundationSupportTest", "FoundationSupport")
