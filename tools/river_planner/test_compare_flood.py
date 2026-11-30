import random
import unittest

from compare_flood import compare, height_key, observations, priority_flood, reconstruction
from flow_audit import neighbours


class FloodComparisonTest(unittest.TestCase):
    def test_pit_queue_keeps_spill_but_changes_plateau_routes(self):
        cells = [(0. if i == 24 else -2. if i == 16 else 5., 1. + i % 3, i == 24) for i in range(49)]
        result = compare(7, 7, 2, cells, 1, 1)
        self.assertFalse(any(result['reconstruction']['differentCells'].values()))
        changes = result['pitFifo']['differentCells']
        self.assertEqual(0, changes['spill'])
        for field in ('downstream', 'outlet', 'order', 'renderedCatchment'):
            self.assertGreater(changes[field], 0, field)

    def test_ridge_pit_and_ocean_boundary(self):
        cells = [(3., 1., False) for _ in range(25)]
        cells[12] = (-1., .25, False)
        cells[10] = (-2., .5, True)
        ground = [height_key(h) for h, _, _ in cells]
        roots = [i for i in range(25) if i % 5 in (0, 4) or i // 5 in (0, 4)]
        near = [[j for j, _ in neighbours(i, 5, 5)] for i in range(25)]
        expected = priority_flood(ground, roots, near)
        actual = reconstruction(ground, roots, near)
        self.assertEqual(expected, actual)
        self.assertEqual(height_key(3.), actual[0][12])
        fields = observations(actual, dict(zip(ground, [c[0] for c in cells])), cells, 2, 0, 1)
        self.assertEqual(0, fields['renderedCatchment'][12])
        self.assertEqual(sum(c[1] * 4 for c in cells), sum(fields['physicalCatchment'][r] for r in roots))

    def test_mixed_signed_zero_plateaus(self):
        ascending = list(map(height_key, (-2., -1., -0., 0., 1.)))
        self.assertEqual(sorted(ascending), ascending)
        self.assertNotEqual(height_key(-0.), height_key(+0.))
        for seed in range(8):
            rng = random.Random(seed)
            heights = (-2., -1., -0., 0., 1., 4.)
            cells = [(rng.choice(heights), rng.random(), rng.randrange(9) == 0) for _ in range(81)]
            result = compare(9, 9, 3, cells, 0, 1)
            self.assertFalse(any(result['reconstruction']['differentCells'].values()), seed)
            self.assertEqual(0, result['pitFifo']['differentCells']['spill'], seed)


if __name__ == '__main__':
    unittest.main()
