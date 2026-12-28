"""Offline comparisons use synthetic records only. No game, renderer or player saves."""
from copy import deepcopy
from pathlib import Path
import struct
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'tools'))
from realism.compare import run as cmp


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        self.row = dict(id='ridge', x=-1, z=-17, sideY=110, aerialY=190, target=[-.5, 115, 80])
        self.plan = dict(cmp.layout([self.row], 8), previewProfile=1, requiredBiomes=['test:forest'])
        self.site = self.plan['explicitSites'][0]

    def test_default_offline_review_never_launches_a_client(self):
        for mode in ([], ['simulate'], ['simulate', '--pair', 'old', 'new'], ['simulate', '--climate']):
            argv = ['compare', *mode]
            with patch.object(sys, 'argv', argv), patch('realism.review.main', return_value=0) as offline, \
                    patch.object(cmp, 'execute', side_effect=AssertionError('unexpected game launch')):
                self.assertEqual(cmp.main(), 0)
                offline.assert_called_once_with(mode[1:], prog='compare simulate')

    def test_plan(self):
        for profile in (1, 3):
            cmp.client._validate_native_biome_plan(dict(self.plan, previewProfile=profile))
        self.assertEqual(self.plan['windows'][0]['minZ'], -32)
        self.assertAlmostEqual(self.site['fixedCamera']['yaw'], 0)
        self.assertTrue(0 < self.site['fixedAerialCamera']['pitch'] < 90)
        for updates in (dict(previewProfile=2), dict(panoramaRadius=True), dict(panoramaRadius=17),
                        dict(playerPhotos=False), dict(motionClips=True), dict(requiredBiomes=[])):
            with self.assertRaises(RuntimeError):
                cmp.client._validate_native_biome_plan(self.plan | updates)
        del self.site['fixedAerialCamera']
        with self.assertRaises(RuntimeError):
            cmp.client._validate_native_biome_plan(self.plan)

    def test_weather_and_horizon_diagnostics_only_for_new_profile_three_photos(self):
        cfg = dict(MinMemAlloc=512, MaxMemAlloc=2048)
        args = SimpleNamespace(timeout=200, side=1, chunk_x=0, chunk_z=0, settle=10,
                               streams_settle_seconds=15, phase_timeout=150, request_telemetry=False,
                               streams_ground_marine=None, streams_batch_sampling=None,
                               streams_ground_marine_audit=False, regions=None)
        for profile, restart, photos in ((3, False, True), (1, False, True), (3, True, True), (3, False, False)):
            data = dict(self.plan, previewProfile=profile, playerPhotos=photos)
            review = dict(path=Path('plan.json'), data=data,
                          capture_tool_fingerprint=cmp.client.capture_tool_fingerprint(cmp.ROOT))
            runtime = cmp.client._runtime(args, Path('trial'), cfg, None, [], restart,
                                          None, review, Path(__file__))
            for flag in ('td.weather.trace=true', 'td.realism.horizon.trace=true'):
                self.assertEqual(flag in runtime.property, profile == 3 and photos and not restart)

    def test_no_missing_landmarks(self):
        with self.assertRaises(ValueError):
            cmp.layout([dict(self.row, target=[900, 200, 0])], 8)
        with self.assertRaises(ValueError):
            cmp.layout([self.row, self.row], 8)

    def test_required_biomes_per_profile(self):
        args = SimpleNamespace(required_biome=['test:river'], required_biome_1=['test:forest'],
                               required_biome_3=['test:scree', 'test:river'])
        self.assertEqual(cmp.required_biomes(args, 1, 2), ['test:river', 'test:forest'])
        self.assertEqual(cmp.required_biomes(args, 3, 2), ['test:river', 'test:scree'])
        args.required_biome = []
        args.required_biome_1 = []
        with self.assertRaisesRegex(ValueError, 'Profile 1 requires'):
            cmp.required_biomes(args, 1, 2)
        with self.assertRaises(ValueError):
            cmp.required_biomes(args, 3, 1)

    def test_bundle_and_player_selection_with_different_biomes(self):
        # Temporary synthetic records exercise the existing packaging and selection checks only.
        from biome_review import bundle, player
        from PIL import Image
        with tempfile.TemporaryDirectory(dir=cmp.ROOT / '.tmp') as temp:
            base = Path(temp)
            jar = base / 'synthetic-test.jar'
            jar.write_bytes(b'test input')
            fp = cmp.client.source_fingerprint(cmp.ROOT)
            cmp.write(jar.with_suffix('.jar.validation.json'), dict(kind='validated-neoforge-build',
                      sourceFingerprint=fp, modSha256=cmp.sha(jar)))
            for profile, biome in [(1, 'test:forest'), (3, 'test:scree')]:
                fixture = base / str(profile)
                fixture.mkdir()
                plan = dict(self.plan, previewProfile=profile, seed=42, scale=1, artifactSha256=cmp.sha(jar),
                            sourceFingerprint=fp, requiredBiomes=[biome])
                cmp.client._validate_native_biome_plan(plan)
                cmp.write(fixture / 'plan.json', plan)
                site = dict(id='ridge', x=-1, z=-17, biome=biome, tickEligible=True, reachedServerTicks=100, images=[])
                for view, camera in [('aerial', 'fixedAerialCamera'), ('side', 'fixedCamera')]:
                    path = fixture / f'{view}.png'
                    Image.new('RGB', (32, 32)).save(path, compress_level=0)
                    pose = dict(self.site[camera])
                    for k in ('yaw', 'pitch'):
                        pose[k] = struct.unpack('>f', struct.pack('>f', pose[k]))[0]
                    site['images'].append(dict(view=view, camera=pose, path=str(path)))
                cmp.write(fixture / 'input-manifest.json', dict(seed=42, scale=1,
                          terrain_diffusion_artifact=dict(path=str(jar), sha256=cmp.sha(jar))))
                cmp.write(fixture / 'columns.json', dict(columns=[dict(x=-1, z=-17, groundY=97,
                          bedBlock='minecraft:stone', waterDepth=0, biome=biome)]))
                capture = dict(status='captured', activeBiomeProfile=profile, sites=[site], requiredBiomes=[biome],
                               seed=42, scale=1, artifactSha256=cmp.sha(jar), sourceFingerprint=fp,
                               captureToolFingerprint=cmp.client.capture_tool_fingerprint(cmp.ROOT),
                               planPath=str(fixture / 'plan.json'), columnsPath=str(fixture / 'columns.json'),
                               selectionPath=str(fixture / 'selection.json'))
                cmp.write(fixture / 'selection.json', dict(sites=[site]))
                cmp.write(fixture / 'receipt.json', dict(status='success', biomeVisualReview=capture))
                cmp.write(fixture / 'launch-result.json', dict(passed=True, exit_code=0,
                          source_world_metadata_unchanged=True))
                # This synthetic build changes one invented biome. Keep the checkout's current
                # resource diff out of this fixture while enforcing coverage of that biome.
                with patch('biome_review.contract.changed_biome_resource_ids', return_value={biome}):
                    packaged = bundle.build(fixture, fixture / 'packaged')
                    pending = player.present(packaged, fixture / 'photos', None, None)
                self.assertEqual(cmp.read(pending)['imageIds'], ['ridge:aerial', 'ridge:side'])
                self.assertFalse((pending.parent / 'player-review.json').exists())

    def test_profile_three_lakes_share_v9_inputs_only(self):
        common = dict.fromkeys(('versions', 'source_world', 'source_world_metadata_sha256', 'seed', 'scale',
                               'files', 'source_files', 'terrain_diffusion_artifact', 'decoder_precision',
                               'streams_cache', 'streams_ablation', 'input_overrides'))
        def with_rivers(profile, version):
            return cmp.shared_inputs(dict(common, td_surface_rivers=dict(biome_profile=profile, version=version)))
        self.assertEqual(with_rivers(1, 9), with_rivers(3, 10))
        self.assertNotEqual(with_rivers(1, 8), with_rivers(3, 10))
        self.assertNotEqual(with_rivers(1, 10), with_rivers(3, 10))

    def test_plan_staged_only_on_matching_fixture_with_no_missing_biomes(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(cmp.client, 'source_fingerprint', return_value='source'):
            root = Path(temp)
            args = SimpleNamespace(biome_review_plan=root / 'plan.json')
            cmp.write(args.biome_review_plan, dict(self.plan, seed=42, scale=1, artifactSha256='a' * 64,
                                                   sourceFingerprint='source'))
            fixture = dict(terrain_diffusion_artifact={'sha256': 'a' * 64}, seed=42, scale=1,
                           td_surface_rivers={'biome_profile': 3})
            with self.assertRaisesRegex(RuntimeError, 'prepared preview profile'):
                cmp.client._biome_review_plan(args, fixture, root, False)
            fixture['td_surface_rivers']['biome_profile'] = 1
            with patch.object(cmp.client, 'changed_biome_resource_ids', return_value={'required:forest'}):
                with self.assertRaisesRegex(RuntimeError, 'omits changed'):
                    cmp.client._biome_review_plan(args, fixture, root, False)
            with patch.object(cmp.client, 'changed_biome_resource_ids', return_value=set()):
                staged = cmp.client._biome_review_plan(args, fixture, root, False)
                self.assertEqual(staged['sha256'], cmp.sha(args.biome_review_plan))

    def test_captures_require_proof_for_both_views_and_profiles(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(cmp.client, 'capture_tool_fingerprint', return_value='tool'):
            target = Path(temp)
            site = dict(self.site, status='captured', reachedServerTicks=100, tickEligible=True, images=[], biome='old')
            for view, key in [('aerial', 'fixedAerialCamera'), ('side', 'fixedCamera')]:
                path = target / view
                path.write_bytes(b'x' * 1025)
                site['images'].append(dict(view=view, path=str(path), camera=self.site[key], fov=65,
                    renderWaitMode='full-wait', renderDelaySeconds=3.1, effectiveRenderDistance=32,
                    clientChunkRadius=8, targetClientChunkRadius=8))
            review = dict(status='captured', sites=[site], activeBiomeProfile=1, sourceFingerprint='src',
                          artifactSha256='jar', captureToolFingerprint='tool', diagnosticJarSha256='diag')
            plan = dict(data=self.plan, source_fingerprint='src', artifact_sha256='jar',
                        capture_tool_fingerprint='tool', diagnostic_jar_sha256='diag')

            def valid():
                return cmp.client._biome_visual_review_captured(dict(biomeVisualReview=review), target, plan)

            self.assertTrue(valid())
            review['activeBiomeProfile'] = 3
            self.assertFalse(valid())
            self.plan['previewProfile'] = 3
            self.assertTrue(valid())
            for image in site['images']:
                image['clientChunkRadius'] = 7
                self.assertFalse(valid())
                image['clientChunkRadius'] = 8
            other = deepcopy(review)
            other['sites'][0]['biome'] = 'new'
            paired = list(cmp.pairs([review, other]))
            self.assertEqual([p['view'] for p in paired], ['aerial', 'side'])
            self.assertEqual([p['biome'] for p in paired[1]['photos']], ['old', 'new'])
            other['sites'][0]['images'][0]['fov'] = 80
            with self.assertRaises(ValueError):
                list(cmp.pairs([review, other]))


if __name__ == '__main__':
    unittest.main()
