import struct
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from . import verify_saved
from .verify_saved import route


class SavedRouteTest(unittest.TestCase):
    def setUp(self):
        self.start, self.finish = (-1, 0), (16, 0)
        self.wet = {(x, 0): (59, 62 if x < 8 else 61) for x in range(-1, 17)}

    def test_can_follow_downstream_across_intervening_chunks(self):
        self.assertEqual(route(self.wet, self.start, self.finish, downstream=True), 17)
        # A two-chunk seam check must still be confined to the pair.
        with self.assertRaises(ValueError):
            route(self.wet, self.start, self.finish)

    def test_rejects_gaps_ice_and_uphill_detours(self):
        for bridge in (None, (62, 61), (54, 55), (59, 63)):
            with self.subTest(bridge=bridge), self.assertRaises(ValueError):
                wet = dict(self.wet)
                del wet[8, 0]
                wet[8, 1] = (59, 61)  # Only diagonal contact.
                if bridge is not None:
                    wet[8, 0] = bridge
                route(wet, self.start, self.finish, downstream=True)

    def test_cannot_stop_before_the_obstruction(self):
        del self.wet[self.finish]
        with self.assertRaises(ValueError):
            route(self.wet, self.start, self.finish, downstream=True)

    def test_post_tick_water_above_marker_changes_downstream_only(self):
        data = dict(sites=[[0, 0]], samples=[
            dict(x=x, z=0, bed=60, water=62, ice=False, material='minecraft:stone', vx=1, vz=0)
            for x in range(3)])
        raw = struct.pack('>i', 3) + b''.join(struct.pack('>BBbbhh', 0, x, 0, 127, 62, 60) for x in range(3))
        above = {(1, 63): 'minecraft:water'}

        def state(x, y, z):
            if y == 60:
                return 'minecraft:stone'
            return 'minecraft:water' if y <= 62 else above.get((x, y), 'minecraft:air')

        saved = SimpleNamespace(raw=raw, state=state, fields={('terrain_diffusion_surface_currents',): (12, 0, len(raw), None)})
        check = [(0, 0, 2, 0)]
        with patch.object(verify_saved, 'chunk', return_value=saved):
            wet, old = verify_saved.read_sites(None, data)
            self.assertEqual(route(wet, (0, 0), (2, 0), downstream=True), 2)
            with self.assertRaisesRegex(ValueError, '하류 경로'):
                verify_saved.read_sites(None, data, check)
            # Two connected layers at the start. Ice and an air gap stop the scan.
            above.update({(0, 63): 'minecraft:water', (0, 64): 'minecraft:water',
                          (1, 64): 'minecraft:ice', (1, 65): 'minecraft:water', (2, 64): 'minecraft:water'})
            marked, result = verify_saved.read_sites(None, data, check)
            self.assertEqual(marked, wet)
            self.assertEqual({k: result[k] for k in old}, old)
            self.assertEqual(result['extraSurfaceColumns'], 2)
            self.assertEqual(result['savedDownstreamPaths'][0]['liquidTop'], [64, 62])
