"""Check the two Streams 3.0.0-pre218 writes against TD's exact native hooks."""
from __future__ import annotations

import argparse
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path

from test_2171_gate import find_jdk
from test_2171_seagrass import method_for_descriptor


ROOT = Path(__file__).resolve().parents[2]
DIRECT = "dev.streamsreflowing.carve.ProprietaryNiceJohn_006"
BANK = "dev.streamsreflowing.carve.bank.SeeAiNoticeConstant_002"
DIRECT_DESCRIPTOR = ("(Lnet/minecraft/world/level/WorldGenLevel;J"
                     "Lnet/minecraft/core/BlockPos$MutableBlockPos;IIII)Z")
BANK_DESCRIPTOR = ("(Lnet/minecraft/world/level/WorldGenLevel;Ljava/util/List;"
                   "Ljava/util/List;Ljava/util/List;Ljava/util/List;)Z")


def disassemble(jdk: Path, jar: Path, target: str) -> str:
    return subprocess.run(
        [str(jdk / "bin/javap.exe"), "-p", "-s", "-c", "-classpath", str(jar), target],
        check=True, capture_output=True, text=True,
    ).stdout


def check_native_placements(jdk: Path, jar: Path) -> None:
    with tempfile.TemporaryDirectory(prefix="td-streams-aquatic-") as directory:
        core = Path(directory) / "core.jar"
        with zipfile.ZipFile(jar) as archive:
            member = [name for name in archive.namelist()
                      if name.rsplit("/", 1)[-1] == "ReflowingCore-1.21.1-neoforge-3.0.0-pre218.jar"]
            if len(member) != 1:
                raise AssertionError("expected exactly one Streams pre218 core")
            core.write_bytes(archive.read(member[0]))

        direct = method_for_descriptor(disassemble(jdk, core, DIRECT), DIRECT_DESCRIPTOR)
        assert direct.count("DoublePlantBlock.placeAt") == 1, "tall write moved"
        assert direct.count("WorldGenLevel.setBlock") == 1, "short write moved"
        assert direct.index("Blocks.TALL_SEAGRASS") < direct.index("DoublePlantBlock.placeAt")
        assert direct.index("Blocks.SEAGRASS") < direct.index("WorldGenLevel.setBlock")
        bank_class = disassemble(jdk, core, BANK)
        bank = method_for_descriptor(bank_class, BANK_DESCRIPTOR)
        assert bank_class.count("proprietary1:" + BANK_DESCRIPTOR) == 2, "bank template callers changed"
        assert bank.count("WorldGenLevel.setBlock") == 3, "bank template writer changed"
        assert bank.count("BlockState.canSurvive") == 1, "bank template validation changed"

        with zipfile.ZipFile(core) as archive:
            folder = "data/streamsreflowing/worldgen/configured_feature/"
            for size in ("short", "tall"):
                for variant in ("01", "02"):
                    template = json.loads(archive.read(f"{folder}bank_seagrass_{size}_{variant}.json"))
                    assert template["type"] == "streamsreflowing:bank_template", "plant template type"
                    assert template["config"]["place_in_water"], "plant template bypasses wet placement"
                    assert template["config"]["intact"], "plant template bypasses intact placement"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path, help="Streams Reflowing 3.0.0-pre218 JAR")
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    check_native_placements(find_jdk(args.java_home), args.jar.resolve())
    config = ROOT / "neoforge/src/main/resources/terrain-diffusion-mc.neoforge.mixins.json"
    mixins = json.loads(config.read_text(encoding="utf-8"))["mixins"]
    assert "StreamsSeagrassFeature300Mixin" in mixins
    assert "StreamsBankSeagrass300Mixin" in mixins
    print("Streams 3.0.0-pre218 seagrass: direct and wet bank-template paths matched")


if __name__ == "__main__":
    main()
