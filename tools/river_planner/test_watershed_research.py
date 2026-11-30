import unittest
from saved_village_road import search
from watershed_fields import basin_classification
from flow_overlay import observation


class WatershedResearchTest(unittest.TestCase):
    def test_playa_and_supplied_controls(self):
        side = 13

        def basin(moisture, wet=False, inlet=False, near_edge=False):
            data = []
            offset = 1 if near_edge else 5
            for z in range(side):
                for x in range(side):
                    inside = offset <= x < offset + 3 and 5 <= z < 8
                    data.append(
                        (
                            3 if inside else 8,
                            moisture,
                            inside and wet,
                            inside and inlet,
                            False,
                            None,
                        )
                    )
            return basin_classification(side, side, data, [[] for r in data], 2)[0][
                "label"
            ]

        self.assertEqual(basin(0.10), "dry_playa_candidate")
        self.assertEqual(basin(0.5), "inland_lake_candidate")
        self.assertEqual(basin(0.10, wet=True), "retain_native_water")
        self.assertEqual(basin(0.10, inlet=True), "retain_connected_inflow")
        self.assertEqual(basin(0.10, near_edge=True), "unknown_halo")

    def test_saved_road_checks_every_intermediate_block(self):
        def cell(x, z):
            if not (0 <= x <= 12 and 0 <= z <= 4):
                return None
            if x == 6 and z != 4:
                return None
            return (20, 1.0)

        result = search([(0, 0)], [(12, 0)], cell, 80)
        self.assertEqual(result["status"], "connected")
        self.assertEqual(result["lengthBlocks"], 20)
        self.assertEqual(result["waterCrossings"], 0)
        self.assertEqual(
            search([(0, 0)], [(12, 0)], cell, 1)["status"], "budget_exhausted"
        )

    def test_no_interpolation_across_unmeasured_flow_cells(self):
        points = {(-3, 2): ("flow", 0.6, 0.8)}
        self.assertEqual(observation(points, -2.1, 2.2)["block"], (-3, 2))
        self.assertAlmostEqual(
            observation(points, -2.1, 2.2, 0.6, 0.8, 2)["directionCosine"], 1.0
        )
        self.assertAlmostEqual(
            observation(points, -2.1, 2.2, 0.6, 0.8, 2)["entityBlocksPerTick"], 0.5
        )
        self.assertEqual(observation(points, -1.99, 2.0)["status"], "not_sampled")


if __name__ == "__main__":
    unittest.main()
