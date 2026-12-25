"""Offline semantics for saved river and marsh comparisons."""
import unittest
from pathlib import Path
from unittest.mock import patch

import stream_wetland_check as check


class Blocks:
    def __init__(self, states):
        self.states = states

    def state(self, x, y, z):
        return self.states.get((x, y, z), ("minecraft:air", False))


class WetlandCheckTest(unittest.TestCase):
    def test_below_sea_stream_keeps_its_floor_even_below_the_survey_limit(self):
        blocks = Blocks({(0, 62, 0): ("streamsreflowing:stream", False),
                         (0, 61, 0): ("minecraft:water", True),
                         (0, 60, 0): ("minecraft:water", True),
                         (0, 59, 0): ("minecraft:grass_block", False)})
        self.assertEqual(check.column(blocks, 0, 0, 60, 100), (62, 59, "minecraft:grass_block"))
        self.assertIsNone(check.column(blocks, 0, 0, 63, 100))
        del blocks.states[0, 62, 0], blocks.states[0, 61, 0]
        self.assertEqual(check.column(blocks, 0, 0, 60, 100), (60, 59, "minecraft:grass_block"))

    def test_stream_and_plant_share_water_but_slab_is_bottom(self):
        blocks = Blocks({(0, 67, 0): ("streamsreflowing:stream", False),
                         (0, 66, 0): ("minecraft:seagrass", True),
                         (0, 65, 0): ("terrain_slabs:mud_slab", True),
                         (0, 64, 0): ("minecraft:grass_block", False)})
        self.assertEqual(check.column(blocks, 0, 0, 63, 72), (67, 65, "terrain_slabs:mud_slab"))
        blocks.states[0, 65, 0] = ("minecraft:water", True)
        self.assertEqual(check.column(blocks, 0, 0, 63, 72), (67, 64, "minecraft:grass_block"))

    def test_only_dry_single_rim_with_one_block_difference_is_counted(self):
        blocks = Blocks({(0, 67, 0): ("minecraft:mud", False),
                         (0, 68, 0): ("minecraft:sugar_cane", False)})
        cells = {(0, 0): None, (-1, 0): (66, 65, "mud"), (1, 0): (67, 66, "mud")}
        self.assertEqual(check.dividers(blocks, cells), {(0, 67, 0)})
        cells[1, 0] = (66, 65, "mud")
        self.assertFalse(check.dividers(blocks, cells))
        cells[1, 0] = (67, 66, "mud")
        cells[0, 0] = (67, 66, "mud")
        self.assertFalse(check.dividers(blocks, cells))

    def test_client_checks_neither_claim_ticks_nor_equate_dried_grass_with_a_wet_fix(self):
        current = ({}, {(1, 0): None, (2, 0): (66, 64, "mud")}, set(), set())
        old = ({}, {(1, 0): (66, 64, "grass"), (2, 0): (66, 64, "grass")},
               {(1, 64, 0), (2, 64, 0)}, set())
        with patch.object(check, "identity", return_value=(-1779240819789092559, 1)), \
                patch.object(check, "scan", side_effect=[current, old]):
            result = check.check(Path("new"), Path("old"), "reedMarsh")
        self.assertIsNone(result["settledTicks"])
        self.assertEqual(result["minimumWaterY"], 60)
        self.assertEqual(result["sameCoordinates"]["formerGrassBeds"], 2)
        self.assertEqual(result["sameCoordinates"]["formerGrassStillWet"], 1)
        self.assertEqual(result["sameCoordinates"]["waterLost"], 1)

    def test_unrelated_seed_rejected_before_client_scan(self):
        with patch.object(check, "identity", return_value=(42, 1)), self.assertRaisesRegex(ValueError, "seed"):
            check.check(Path("other"), site="swampContact")


if __name__ == "__main__":
    unittest.main()
