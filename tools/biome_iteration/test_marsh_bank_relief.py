import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))

from marsh_bank_relief import (is_soil, is_soft, is_water, longest_runs,
                               transverse, visible_soil_top, water_surface)


class MarshBankReliefTest(unittest.TestCase):
    def test_foliage_is_not_ground_or_soil(self) -> None:
        self.assertTrue(is_soft(("minecraft:oak_leaves", False)))
        self.assertFalse(is_soil(("minecraft:oak_leaves", False)))
        self.assertTrue(is_soil(("minecraft:mud", False)))

    def test_waterlogged_plant_is_not_fluid_surface(self) -> None:
        self.assertFalse(is_water(("minecraft:seagrass", True)))
        states = {66: ("minecraft:water", False), 67: ("minecraft:seagrass", True)}
        self.assertEqual(66, water_surface(states))
        self.assertIsNone(water_surface({66: ("minecraft:stone", True), 67: ("minecraft:air", False)}))
        self.assertIsNone(water_surface({66: ("minecraft:water", False), 67: ("minecraft:air", False),
                                         68: ("minecraft:dirt", False)}))

    def test_visible_soil_rejects_slab_and_solid_cap(self) -> None:
        slabbed = {67: ("minecraft:dirt", False), 68: ("terrain_slabs:grass_slab", False),
                   69: ("minecraft:air", False)}
        roofed = {67: ("minecraft:mud", False), 68: ("minecraft:oak_log", False),
                  69: ("minecraft:air", False)}
        open_soil = {67: ("minecraft:mud", False), 68: ("minecraft:short_grass", False),
                     69: ("minecraft:air", False)}
        self.assertIsNone(visible_soil_top(slabbed, 67, 69))
        self.assertIsNone(visible_soil_top(roofed, 67, 69))
        self.assertEqual(67, visible_soil_top(open_soil, 67, 69))

    def test_transverse_trough_needs_to_reach_pond_lip(self) -> None:
        class World:
            def __init__(self, trough_y: int) -> None:
                self.trough_y = trough_y
            def state(self, x: int, y: int, z: int):
                if z != 0:
                    return ("minecraft:air", False)
                if x == 5 and y == 69:
                    return ("minecraft:water", False)
                tops = {3: self.trough_y, 4: 69}
                if x in tops and 60 <= y <= tops[x]:
                    return ("minecraft:mud", False)
                return ("minecraft:air", False)
        spec = {"z": 0, "x0": 3, "x1": 5, "troughX": 3, "lipX": 4, "pondX": 5}
        self.assertFalse(transverse(World(67), "synthetic", spec)["trough"]["passes"])
        self.assertTrue(transverse(World(68), "synthetic", spec)["trough"]["passes"])

    def test_long_runs_need_two_cells_and_do_not_join_gap(self) -> None:
        points = {(4, 2), (4, 3), (4, 5), (4, 6), (4, 7)}
        self.assertEqual([
            {"axis": "northSouth", "fixed": 4, "from": 2, "to": 3, "length": 2},
            {"axis": "northSouth", "fixed": 4, "from": 5, "to": 7, "length": 3},
        ], longest_runs(points, "northSouth"))


if __name__ == "__main__":
    unittest.main()
