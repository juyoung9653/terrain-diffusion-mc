"""Compare v6 structure heights and foundation windows without loading Minecraft."""

from pathlib import Path
from tempfile import TemporaryDirectory

if __package__:
    from .java_test_support import HERE, STRUCTURE, compile_and_run
else:
    from java_test_support import HERE, STRUCTURE, compile_and_run


if __name__ == "__main__":
    with TemporaryDirectory(prefix="td-columns-") as output:
        compile_and_run(Path(output), [
            STRUCTURE / "StructureHeightCache.java",
            STRUCTURE / "StructureColumnRules.java",
            HERE / "StructureColumnRulesTest.java",
        ], "com.github.xandergos.terraindiffusionmc.world.structure.StructureColumnRulesTest")
