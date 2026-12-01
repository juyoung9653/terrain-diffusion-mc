"""Compile the exact Lush Cave Ruins compatibility contract without Gradle."""

if __package__:
    from .java_test_support import MOD_SOURCE, STRUCTURE, run_compatibility_test
else:
    from java_test_support import MOD_SOURCE, STRUCTURE, run_compatibility_test


def main():
    run_compatibility_test("lush-cave-ruins-tests", "LushCaveRuinsCompatibility")
    runtime = (STRUCTURE / "StructurePlacementRuntime.java").read_text(encoding="utf-8")
    reservations = (STRUCTURE / "StructureReservations.java").read_text(encoding="utf-8")
    mixin = (MOD_SOURCE / "mixin/ChunkGeneratorStructureStateMixin.java").read_text(encoding="utf-8")
    marker = "LushCaveRuinsCompatibility.validBiomes"
    generate = runtime[runtime.index("public static StructureStart generate"):runtime.index("private record Assembly")]
    assemble = runtime[runtime.index("private static Assembly assemble"):]
    assert generate.index(marker) < generate.index("if (!config.enabled())"), "eligibility must precede config bypass"
    assert assemble.index(marker) < assemble.index("for (int attemptIndex="), "preflight assembly must receive mapped eligibility"
    assert generate.index("LushCaveRuinsCompatibility.STRUCTURE_ID.equals(id)") < generate.index("StructureReservations planner"), "native LCR must bypass generic planner"
    assert reservations.index("isNativeOnlySet") < reservations.index("plans.add(new SetPlan"), "native-only set must skip SetPlan"
    assert mixin.index("retainsSet") < mixin.index("addPlacements"), "structure state hook order changed"
    print("LushCaveRuinsIntegrationTest: PASS eligibility before config bypass, preflight assembly and placement-map hook")


if __name__ == "__main__":
    main()
