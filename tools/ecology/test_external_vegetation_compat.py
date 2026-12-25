"""Check the scoped removal rules against the installed vegetation adders."""

import json
import os
from pathlib import Path
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[2]
COMMON = ROOT / "common/src/main/resources/data"
NEOFORGE = ROOT / "neoforge/src/main/resources/data"
MODS = Path(os.environ.get("APPDATA", "")) / "PrismLauncher/instances/1.21.1 neoforge rpg/minecraft/mods"
NAMESPACE = "terrain-diffusion-mc"
GROUPS = {
    "grapes": {"vinery:red_grape_bush_chance", "vinery:white_grape_bush_chance"},
    "taiga_grapes": {"vinery:taiga_red_grape_bush_chance", "vinery:taiga_white_grape_bush_chance"},
    "wild_tomatoes": {"farmersdelight:patch_wild_tomatoes"},
    "wild_flax": {"supplementaries:wild_flax"},
}


def load(path):
    return json.loads(path.read_bytes())


def td_biome(name):
    return f"{NAMESPACE}:ecology/{name}"


def biome_tag(root, namespace, tag):
    return set(load(root / namespace / f"tags/worldgen/biome/{tag}.json")["values"])


class ExternalVegetationCompatibilityTest(unittest.TestCase):
    def setUp(self):
        self.ecology = biome_tag(NEOFORGE, NAMESPACE, "ecology")
        self.rules = {
            group: load(NEOFORGE / NAMESPACE / f"neoforge/biome_modifier/ecology_habitats/limit_{group}.json")
            for group in GROUPS
        }

    def allowed(self, group):
        selector = self.rules[group]["biomes"]
        self.assertEqual("neoforge:and", selector["type"])
        scope, exception = selector["values"]
        self.assertEqual(f"#{NAMESPACE}:ecology", scope)
        self.assertEqual("neoforge:not", exception["type"])
        return set(exception["value"])

    def installed_mod(self, pattern):
        path = next(MODS.glob(pattern), None)
        if path is None:
            self.skipTest(f"Installed mod matching {pattern} is unavailable")
        return zipfile.ZipFile(path)

    def test_narrow_vegetation_step_and_optional_feature_tags(self):
        self.assertEqual(23, len(self.ecology))
        for group, features in GROUPS.items():
            with self.subTest(group=group):
                rule = self.rules[group]
                self.assertEqual("neoforge:remove_features", rule["type"])
                self.assertEqual("vegetal_decoration", rule["steps"])
                self.assertEqual(f"#{NAMESPACE}:ecology_habitats/{group}", rule["features"])
                tag = load(NEOFORGE / NAMESPACE / f"tags/worldgen/placed_feature/ecology_habitats/{group}.json")
                self.assertFalse(tag["replace"])
                self.assertEqual(features, {entry["id"] for entry in tag["values"]})
                self.assertTrue(all(entry["required"] is False for entry in tag["values"]))
                allowed = self.allowed(group)
                self.assertTrue(allowed and allowed < self.ecology)
                removed = self.ecology - allowed
                self.assertTrue({td_biome("desert"), td_biome("alpine_tundra"),
                                 td_biome("glacial_highlands"), td_biome("snowy_tundra")} <= removed)
                self.assertTrue(removed.isdisjoint({"minecraft:plains", "minecraft:desert", "terralith:alpine_grove"}))

    def test_installed_vinery_colors_keep_native_forest_and_taiga_sites(self):
        mountain = biome_tag(COMMON, "minecraft", "is_mountain")
        self.assertTrue({td_biome("alpine_tundra"), td_biome("glacial_highlands")} <= mountain)
        with self.installed_mod("letsdo-vinery-neoforge-*.jar") as jar:
            for group, habitat, native_ids in (
                ("grapes", "forest", ("add_red_grape", "add_white_grape")),
                ("taiga_grapes", "taiga", ("add_taiga_red_grape", "add_taiga_white_grape")),
            ):
                with self.subTest(group=group):
                    features = set()
                    for modifier_id in native_ids:
                        data = json.loads(jar.read(f"data/vinery/neoforge/biome_modifier/{modifier_id}.json"))
                        self.assertEqual("neoforge:add_features", data["type"])
                        self.assertEqual("vegetal_decoration", data["step"])
                        tag = data["biomes"].removeprefix("#vinery:")
                        values = json.loads(jar.read(f"data/vinery/tags/worldgen/biome/{tag}.json"))["values"]
                        self.assertIn("#minecraft:is_mountain", values)
                        self.assertIn(f"#minecraft:is_{habitat}", values)
                        features.add(data["features"])
                    self.assertEqual(GROUPS[group], features)
                    self.assertTrue(self.allowed(group) <= biome_tag(COMMON, "minecraft", f"is_{habitat}"))

    def test_installed_wild_tomatoes_and_flax_keep_native_positive_sites(self):
        with self.installed_mod("FarmersDelight-*.jar") as jar:
            tomatoes = json.loads(jar.read("data/farmersdelight/neoforge/biome_modifier/wild_tomatoes.json"))
            self.assertEqual(GROUPS["wild_tomatoes"], {tomatoes["features"]})
            self.assertEqual("vegetal_decoration", tomatoes["step"])
            self.assertEqual("#c:is_hot/overworld", tomatoes["allowed_biomes"])
            self.assertEqual("#c:is_wet", tomatoes["denied_biomes"])
            hot = biome_tag(NEOFORGE, "c", "is_hot/overworld")
            self.assertTrue(self.allowed("wild_tomatoes") <= hot)
            self.assertIn(td_biome("desert"), hot)
        with self.installed_mod("supplementaries-*.jar") as jar:
            flax = json.loads(jar.read("data/supplementaries/neoforge/biome_modifier/wild_flax.json"))
            self.assertEqual(GROUPS["wild_flax"], {flax["features"]})
            self.assertEqual("vegetal_decoration", flax["step"])
            self.assertEqual("#supplementaries:has_wild_flax", flax["biomes"])
            tag = json.loads(jar.read("data/supplementaries/tags/worldgen/biome/has_wild_flax.json"))
            self.assertIn("#minecraft:is_overworld", {entry["id"] for entry in tag["values"]})
            self.assertTrue(self.allowed("wild_flax") <= biome_tag(COMMON, "minecraft", "is_overworld"))


if __name__ == "__main__":
    unittest.main()
