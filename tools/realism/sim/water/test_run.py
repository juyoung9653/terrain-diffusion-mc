import struct
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from .run import _adjust_runoff, _compare, _saved_water, run


class WaterReplayTest(unittest.TestCase):
    def test_added_and_removed_river_column_and_changed_center(self):
        plan = [{'source': 10, 'target': 11}, {'source': 11, 'target': 12}]
        a = dict(x=-4, z=5, bed=70, water=73, vx=.1, vz=.2)
        b = dict(a, x=-3)
        old = dict(plan=plan, curves=[[a], [b]], samples=[a, b], sharedCurves=1, tileSize=512,
                   lakePlan=dict(x=-4, z=5, waterY=73), lakeFinal=dict(water=[a]))
        new = dict(old, plan=plan[::-1], curves=[[b], [dict(a, water=74)]], conflicts=0,
                   samples=[dict(b, vx=.5), dict(a, x=-2)], lake=[], lakes=[])
        checks, differences = _compare(old, new)
        self.assertEqual([c['different'] for c in checks], [0, 1, 0, 2, 3, 1, 1])
        self.assertEqual(differences[0]['key'], (10, 11, 0))
        self.assertIsNone(differences[1]['simulated'])
        self.assertIsNone(differences[2]['saved'])

    def test_weight_change_does_not_touch_heights(self):
        old = b'header and heights' + struct.pack('>64f', *([.6, 1., 1.4, 1.] * 16))
        for factor, low, mid, high in [(.8, .6, .8, 1.12), (1.25, .75, 1.25, 1.4)]:
            new = _adjust_runoff(old, factor)
            self.assertEqual(new[:-256], old[:-256])
            values = struct.unpack_from('>64f', new, len(new) - 256)
            for actual, expected in zip(values[:3], [low, mid, high]):
                self.assertAlmostEqual(actual, expected)
        for invalid in [.49, 1.51, float('nan')]:
            with self.assertRaises(ValueError):
                run(Path('.'), {}, 64, runoff_factor=invalid)

    def test_post_tick_surface_is_separate(self):
        def state(x, y, z):
            if y == 70:
                return 'minecraft:gravel'
            return 'minecraft:water' if y <= 72 + int(z == 0) else 'minecraft:air'

        grid = dict(water=[72, None, 72, None], ground=[70]*4, bed=[None]*4)
        with patch('tools.realism.sim.water.run.chunk', return_value=SimpleNamespace(
                status='minecraft:full', state=state)):
            result = _saved_water(Path('.'), {'lake': (0, 0)}, 2, {'lake': grid})['lake']
        self.assertEqual((result['total'], result['different'], result['missing']), (2, 1, 0))
        self.assertEqual(result['bed'], dict(total=0, different=0))
        self.assertEqual((result['examples'][0]['x'], result['examples'][0]['z']), (-1, 0))

    def test_bed_predictions_exclude_unknown_and_do_not_change_water_checks(self):
        def state(x, y, z):
            return {70: 'minecraft:gravel', 71: 'minecraft:water'}.get(y, 'minecraft:air')

        grid = dict(water=[71, 71, 71, None], ground=[70]*4,
                    bed=['minecraft:sand', 'minecraft:gravel', None, None])
        with patch('tools.realism.sim.water.run.chunk', return_value=SimpleNamespace(
                status='minecraft:full', state=state)):
            result = _saved_water(Path('.'), {'bend': (0, 0)}, 2, {'bend': grid})['bend']
        self.assertEqual(result['bed'], dict(total=2, different=1))
        self.assertEqual((result['total'], result['different']), (3, 0))
