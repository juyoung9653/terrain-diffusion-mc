import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from marsh_outline import longest_constant_width_run, paired_ledges, shoreline_runs


def cell(water=None, ground=None):
    return {"waterTop": water, "groundY": ground, "groundSoil": ground is not None}


class MarshOutlineTest(unittest.TestCase):
    def test_a_diagonal_crossing_does_not_join_two_opposite_faces(self):
        cells = {(x, z): cell(68) if (x < 4) == (z == 0) else cell(ground=68)
                 for x in range(6) for z in (0, 1)}
        self.assertEqual(6, max(r["length"] for r in shoreline_runs(cells)))
        self.assertEqual(4, max(r["length"] for r in shoreline_runs(cells, same_facing=True)))

    def test_run_is_internal_and_uses_low_natural_soil_only(self):
        # Four wet cells meet a one-block soil shelf. The fifth dry cell is two
        # blocks high and must not extend the low shoreline metric.
        cells = {(x, 0): cell(68, None) for x in range(4)}
        cells.update({(x, 1): cell(None, 69) for x in range(4)})
        cells[(4, 0)] = cell(68, None); cells[(4, 1)] = cell(None, 70)
        runs = shoreline_runs(cells)
        self.assertTrue(any(row["orientation"] == "horizontal" and row["length"] == 4 for row in runs))
        self.assertFalse(any(row["length"] == 5 for row in runs))

    def test_parallel_ledge_requires_overlap_not_merely_same_axis(self):
        runs = [
            {"orientation": "horizontal", "fixed": 2, "from": 0, "to": 5, "length": 6, "waterY": 68, "rise": 0},
            {"orientation": "horizontal", "fixed": 4, "from": 2, "to": 7, "length": 6, "waterY": 68, "rise": 1},
            {"orientation": "horizontal", "fixed": 6, "from": 9, "to": 13, "length": 5, "waterY": 68, "rise": 0},
        ]
        pairs = paired_ledges(runs)
        self.assertEqual(1, len(pairs))
        self.assertEqual(4, pairs[0]["overlap"])

    def test_different_water_planes_do_not_make_step_pair(self):
        runs = [
            {"orientation": "vertical", "fixed": 2, "from": 0, "to": 5, "length": 6, "waterY": 68, "rise": 0},
            {"orientation": "vertical", "fixed": 3, "from": 0, "to": 5, "length": 6, "waterY": 69, "rise": 0},
        ]
        self.assertEqual([], paired_ledges(runs))

    def test_width_run_stops_at_a_real_taper(self):
        profile = {"rows": {str(x): {"width": width} for x, width in
                              enumerate((2, 2, 2, 3, 2, 2))}}
        self.assertEqual(3, longest_constant_width_run(profile, 2))


if __name__ == "__main__":
    unittest.main()
