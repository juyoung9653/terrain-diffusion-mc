import unittest
from water_surface_audit import directed_faces, measure


class WaterSurfaceTest(unittest.TestCase):
    def test_directed_faces_follow_both_endpoints_and_skip_opposing_flow(self):
        heights = {(0, 0): 12, (1, 0): 10, (2, 0): 11, (1, 1): 8}
        flow = {(0, 0): (1, 0), (1, 0): (1, -1), (2, 0): (-1, 0), (1, 1): (0, -1)}
        result = directed_faces(heights, flow)
        self.assertEqual({-2: 1, 2: 1}, result["downstreamMinusUpstreamBlockY"])
        self.assertEqual(1, result["unresolvedWetFaces"])
        self.assertEqual(result, directed_faces(dict(reversed(list(heights.items()))), flow))

    def test_isolated_drop_and_dry_border(self):
        cells = {(x, z): {"waterY": 10, "groundY": 9} for x in range(3) for z in range(3)}
        cells[1, 1] = {"waterY": 13, "groundY": 9}
        plans = {p: {"inChannel": "true"} for p in cells}
        plans[0, 1]["inChannel"] = "false"
        result = measure(cells, plans)
        self.assertEqual({0: 8, 3: 4}, result["wetFaceHeightDifferences"])
        self.assertEqual(3, result["bothInChannelDropFaces"])
        self.assertEqual([[1, 13, 1]], result["isolatedExamples"])
        cells[0, 1]["groundY"] = 11
        self.assertEqual(0, measure(cells)["isolatedHigherColumns"])
        self.assertEqual(3, measure(cells)["facesDroppingAtLeastTwoBlocks"])

    def test_check_against_real_block_shape(self):
        class World:
            missing_chunks = non_full_chunks = set()
            hashes = {}
            def stable(self): return True
            def state(self, x, y, z):
                if x == 0 and y == 8: return ("minecraft:water", True)
                if x == 1 and y in (7, 8): return ("minecraft:water", True)
                return ("minecraft:air", False)
        cells = {(x, 0): {"groundY": 6, "waterY": 8} for x in range(3)}
        result = measure(cells, world=World())
        self.assertEqual([[0, 7, 0]], result["airGapExamples"])
        self.assertEqual([[2, 8, 0]], result["mismatchExamples"])


if __name__ == "__main__":
    unittest.main()
