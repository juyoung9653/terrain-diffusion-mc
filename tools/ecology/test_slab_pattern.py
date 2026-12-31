import unittest
from unittest.mock import Mock

from tools.ecology.inspect_slab_pattern import count, measure


class SlabPatternTest(unittest.TestCase):
    def test_overlapping_checks_in_both_directions(self):
        checks = [[(x + z) % 2 == 0 for x in range(3)] for z in range(3)]
        self.assertEqual(count(checks), {"columns": 5, "diagonal2x2": 4, "isolated": 1, "checker3x3": 1})
        self.assertEqual(count([[True, False], [True, False]])["diagonal2x2"], 0)

    def test_four_by_four_contains_four_overlapping_checkerboards(self):
        grid = [[(x + z) % 2 == 1 for x in range(4)] for z in range(4)]
        self.assertEqual(count(grid)["checker3x3"], 4)

    def test_broken_corner_keeps_only_partial_checks(self):
        grid = [[(x + z) % 2 == 1 for x in range(3)] for z in range(3)]
        grid[0][0] = True
        self.assertEqual(count(grid)["diagonal2x2"], 3)
        self.assertEqual(count(grid)["checker3x3"], 0)

    def test_grass_steps_are_distinct_from_turf_and_plants(self):
        reader = Mock()
        reader.column.side_effect = lambda x, z: (
            90, "terrain_slabs:grass_slab" if (x + z) % 2 else "minecraft:grass_block",
            "minecraft:short_grass" if x % 2 else "", "terrain-diffusion-mc:ecology/temperate_grassland")
        report = measure(reader, 430, -570, 6, 1)
        self.assertEqual(report["grassSlabs"]["diagonal2x2"], 9)
        self.assertEqual(report["allTurf"]["columns"], 16)
        self.assertEqual(report["allTurf"]["diagonal2x2"], 0)
        self.assertEqual(report["groundPlants"]["diagonal2x2"], 0)

    def test_missing_coverage_is_not_empty_terrain(self):
        reader = Mock()
        reader.column.return_value = None
        with self.assertRaisesRegex(ValueError, "634, -520"):
            measure(reader, 634, -520, 16, 0)
