import unittest
from unittest.mock import Mock

from tools.ecology.inspect_chunk_grass import measure


class ChunkGrassTest(unittest.TestCase):
    def test_spillover_repeats_at_the_same_local_edge_across_zero(self):
        reader = Mock()
        reader.column.side_effect = lambda x, z: (
            (90, "minecraft:grass_block", "minecraft:short_grass", "") if x % 16 == 0
            else (90, "minecraft:stone", "", ""))
        reader.block.return_value = "minecraft:dirt"
        result = measure(reader, -16, -16, 32)
        zones = result["zones"]
        self.assertEqual([g["columns"] for g in zones.values()], [4*196, 4*56, 4*4])
        self.assertEqual([g["plantedOverFourDirt"] for g in zones.values()], [0, 4*14, 4*2])
        self.assertEqual([g["turf"] for g in result["localX"]], [64] + [0]*15)
        self.assertEqual([g["turf"] for g in result["distanceFromEdgeCappedAt4"]], [64, 0, 0, 0, 0])

    def test_generated_slab_dirt_is_excluded_from_soil_depth(self):
        reader = Mock()
        reader.column.side_effect = lambda x, z: (
            (91, "terrain_slabs:grass_slab", "", "") if x % 2 == 0
            else (90, "minecraft:grass_block", "", ""))
        reader.block.side_effect = lambda x, y, z: "minecraft:dirt" if y >= 87 else "minecraft:stone"
        for group in measure(reader, 0, 0, 16)["zones"].values():
            self.assertEqual(group["turf"], group["columns"])
            self.assertEqual(group["grassBlock"], group["grassSlab"])
            self.assertEqual(group["turfOverFourDirt"], 0)

    def test_partial_patches_do_not_count_as_healthy(self):
        reader = Mock()
        reader.column.return_value = None
        with self.assertRaisesRegex(ValueError, "whole chunks"):
            measure(reader, 1, 0, 16)
        with self.assertRaisesRegex(ValueError, "Missing full column"):
            measure(reader, 0, 0, 16)
