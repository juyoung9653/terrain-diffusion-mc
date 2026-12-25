"""Offline river input selection tests using only synthetic workspaces."""
import gzip
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from river_impact import river_inputs


JAVA = "src/main/java/com/github/xandergos/terraindiffusionmc/"
ECO = "common/" + JAVA + "world/ecology/"
TD = "src/main/resources/data/terrain-diffusion-mc/"


class RiverInputsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def put(self, name, value="first"):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes((value if isinstance(value, str) else json.dumps(value)).encode())

    def test_unknown_and_shared_inputs_count_including_additions_and_removals(self):
        paths = [
            "common/" + JAVA + "pipeline/Climate.java", "common/" + JAVA + "world/HeightConverter.java",
            "common/" + JAVA + "config/TerrainDiffusionConfig.java", "gradle.properties",
            "common/src/main/resources/models/decoder.onnx", "common/src/main/native/ecology/src/lib.rs",
            "common/" + TD + "worldgen/noise_settings/terrain_diffusion.json",
            "common/src/generated/resources/data/minecraft/worldgen/noise/sample.json",
            "neoforge/" + JAVA + "compat/streams/StreamsRiverBanks.java",
            "neoforge/" + JAVA + "compat/greeneries/NewRule.java",
            "neoforge/" + JAVA + "compat/terrainslabs/TerrainSlabGenerationBridge.java",
            ECO + "EcoSurfaceFeature.java", ECO + "WetlandPoolPlanner.java", ECO + "SubmergedPlantPolicy.java",
            ECO + "CoastalSubstrate.java", ECO + "EcoTreesFeature.java", ECO + "ShoreTurfPolicy.java",
        ]
        for name in paths:
            self.put(name)
        first = river_inputs(self.root)
        self.assertEqual(first, dict.fromkeys(paths, hashlib.sha256(b"first").hexdigest()))
        self.put(paths[0], "second")
        (self.root / paths[1]).unlink()
        now = river_inputs(self.root)
        self.assertNotIn(paths[1], now)
        self.assertNotEqual(first[paths[0]], now[paths[0]])

    def test_above_water_plants_and_presentation_only(self):
        for name in (
                "README.md", "tools/test_example.py", "common/src/test/java/Test.java",
                "common/src/main/resources/assets/terrain-diffusion-mc/lang/ko_kr.json",
                "common/" + JAVA.replace("/main/", "/client/") + "client/render/Map.java",
                "common/" + JAVA + "world/FastLocateCommand.java",
                "neoforge/" + JAVA + "compat/preview/WorldPreviewScheduler.java",
                "neoforge/" + JAVA + "compat/memory/VoxyMemoryBudget.java",
                "neoforge/" + JAVA + "compat/greeneries/GreeneriesPlacementGuard.java",
                "neoforge/" + JAVA + "compat/lush/LushVegetationPlacementScope.java",
                "neoforge/" + JAVA + "mixin/NativePlantColumnFeatureMixin.java",
                ECO + "NativePlantHabitat.java", ECO + "PlantHabitat.java", ECO + "EcoGroundcoverFeature.java",
                ECO + "Understory.java", ECO + "EcoWetlandGroundcoverFeature.java"):
            self.put(name, "level.getFluidState(water).is(Fluids.WATER)")
        self.assertEqual(river_inputs(self.root), {})
        for state in ("WATER", "SAND", "SEAGRASS"):
            name = ECO + "EcoWetlandGroundcoverFeature.java"
            self.put(name, f"level.setBlock(pos, Blocks.{state}.defaultBlockState(), 2)")
            self.assertIn(name, river_inputs(self.root))

    def test_biome_color_and_land_plants_do_not_mask_water_or_stage_changes(self):
        name = "common/" + TD + "worldgen/biome/ecology/steppe.json"
        biome = {"temperature": 0.7, "effects": {"grass_color": 1}, "features": [
            ["minecraft:spring_water"], ["terrain-diffusion-mc:eco_groundcover"]]}
        self.put(name, biome)
        first = river_inputs(self.root)
        biome["effects"]["grass_color"] = 2
        biome["features"][1] = ["minecraft:flower_default"]
        self.put(name, biome)
        self.assertEqual(first, river_inputs(self.root))
        for replacement in ({"temperature": 0.5}, {"noise": "new"}, {"features": [[], ["minecraft:spring_water"]]},
                            {"features": [["minecraft:spring_water"], ["minecraft:seagrass_river"]]},
                            {"features": [["minecraft:spring_water"], ["example:unknown"]]}):
            self.put(name, biome | replacement)
            self.assertNotEqual(first, river_inputs(self.root))
        self.put(name, "{")
        self.assertIn(name, river_inputs(self.root))

    def test_plant_modifiers_tags_and_features_are_checked_by_contents(self):
        prefix = "neoforge/" + TD
        modifier = prefix + "neoforge/biome_modifier/greeneries_native/steppe.json"
        placed = prefix + "worldgen/placed_feature/greeneries_native/flower_swamp.json"
        tag = prefix + "tags/worldgen/placed_feature/ecology_habitats/grapes.json"
        self.put(modifier, {"type": "terrain-diffusion-mc:greeneries_native_vegetation",
                            "features": ["terrain-diffusion-mc:greeneries_native/flower_swamp"]})
        self.put(placed, {"feature": "minecraft:flower_swamp"})
        self.put(tag, {"values": [{"id": "vinery:red_grape_bush_chance", "required": False}]})
        self.put(prefix + "neoforge/biome_modifier/ecology_habitats/limit_wild_tomatoes.json",
                 {"type": "neoforge:remove_features", "features": "#terrain-diffusion-mc:ecology_habitats/wild_tomatoes"})
        self.assertEqual(river_inputs(self.root), {})
        self.put(modifier, {"type": "terrain-diffusion-mc:greeneries_native_vegetation",
                            "features": ["minecraft:flower_swamp", "minecraft:kelp"]})
        self.put(placed, {"feature": "minecraft:seagrass"})
        self.put(tag, {"values": ["example:unknown"]})
        self.assertEqual(set(river_inputs(self.root)), {modifier, placed, tag})

    def test_mixed_mixin_registrations(self):
        name = "neoforge/src/main/resources/terrain-diffusion-mc.neoforge.mixins.json"
        data = {"package": "com.github.xandergos.terraindiffusionmc.mixin", "mixins": ["StreamsRiverBanksMixin"]}
        self.put(name, data)
        first = river_inputs(self.root)
        data["mixins"].extend(["NativePlantColumnFeatureMixin", "LushMushroomScatterFeatureMixin"])
        self.put(name, data)
        self.assertEqual(first, river_inputs(self.root))
        data["mixins"].append("StreamsSeagrassFeatureMixin")
        self.put(name, data)
        self.assertNotEqual(first, river_inputs(self.root))

    def test_wildlife_map_and_pack_description_are_separate_from_generation_settings(self):
        for name in ("neoforge/src/main/resources/compat/td_naturalist_habitats/data/naturalist/tags/worldgen/biome/has_bass.json",
                     "common/src/main/resources/native/lz4_flex-LICENSE.txt",
                     "common/" + JAVA + "explorer/ExplorerServer.java",
                     "common/" + JAVA.replace("/main/", "/client/") + "client/StructurePlacementSettingsScreen.java"):
            self.put(name)
        self.assertEqual(river_inputs(self.root), {})
        pack = "common/src/main/resources/pack.mcmeta"
        self.put(pack, {"pack": {"description": "one", "pack_format": 34}})
        first = river_inputs(self.root)
        self.put(pack, {"pack": {"description": "two", "pack_format": 34}})
        self.assertEqual(first, river_inputs(self.root))
        self.put(pack, {"pack": {"description": "two", "pack_format": 48}})
        self.assertNotEqual(first, river_inputs(self.root))

    def test_only_checked_dry_decorations_are_omitted(self):
        folder = "common/" + TD + "structure/basic_village/plains/"
        def template(name, block):
            self.put(folder + name)
            # One compound in the palette list, with a single string field.
            raw = (b"\x0a\0\0\x09\0\x07palette\x0a\0\0\0\x01\x08\0\x04Name"
                   + len(block).to_bytes(2, "big") + block + b"\0\0")
            (self.root / folder / name).write_bytes(gzip.compress(raw))
        lamp = "plains_lamp_1.nbt"
        template(lamp, b"minecraft:torch")
        template("animals/sheep.nbt", b"minecraft:jigsaw")
        self.assertEqual(river_inputs(self.root), {})
        for block in (b"minecraft:water", b"minecraft:sand", b"example:unknown"):
            template(lamp, block)
            self.assertIn(folder + lamp, river_inputs(self.root))
        template("streets/bridge.nbt", b"minecraft:torch")
        template("houses/foundation.nbt", b"minecraft:cobblestone")
        self.put(folder + lamp, "invalid")
        self.assertEqual(len(river_inputs(self.root)), 3)


if __name__ == "__main__":
    unittest.main()
