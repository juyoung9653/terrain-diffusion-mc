from copy import deepcopy
import gzip
import json
from pathlib import Path
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from . import verify_saved
from .verify_saved import route


class SavedProfileTest(unittest.TestCase):
    @staticmethod
    def report(profile=5):
        row = dict(cx=-1, cz=0, minY=-16, maxY=-16, scanned=256, ores={}, witnesses={},
                   minerals=dict.fromkeys(verify_saved.MINERALS, 0))
        return dict(seed=103, scale=1, naturalProfile=profile, version=12 if profile == 6 else 11, tickingTicks=100,
                    structures=True, tileSize=512, order=[dict(x=-1, z=0), dict(x=0, z=0)],
                    plan=[], curves=[], sharedCurves=1,
                    crossings=[], samplePoints=[], sites=[[-1, 0]], chunk=[-1, 0], plannedWetColumns=1,
                    samples=[{}], checkedCenters=1, village={}, metrics=dict(tilesLoaded=1),
                    geologyPoints=[], geologySites=[[-1, 0]], geology=[row], lakeFound=False,
                    stillWaterInRiverChunks=0, surfaceCensus=dict(columns=256, plants=0, unsupported=0,
                        blocks={'minecraft:stone': 5*256, 'minecraft:andesite': 1}))

    @staticmethod
    def saved_chunk():
        # One section from -16 to -1. Saved first free Y is -7, except at
        # local (1, 2) where the surface is one block higher.
        words = [0]*22
        for i in range(256):
            words[i//12] |= (10 if i == 33 else 9) << (i%12 * 5)
        raw = struct.pack('>i22Q', len(words), *words)

        def state(x, y, z):
            if (x, y, z) == (-15, -4, 2):
                return 'minecraft:andesite'
            return 'minecraft:stone' if y <= (-7 if (x, z) == (-15, 2) else -8) else 'minecraft:air'

        return SimpleNamespace(raw=raw, fields={('yPos',): (3, 0, 0, -1),
            ('Heightmaps', 'MOTION_BLOCKING_NO_LEAVES'): (12, 0, len(raw), None)}, sections={-1: ()}, state=state)

    def audit(self, fresh, restart, manifest_profile=None):
        restart = dict(restart, order=restart['order'][::-1])
        proof = dict(sourceFingerprint='src', diagnosticInputsSha256='probe', receiptSha256='receipt')
        with (tempfile.TemporaryDirectory() as tmp,
              patch.object(verify_saved, 'receipt', side_effect=[(fresh, proof), (restart, proof)]),
              patch.object(verify_saved, 'read_sites', return_value=({}, {})),
              patch.object(verify_saved, 'chunk', return_value=self.saved_chunk()),
              patch.object(verify_saved, 'boundaries'), patch.object(verify_saved, 'village'),
              patch.object(verify_saved, 'terrain', return_value={})):
            inputs = dict(seed=103, scale=1, naturalProfile=manifest_profile or fresh['naturalProfile'])
            (Path(tmp)/'input-manifest.json').write_text(json.dumps(inputs), encoding='utf-8')
            return verify_saved.audit(Path(tmp))[0]

    def test_profiles_recheck_saved_surface_and_ores(self):
        for profile in (4, 5, 6):
            d = self.report(profile)
            result = self.audit(d, d)
            self.assertEqual(result['realism']['savedSurface']['blocks'], d['surfaceCensus']['blocks'])
            with self.assertRaisesRegex(ValueError, '월드 입력'):
                self.audit(d, d, 5 if profile == 4 else 4)
            altered = deepcopy(d)
            altered['surfaceCensus']['blocks']['minecraft:stone'] -= 1
            with self.assertRaisesRegex(ValueError, 'surfaceCensus'):
                self.audit(altered, d)
            with self.assertRaisesRegex(ValueError, '지표 블록'):
                self.audit(altered, altered)
            d['geology'][0].update(ores={'minecraft:coal_ore': 1}, witnesses={'minecraft:coal_ore': [-1, -16, 0]})
            with self.assertRaisesRegex(ValueError, '지하 광물'):
                self.audit(d, d)

    def test_reject_mismatched_versions_and_phases(self):
        for version, profile in ((9, 5), (10, 4), (11, 3), (11, 6), (12, 5)):
            d = dict(self.report(profile), version=version)
            with self.subTest(version=version, profile=profile), self.assertRaises(ValueError):
                self.audit(d, d)
        with self.assertRaisesRegex(ValueError, 'naturalProfile'):
            self.audit(self.report(4), self.report(5), 5)

    def test_opposite_order_must_preserve_surface_counts(self):
        left = self.report()
        right = deepcopy(left)
        right['order'].reverse()
        right['surfaceCensus']['blocks']['minecraft:stone'] -= 1
        proof = dict(inputManifestSha256='inputs', sourceFingerprint='src', diagnosticInputsSha256='probe')
        runs = [({}, d, proof, {(0, 0): 'tile'}) for d in (left, right)]
        with patch.object(verify_saved, 'audit', side_effect=runs), self.assertRaisesRegex(ValueError, 'surfaceCensus'):
            verify_saved.verify(Path('a'), Path('b'))

    def test_marker_cannot_mix_profile_4_with_5(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)/'world/data/terrain_diffusion_surface_rivers'
            directory.mkdir(parents=True)
            raw = struct.pack('>iiq10i', 0x54445349, 11, 103, 1, 1, 30, 4, 256, 32, 512, 1024, 0, 0)
            (directory/'infinite.bin.gz').write_bytes(gzip.compress(raw))
            with self.assertRaisesRegex(ValueError, '강 설정'):
                verify_saved.terrain(Path(tmp), self.report(5))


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
