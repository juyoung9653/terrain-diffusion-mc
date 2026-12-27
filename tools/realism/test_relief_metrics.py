"""Synthetic checks for matching terrestrial relief. No survey files are needed."""
import unittest

import numpy as np

from relief_metrics import paired_relief


class PairedReliefTest(unittest.TestCase):
    def test_land_intersection_threshold_and_discarded_edges(self):
        # On a 96-square grid the first admissible coverage is 6452 cells.
        left = np.full((96, 193), 30.)
        right = left.copy()
        for i, count in enumerate((6451, 6452)):
            a = left[:, i * 96:(i + 1) * 96]
            b = right[:, i * 96:(i + 1) * 96]
            a.flat[count:8000] = 0.
            b.flat[8000:] = -1.
            a.flat[8000:] = b.flat[count:8000] = 9000.
        result = paired_relief(left, right)
        self.assertEqual((result['totalTiles'], result['count'], result['commonLandCells']), (2, 1, 6452))
        self.assertEqual(result['commonLandFraction'], 6452 / 9216)
        self.assertEqual(result['siteCommonLandFraction'], (6451 + 6452 + 96) / left.size)
        self.assertEqual(result['afterMeanP90Range'], 0)
        self.assertEqual(result['delta'], 0)
        self.assertIsNone(result['ratio'])

    def test_equal_weights_and_signed_change(self):
        left = np.full((96, 288), 29.99)
        right = left.copy()
        for i, (a, b) in enumerate(((1, 6), (4, 4), (4, 2))):
            left[48:, i * 96:(i + 1) * 96] = a * 30
            right[48:, i * 96:(i + 1) * 96] = b * 30
        right[:20, :96] = 0.
        r = paired_relief(left, right)
        self.assertEqual([r[k] for k in ('increased', 'unchanged', 'decreased')], [1, 1, 1])
        self.assertEqual([r[k] for k in ('beforeMeanP90Range', 'afterMeanP90Range', 'delta')], [3, 4, 1])
        self.assertEqual(r['ratio'], 4 / 3)

    def test_quantiles_and_exact_ties(self):
        h = np.arange(1, 9217, dtype=float).reshape(96, 96) * 30.
        r = paired_relief(h, h + 9000.)
        low, high = np.percentile(h // 30, [5, 95])
        self.assertAlmostEqual(r['beforeMeanP90Range'], high - low)
        self.assertEqual((r['unchanged'], r['delta'], r['ratio']), (1, 0, 1))

    def test_no_paired_tiles(self):
        for shape in ((96, 96), (95, 192), (0, 0)):
            result = paired_relief(np.ones(shape), np.zeros(shape))
            self.assertEqual(result['count'], 0)
            for field in ('commonLandFraction', 'beforeMeanP90Range', 'afterMeanP90Range', 'delta', 'ratio'):
                self.assertIsNone(result[field])


if __name__ == '__main__':
    unittest.main()
