"""Check TD cave data and feature ordering against the cached vanilla 1.21.1 registries."""
from graphlib import TopologicalSorter
import json
from pathlib import Path
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
DATA = ROOT / "common/src/main/resources/data"
TD = "terrain-diffusion-mc"
CAVES = DATA / TD / "worldgen/biome/cave"
VANILLA = ROOT / ".gradle/caches/neoformruntime/artifacts/minecraft_1.21.1_client.jar"


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


class CaveDataTest(unittest.TestCase):
    def test_gates(self):
        tag = f"#{TD}:subterranean"
        ids = {f"{TD}:cave/{p.stem}" for p in CAVES.glob("*.json")}
        self.assertEqual(len(ids), 6)
        self.assertEqual(ids, set(read(DATA / TD / "tags/worldgen/biome/subterranean.json")["values"]))
        for ns, target in [("c", "is_cave"), ("minecraft", "is_overworld"),
                           ("minecraft", "has_structure/mineshaft"), ("minecraft", "has_structure/trial_chambers")]:
            body = read(DATA / ns / f"tags/worldgen/biome/{target}.json")
            self.assertFalse(body["replace"])
            self.assertIn(tag, body["values"])
        for path in (DATA / "minecraft/tags/worldgen/biome/has_structure").glob("village*.json"):
            self.assertFalse((ids | {tag}).intersection(read(path)["values"]))
        for path in CAVES.glob("*.json"):
            body = read(path)
            self.assertNotIn("terralith:", json.dumps(body))
            self.assertIn("minecraft:ore_coal_lower", body["features"][6])
            self.assertIn("minecraft:ore_diamond_buried", body["features"][6])
            self.assertEqual(path.stem == "fungal", f"{TD}:cave_fungi" in body["features"][9])
        fungi = read(DATA / TD / "worldgen/placed_feature/cave_fungi.json")["placement"]
        self.assertEqual("minecraft:biome", fungi[-1]["type"])
        self.assertEqual({"minecraft:cave_air", "minecraft:air"}, set(fungi[-2]["predicate"]["blocks"]))

    @unittest.skipUnless(VANILLA.exists(), "Optional cached vanilla data is unavailable")
    def test_vanilla_features(self):
        graph = TopologicalSorter()
        with ZipFile(VANILLA) as jar:
            registry = set(jar.namelist())
            biomes = [json.loads(jar.read(n)) for n in registry
                      if n.startswith("data/minecraft/worldgen/biome/") and n.endswith(".json")]
            biomes += [read(p) for p in (DATA / TD / "worldgen/biome").rglob("*.json")]
            for biome in biomes:
                previous = None
                for step, placements in enumerate(biome["features"]):
                    for feature in placements:
                        ns, name = feature.split(":")
                        if ns == "minecraft":
                            self.assertIn(f"data/minecraft/worldgen/placed_feature/{name}.json", registry)
                        else:
                            self.assertTrue((DATA / ns / f"worldgen/placed_feature/{name}.json").exists(), feature)
                        current = (step, feature)
                        if previous:
                            graph.add(current, previous)
                        previous = current
        tuple(graph.static_order())


if __name__ == "__main__":
    unittest.main()
