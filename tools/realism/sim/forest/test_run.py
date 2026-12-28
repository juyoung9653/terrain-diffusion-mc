"""Offline forest replay checks. The integration test uses a closed local probe when present."""
import unittest

from tools.realism.sim.forest.run import _coverage, _plants, forest, run


RUN = forest.ROOT / "build/structure-density/p6-final-6a"


class ForestTest(unittest.TestCase):
    def test_limits(self):
        for n, density in [(17, 1), (32, -1), (64, 2.1), (48, float("nan"))]:
            with self.assertRaises(ValueError):
                run(RUN, n, density)

    def test_coverage_counts_columns_once(self):
        self.assertEqual(_coverage([[2, 70, "minecraft:spruce_log"], [2, 71, "minecraft:spruce_log"],
                                    [2, 72, "minecraft:spruce_leaves"], [1, 69, "minecraft:fern"]]),
                         {"줄기": {2}, "나뭇잎": {2}, "작은 식물": {1}})

    def test_rejects_collisions_and_truncated_data(self):
        for bad in [["0 41 fern", "0 41 spruce_log", "end"], ["0 40 fern", "end"],
                    ["0 41 fern"], ["1 41 fern", "end"]]:
            with self.assertRaises(ValueError):
                _plants(iter(['{"site":"basin","phase":"after"}', *bad]), "basin", [40])

    @unittest.skipUnless(RUN.is_dir() and forest.CLIENT.is_file() and forest.CLIMATE.is_dir(),
                         "local forest inputs unavailable")
    def test_closed_world(self):
        result = run(RUN, 48, 0)
        self.assertEqual(set(result["sites"]), {"forest_winter", "forest_basin"})
        for site in result["sites"].values():
            self.assertEqual(len(site["biomeIds"]), 48**2)
            self.assertEqual(set(site["variants"]), {"0.5배", "1배", "1.5배"})
            self.assertTrue(any(b.endswith("_log") for _, _, b in site["before"]))
            self.assertFalse(any(b.endswith(("_log", "_leaves")) for _, _, b in site["after"]))
            self.assertTrue(any(b.endswith("short_grass") for _, _, b in site["after"]))
            sparse = site["variants"]["0.5배"]
            dense = site["variants"]["1.5배"]
            self.assertGreater(len(_coverage(dense)["나뭇잎"]), len(_coverage(sparse)["나뭇잎"]))
            floor = set(map(tuple, site["before"])) & set(map(tuple, site["after"]))
            self.assertEqual(len({i for i, _, _ in floor}), 48**2)
            for frame in [site["before"], site["after"], *site["variants"].values()]:
                self.assertEqual(len(frame), len({(i, y) for i, y, _ in frame}))
                self.assertTrue(all(0 <= i < 48**2 and b != "minecraft:air" for i, _, b in frame))


if __name__ == "__main__":
    unittest.main()
