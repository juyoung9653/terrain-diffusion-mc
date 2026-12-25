"""Regression tests for comparable, complete saved river reaches."""
import unittest
from unittest.mock import patch

if __package__:
    from . import compare_river_width as compare
else:
    import compare_river_width as compare


class WidthComparisonTest(unittest.TestCase):
    def test_station_spacing_and_margin_use_arc_length(self):
        points = [(0, 0), (0, 100), (100, 100)]
        # All stations must follow the two legs, even though their chord is shorter.
        length, rows = compare.stations(points, lambda x, z: 62 if -4 <= x <= 4 or 96 <= z <= 104 else 0, [])
        self.assertEqual(length, 200)
        self.assertEqual([rows[0]["s"], rows[-1]["s"]], [32, 168])
        self.assertEqual((rows[68]["x"], rows[68]["z"]), (0., 100.))
        self.assertEqual(rows[0]["water"], 9.)
        self.assertEqual(rows[0]["nearestWater"], 9.)
        self.assertEqual(compare.summarize(length, rows)["water"]["pairs"], 117)

    def test_oblique_transect_overstates_width_but_nearest_banks_recover_it(self):
        def sample(x, z):
            return 62 if -10 <= x < 10 else 0

        oblique = compare.audit.cross_section(sample, 0., 0., 1., 1.)
        fan = compare.sensitivity(sample, 0., 0., 1., 1.)
        self.assertGreater(oblique["water"], 28)
        self.assertAlmostEqual(fan["nearestWater"], 20, delta=.1)
        self.assertGreater(fan["angleRange"], 10)
        self.assertIsNone(compare.sensitivity(lambda x, z: sample(x, z) if x < 4 else None,
                                              0., 0., 1., 1.))

    def test_dry_bar_does_not_inflate_wet_measurement(self):
        def sample(x, z):
            return 62 if -5 <= x <= 5 and x != 3 else 0
        self.assertEqual(compare.bank_ray(sample, .5, .5, 1., 0.), (5.5, 4.5))
        self.assertEqual(compare.bank_ray(sample, .5, .5, -1., 0.), (5.5, 5.5))

    def test_missing_chunk_is_incomplete_and_cannot_hide_a_peak(self):
        length, rows = compare.stations([(0, 0), (0, 110)],
                                        lambda x, z: None if z == 53 else 62 if abs(x) <= 3 else 0, [])
        summary = compare.summarize(length, rows)
        self.assertFalse(summary["complete"])
        self.assertEqual(summary["statuses"]["clipped"], 1)
        self.assertEqual(summary["water"]["pairs"], len(rows) - 20 - 2)

    def test_exact_pair_uses_positions_and_directions_not_station_numbers(self):
        rows = [dict(x=0, z=i, s=i, tx=0, tz=20, water=10) for i in range(21)]
        same = compare.pair_keys(rows)
        self.assertEqual(len(same), 1)
        self.assertEqual(same, compare.pair_keys([dict(r, s=r["s"] + 4) for r in rows]))
        rows[-1]["tx"] = 1
        self.assertTrue(same.isdisjoint(compare.pair_keys(rows)))

    def test_changed_curve_can_pass_on_same_reach_but_narrowing_alone_cannot(self):
        before = dict(complete=True, length=205.117, water=dict(
            pairs=122, maxGrowth=27.233, medianWidth=25.8505, widthP95=46.283))
        candidate = dict(complete=True, length=189.005, water=dict(
            pairs=106, maxGrowth=9.078, medianWidth=21, widthP95=38))

        def result(after):
            with patch.object(compare, "identity", return_value=(-1779240819789092559, 1)), \
                    patch.object(compare, "measure", side_effect=[(before, {1}), (after, {2})]):
                return compare.compare("baseline", "trial")

        self.assertEqual(result(candidate)["verdict"], "passed")
        self.assertEqual(result(candidate)["identicalPairs"], 0)
        for field, bad in (("medianWidth", 20.68), ("widthP95", 37.02), ("maxGrowth", 9.079)):
            with self.subTest(field=field):
                bad_candidate = dict(candidate, water=dict(candidate["water"], **{field: bad}))
                self.assertEqual(result(bad_candidate)["verdict"], "revise")
        self.assertEqual(result({"complete": False})["verdict"], "incomparable")


if __name__ == "__main__":
    unittest.main()
