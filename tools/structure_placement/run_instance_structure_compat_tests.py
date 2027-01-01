"""Compile the TD-local installed-structure compatibility contracts without Gradle."""

if __package__:
    from .java_test_support import MOD_SOURCE, STRUCTURE, run_compatibility_test
else:
    from java_test_support import MOD_SOURCE, STRUCTURE, run_compatibility_test


def main():
    run_compatibility_test("instance-structure-compat-tests", "InstanceStructureCompatibility", "StructureSiteCompatibility")
    runtime = (STRUCTURE / "StructurePlacementRuntime.java").read_text(encoding="utf-8")
    reservations = (STRUCTURE / "StructureReservations.java").read_text(encoding="utf-8")
    mixin = (MOD_SOURCE / "mixin/ChunkGeneratorStructureStateMixin.java").read_text(encoding="utf-8")
    marker = "InstanceStructureCompatibility.validBiomes"
    generate = runtime[runtime.index("public static StructureStart generate"):runtime.index("private record Assembly")]
    assemble = runtime[runtime.index("private static Assembly assemble"):]
    assert generate.index(marker) < generate.index("if (!config.enabled())"), "eligibility must precede config bypass"
    assert assemble.index(marker) < assemble.index("for (int attemptIndex="), "preflight assembly must receive mapped eligibility"
    galleon = "net.mehvahdjukaar.supplementaries.common.worldgen.RandomSpreadStructurePlacementWithExclusion"
    assert galleon in reservations, "installed galleon placement must be an exact supported subclass"
    assert "isNativeOnlyStructure(id)" not in generate, "galleon must use TD planner"
    assert "InstanceStructureCompatibility.isNativeOnlySet" not in reservations, "galleon set must retain TD arbitration"
    assert "placement instanceof RandomSpreadStructurePlacement" in reservations, "unknown subclasses must not be implicitly accepted"
    assert mixin.index("InstanceStructureCompatibility.retainsSet") < mixin.index("InstanceStructureCompatibility.addPlacements"), "structure-state hook order changed"
    locate = (MOD_SOURCE / "world/FastLocateCommand.java").read_text(encoding="utf-8")
    assert "InstanceStructureCompatibility.addEligibleBiomes" in locate, "fast locate must use TD mapped eligibility"
    print("InstanceStructureCompatibilityIntegrationTest: PASS all TD eligibility gates")


if __name__ == "__main__":
    main()
