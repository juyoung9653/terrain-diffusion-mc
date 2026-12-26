import importlib.util
from graphlib import CycleError
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZIP_DEFLATED, ZipFile


MODULE = Path(__file__).with_name("generate_biomes.py")
SPEC = importlib.util.spec_from_file_location("generate_biomes", MODULE)
GENERATOR = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GENERATOR)


class GenerateEcologyBiomeTests(unittest.TestCase):
    def test_steppe_keeps_plain_grass_generation(self):
        self.assertEqual(("plains", "plains", .7), GENERATOR.SPECS["steppe"])

    def test_wetlands_keep_environment_tags_without_inheriting_source_structures(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            vanilla = root / "vanilla.jar"
            self._write_fixture(vanilla)
            output = root / "out"
            structure_path = output / "data/minecraft/tags/worldgen/biome/has_structure/swamp_hut.json"
            structure_path.parent.mkdir(parents=True)
            structure_path.write_text(json.dumps({"replace": False, "values": [
                "minecraft:swamp", "terrain-diffusion-mc:ecology/reed_marsh"]}))
            GENERATOR.generate(vanilla, output)
            structure = json.loads(structure_path.read_text())
            self.assertNotIn("terrain-diffusion-mc:ecology/reed_marsh", structure["values"])
            self.assertNotIn("terrain-diffusion-mc:ecology/freshwater_swamp", structure["values"])
            environment = json.loads((output / "data/minecraft/tags/worldgen/biome"
                                      / "is_overworld.json").read_text())
            self.assertIn("terrain-diffusion-mc:ecology/mangrove_swamp", environment["values"])

    def test_native_patches_follow_habitat_instead_of_the_source_biome(self):
        palettes = GENERATOR.NATIVE_GROUNDCOVER
        self.assertEqual(GENERATOR.SPECS.keys(), palettes.keys())
        self.assertEqual((), palettes["glacial_highlands"])
        for name in ("snowy_tundra", "alpine_tundra"):
            self.assertEqual(("patch_grass_badlands",), palettes[name])
        self.assertEqual(("patch_dead_bush_2", "patch_cactus_desert"), palettes["desert"])
        self.assertEqual(("flower_default", "patch_grass_badlands"), palettes["cold_grassland"])
        self.assertIn("flower_plains", palettes["temperate_grassland"])
        self.assertNotIn("forest_flowers", palettes["temperate_grassland"])
        self.assertIn("forest_flowers", palettes["temperate_forest"])
        self.assertIn("patch_berry_common", palettes["boreal_forest"])
        self.assertNotIn("patch_large_fern", palettes["snowy_boreal_forest"])
        self.assertIn("patch_berry_rare", palettes["snowy_boreal_forest"])
        self.assertTrue(set(GENERATOR.LEGACY_NATIVE_PLACEMENTS).isdisjoint(set().union(*palettes.values())))
        for feature, allowed in {
            "patch_pumpkin": {"temperate_woodland", "temperate_grassland"},
            "patch_sugar_cane": {"tropical_forest"},
            "bamboo_light": {"tropical_forest"},
            "vines": {"tropical_forest"},
            "patch_melon_sparse": {"tropical_woodland"},
            "patch_cactus_desert": {"desert"},
            "flower_swamp": {"freshwater_swamp"},
        }.items():
            self.assertEqual(allowed, {name for name, paths in palettes.items() if feature in paths}, feature)
        for name in ("dry_grassland", "dry_woodland", "steppe", "temperate_grassland"):
            self.assertFalse(any("mushroom" in path or "berry" in path for path in palettes[name]), name)

    def test_native_route_is_conditional_and_preserves_selected_placements(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            vanilla = root / "vanilla.jar"
            self._write_fixture(vanilla)
            output, neo = root / "out", root / "neo"
            modifiers = neo / "data/terrain-diffusion-mc/neoforge/biome_modifier/greeneries_native"
            modifiers.mkdir(parents=True)
            (modifiers / "glacial_highlands.json").write_text('{"features":["old:pumpkin"]}')
            GENERATOR.generate(vanilla, output, neo)
            first = {p.relative_to(neo): p.read_bytes() for p in neo.rglob("*.json")}
            GENERATOR.generate(vanilla, output, neo)
            self.assertEqual(first, {p.relative_to(neo): p.read_bytes() for p in neo.rglob("*.json")})
            conditions = [{"type": "neoforge:mod_loaded", "modid": "greeneries"}]
            for name in GENERATOR.SPECS:
                data = json.loads((modifiers / f"{name}.json").read_text())
                self.assertEqual(conditions, data["neoforge:conditions"])
                self.assertEqual("terrain-diffusion-mc:greeneries_native_vegetation", data["type"])
                self.assertEqual("terrain-diffusion-mc:ecology/" + name, data["biomes"])
                expected_native = ["terrain-diffusion-mc:greeneries_native/" + path
                                   for path in GENERATOR.NATIVE_GROUNDCOVER[name]]
                self.assertEqual(expected_native, data["features"])
                common = output / f"data/terrain-diffusion-mc/worldgen/biome/ecology/{name}.json"
                self.assertEqual(GENERATOR.VEGETAL_FEATURES, json.loads(common.read_text())["features"][9])
            removal = json.loads((modifiers / "remove_climate_groundcover.json").read_text())
            self.assertEqual(conditions, removal["neoforge:conditions"])
            self.assertEqual("neoforge:remove_features", removal["type"])
            self.assertEqual("terrain-diffusion-mc:eco_groundcover", removal["features"])
            shipped = GENERATOR.ROOT / "neoforge/src/main/resources"
            for directory in (modifiers, neo / "data/terrain-diffusion-mc/worldgen/placed_feature/greeneries_native"):
                self.assertEqual({p.name for p in directory.glob("*.json")},
                                 {p.name for p in (shipped / directory.relative_to(neo)).glob("*.json")})
            for path in modifiers.glob("*.json"):
                self.assertEqual(json.loads(path.read_text()), json.loads((shipped / path.relative_to(neo)).read_text()))
            with ZipFile(vanilla) as jar:
                for path in (neo / "data/terrain-diffusion-mc/worldgen/placed_feature/greeneries_native").glob("*.json"):
                    self.assertEqual(json.loads(jar.read(f"data/minecraft/worldgen/placed_feature/{path.name}")),
                                     json.loads(path.read_text()))

    def test_invalid_native_lists_fail_before_writing_any_resources(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            vanilla = root / "vanilla.jar"
            self._write_fixture(vanilla)
            for paths, error in (
                (("patch_pumpkin", "patch_pumpkin"), ValueError),
                (("patch_pumpkin", "flower_plains"), CycleError),
                (("trees_chain",), ValueError),
                (("missing",), KeyError),
            ):
                with self.subTest(paths=paths), patch.dict(GENERATOR.NATIVE_GROUNDCOVER, desert=paths):
                    with self.assertRaises(error):
                        GENERATOR.generate(vanilla, root / "out", root / "neo")
                    self.assertFalse((root / "neo").exists())

    def test_generation_removes_tree_chains_and_preserves_tags_idempotently(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            vanilla = root / "vanilla.jar"
            self._write_fixture(vanilla)
            output = root / "out"
            inherited = output / "data/minecraft/tags/worldgen/biome/is_forest.json"
            inherited.parent.mkdir(parents=True)
            inherited.write_text(json.dumps({"replace": False, "values": ["example:existing", {"id": "#example:nested", "required": False}]}))
            first = GENERATOR.generate(vanilla, output)
            first_files = {path.relative_to(output): path.read_bytes()
                           for path in output.rglob("*") if path.is_file()}
            second = GENERATOR.generate(vanilla, output)
            self.assertEqual(first, second)
            self.assertEqual(first_files, {path.relative_to(output): path.read_bytes()
                                           for path in output.rglob("*") if path.is_file()})
            self.assertEqual(set(GENERATOR.SPECS), set(first))
            colors = GENERATOR.VEGETATION_COLORS
            self.assertEqual(set(colors), set(GENERATOR.SPECS))
            self.assertEqual(colors["temperate_forest"], (0x83A957, 0x6B9847))
            # The grassland strip at X664..683, Z-888 must not introduce a new
            # channel peak, including renderers that bake a single biome colour.
            for dry, middle, mild in zip(colors["dry_woodland"], colors["temperate_grassland"],
                                         colors["temperate_woodland"]):
                for shift in (16, 8, 0):
                    a, b, c = [(color >> shift) & 255 for color in (dry, middle, mild)]
                    self.assertLessEqual(min(a, c), b)
                    self.assertLessEqual(b, max(a, c))
            self.assertGreater(colors["dry_grassland"][0] >> 16, colors["cold_grassland"][0] >> 16)
            self.assertLess(colors["temperate_rainforest"][1] >> 16, colors["temperate_forest"][1] >> 16)
            shared_effects = None
            for name in GENERATOR.SPECS:
                path = output / f"data/terrain-diffusion-mc/worldgen/biome/ecology/{name}.json"
                body = json.loads(path.read_text())
                effects = body["effects"].copy()
                self.assertNotIn("grass_color_modifier", effects, name)
                shipped = GENERATOR.ROOT / "common/src/main/resources" / path.relative_to(output)
                shipped_effects = json.loads(shipped.read_text())["effects"]
                for key, expected in zip(("grass_color", "foliage_color"), colors[name]):
                    self.assertTrue(0 <= expected <= 0xFFFFFF)
                    self.assertEqual(expected, effects.pop(key), name)
                    self.assertEqual(expected, shipped_effects[key], name)
                if shared_effects is None:
                    shared_effects = effects
                self.assertEqual(shared_effects, effects, name)
                flattened = [entry for step in body["features"] for entry in step]
                self.assertNotIn("minecraft:trees_chain", flattened)
                self.assertEqual(["minecraft:ore"], body["features"][0])
                self.assertEqual(["minecraft:amethyst_geode", "terrain-diffusion-mc:eco_surface"],
                                 body["features"][2])
                self.assertEqual(["minecraft:monster_room"], body["features"][3])
                self.assertEqual(["minecraft:spring_water"], body["features"][8])
                self.assertEqual(GENERATOR.VEGETAL_FEATURES, body["features"][9])
                self.assertNotIn("minecraft:bamboo_light", flattened)
                self.assertNotIn("minecraft:vines", flattened)
                self.assertNotIn("minecraft:flowers", flattened)
                self.assertEqual(["minecraft:freeze_top_layer"], body["features"][10])
                self.assertEqual(1, body["features"][2].count("terrain-diffusion-mc:eco_surface"))
                self.assertEqual(1, body["features"][9].count("terrain-diffusion-mc:eco_trees"))
                self.assertEqual(1, body["features"][9].count("terrain-diffusion-mc:eco_groundcover"))
                self.assertTrue(first[name]["removedTreePlacements"])
            tag = json.loads(inherited.read_text())
            self.assertIn("example:existing", tag["values"])
            self.assertIn({"id": "#example:nested", "required": False}, tag["values"])
            ecology = [value for value in tag["values"] if isinstance(value, str) and value.startswith("terrain-diffusion-mc:ecology/")]
            self.assertEqual(len(ecology), len(set(ecology)))
            self.assertEqual(sum(tag in ("forest", "taiga") for _, tag, _ in GENERATOR.SPECS.values()), len(ecology))
            for feature in ("eco_groundcover", "eco_wetland_groundcover"):
                configured = json.loads((output / f"data/terrain-diffusion-mc/worldgen/configured_feature/{feature}.json").read_text())
                placed = json.loads((output / f"data/terrain-diffusion-mc/worldgen/placed_feature/{feature}.json").read_text())
                self.assertEqual({"type": "terrain-diffusion-mc:" + feature, "config": {}}, configured)
                self.assertEqual({"feature": "terrain-diffusion-mc:" + feature, "placement": []}, placed)

    def _write_fixture(self, jar):
        names = {source for source, _, _ in GENERATOR.SPECS.values()}
        with ZipFile(jar, "w", ZIP_DEFLATED) as archive:
            for name in names:
                biome = {"temperature": .5, "downfall": .5, "has_precipitation": True,
                         "effects": {"grass_color": 1, "foliage_color": 2, "grass_color_modifier": "swamp"},
                         "features": [["minecraft:ore"], [], ["minecraft:amethyst_geode"],
                                      ["minecraft:trees_chain", "minecraft:monster_room"], [], [], [], [],
                                      ["minecraft:spring_water"],
                                      ["minecraft:bamboo_light", "minecraft:vines", "minecraft:flowers",
                                       "minecraft:trees_chain"],
                                      ["minecraft:freeze_top_layer"]]}
                archive.writestr(f"data/minecraft/worldgen/biome/{name}.json", json.dumps(biome))
            archive.writestr("data/minecraft/worldgen/placed_feature/trees_chain.json", json.dumps({"feature": "minecraft:tree_config"}))
            archive.writestr("data/minecraft/worldgen/configured_feature/tree_config.json", json.dumps({"type": "minecraft:tree", "config": {}}))
            for name in sorted({"flowers"}.union(GENERATOR.LEGACY_NATIVE_PLACEMENTS,
                                                  *GENERATOR.NATIVE_GROUNDCOVER.values())):
                archive.writestr(f"data/minecraft/worldgen/placed_feature/{name}.json",
                                 json.dumps({"feature": "minecraft:" + name,
                                             "placement": [{"type": "minecraft:biome"}]}))
            archive.writestr("data/minecraft/tags/worldgen/biome/is_forest.json", json.dumps({"values": ["minecraft:forest", "minecraft:taiga"]}))
            archive.writestr("data/minecraft/tags/worldgen/biome/is_overworld.json", json.dumps({"values": ["#minecraft:is_forest", "minecraft:plains", "minecraft:mangrove_swamp"]}))
            archive.writestr("data/minecraft/tags/worldgen/biome/has_structure/swamp_hut.json",
                             json.dumps({"values": ["minecraft:swamp"]}))


if __name__ == "__main__":
    unittest.main()
