"""Run with python -X utf8 -B -m unittest tools.realism.test_biome_census."""
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from tools.build_evidence import input_fingerprint
from tools.realism import biome_census as c

LAND, CAVE, ABSENT = 'minecraft:beach', 'minecraft:deep_dark', 'minecraft:deep_ocean'
POS = (-1, 2)


def sample():
    # Bottom section Y=-1. One cave cell at x=4, y=-16, z=8.
    ids = [0] * 64
    ids[9] = 1
    blocks = ['minecraft:' + k for k in ('air', 'water', 'stone', 'ice', 'oak_log')]
    blocks.append('terrain-diffusion-mc:gypsum')
    data = [2] * (256 * 9) + [0] * (256 * 7)
    data[132:136] = [0, 1, 3, 5]
    data[9 * 256:9 * 256 + 2] = [4, 1]
    section = SimpleNamespace(biomes=[LAND, CAVE], biome_values=ids, blocks=blocks, block_values=data)
    padding = SimpleNamespace(biomes=[ABSENT], biome_values=[0] * 64, blocks=blocks, block_values=[2] * 4096)
    return c.Chunk({-2: padding, -1: section, 0: padding})


class Measurement(unittest.TestCase):
    def test_cave_needs_a_saved_cell_and_land_needs_a_surface(self):
        actual = {'stats': {CAVE: {'surface': 1}, LAND: {'surface': 5}, ABSENT: {'cells': 1}}}
        self.assertEqual(c.missing_biomes([CAVE, LAND, ABSENT], actual), [CAVE, ABSENT])

    def test_incomplete_tick_coverage_saves_the_gap_and_fails_only_on_request(self):
        result = dict(full=2, independentPalette=[LAND, CAVE], missing=[],
                      ticked=dict(full=1, missing=[CAVE]))
        with tempfile.TemporaryDirectory() as folder, patch.object(c, 'census', return_value=result), \
                patch('builtins.print'):
            report = Path(folder) / 'summary.json'
            args = ['biome_census.py', '--profile', '6', '-o', str(report), str(Path(folder) / 'run')]
            with patch.object(sys, 'argv', [*args, '--require-all']), self.assertRaises(SystemExit) as code:
                c.main()
            self.assertEqual(code.exception.code, 1)
            self.assertEqual(json.loads(report.read_bytes()), result)
            with patch.object(sys, 'argv', args):
                c.main()
            result['ticked']['missing'].clear()
            with patch.object(sys, 'argv', [*args, '--require-all']):
                c.main()

    def test_quart_order_and_dimension_clipping(self):
        quart, stats, points = c.measure(sample(), POS, -16, 16, {LAND: 63, CAVE: 1})
        self.assertEqual(quart, {LAND: 63, CAVE: 1})
        self.assertEqual(points[CAVE], [-12, -16, 40])
        self.assertEqual([stats[CAVE][key] for key in ('cells', 'air', 'wet', 'ice', 'mineral')], [1] * 5)
        self.assertEqual(stats[CAVE]['block/minecraft:stone'], 60)
        self.assertEqual(stats[LAND]['surface'], 256)
        self.assertEqual(stats[LAND]['water'], 1)
        self.assertEqual(stats[LAND]['onTop/logsAndWood'], 1)
        self.assertEqual(stats[LAND]['plant/minecraft:oak_log'], 1)
        self.assertNotIn(ABSENT, stats)

    def test_matching_total_is_insufficient(self):
        with self.assertRaisesRegex(ValueError, '재시작'):
            c.measure(sample(), POS, -16, 16, {LAND: 64})
        with self.assertRaisesRegex(ValueError, '높이'):
            c.measure(sample(), POS, -16, 48)
        with self.assertRaisesRegex(ValueError, '목록 밖'):
            c.add(c.table([LAND]), c.measure(sample(), POS, -16, 16), 0)


class Evidence(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name).resolve()
        self.enterContext(patch.object(c, 'ROOT', self.root))
        self.run_dir = self.root / 'fixture'
        self.world = self.run_dir / 'world'
        (self.world / 'data').mkdir(parents=True)
        self.manifest = dict(seed=5, scale=1, naturalProfile=6)
        self.manifest_path = self.run_dir / 'input-manifest.json'
        self.manifest_path.write_text(json.dumps(self.manifest))
        self.plan = self.root / 'survey.json'
        self.plan.write_text(json.dumps(dict(seed=5, sites=[[-1, 32]], want=[], windows=[])))
        measurement = dict(cx=-1, cz=2, tickingTicks=100, quartBiomes={LAND: 63, CAVE: 1},
                           surfaceBiomes={LAND: 256})
        self.row = dict(**self.manifest, success=True, structures=True, version=12, tickingTicks=100,
                        independentPalette=[LAND, CAVE, ABSENT], biomeSource='test', surveyHeight=16,
                        surveyMeasurements=[measurement], surveyChunks=[list(POS)], surveyMissing=[],
                        surveySites=[[-1, 32]], surveyWindows=[], surveyWant=[], predictedChunks={})
        for phase, prefix in [('fresh', 'fresh-'), ('restart', '')]:
            path = self.world / f'surface-{phase}.json'
            path.write_text(json.dumps(dict(self.row, phase=phase)))
            proof = dict(schema=1, kind='probe-validation', success=True, processExit=0, probeStatus='success',
                         sourceFingerprint='current', receipt='world/' + path.name, receiptSha256=c.sha256(path),
                         inputManifestSha256=c.sha256(self.manifest_path), diagnosticInputs=['survey.json'],
                         diagnosticInputsSha256=input_fingerprint(self.root, (self.plan,)),
                         command=[f'-PtdSurfaceAudit={phase}', f'-PtdSurfaceDir={self.run_dir}',
                                  f'-PtdBiomeSurvey={self.plan}'])
            (self.run_dir / (prefix + 'validation-evidence.json')).write_text(json.dumps(proof))
            (self.run_dir / (prefix + 'launcher-output.txt')).write_text(
                'All chunks are saved\nAll dimensions are saved\n')

    def read(self, phase='restart', fingerprint='current'):
        return c.phase_data(self.run_dir, phase, fingerprint, self.manifest, 16)

    def test_both_phases_and_changed_diagnostics(self):
        self.assertEqual(self.read('fresh')[1], {POS})
        self.assertEqual(self.read()[1], {POS})
        self.plan.write_text('{}')
        with self.assertRaisesRegex(ValueError, 'diagnostic inputs'):
            self.read()

    def test_old_source_or_replaced_receipt(self):
        with self.assertRaisesRegex(ValueError, 'source differs'):
            self.read('fresh', 'old')
        (self.world / 'surface-restart.json').write_text('{}')
        with self.assertRaisesRegex(ValueError, 'changed'):
            self.read()

    def test_bad_logs_or_process_failure(self):
        for log in ('All chunks are saved', 'All chunks are saved\nAll dimensions are saved\nAccessDeniedException'):
            (self.run_dir / 'fresh-launcher-output.txt').write_text(log)
            with self.assertRaisesRegex(ValueError, '저장 완료'):
                self.read('fresh')
        path = self.run_dir / 'validation-evidence.json'
        path.write_text(json.dumps(dict(json.loads(path.read_bytes()), processExit=1)))
        with self.assertRaisesRegex(ValueError, 'successful probe'):
            self.read()

    def test_incomplete_run_stops_before_opening_save(self):
        (self.run_dir / 'validation-evidence.json').unlink()
        with self.assertRaisesRegex(ValueError, '아직'):
            c.closed_run(self.run_dir, 6, 'current')

    def test_multiple_saves_and_subset(self):
        paths = [self.run_dir, self.root / 'second']
        for run in paths:
            for file in ('session.lock', 'level.dat', 'data/terrain_diffusion_world_settings.dat'):
                path = run / 'world' / file
                path.parent.mkdir(parents=True, exist_ok=True)
                path.touch()
        digest = c.sha256(self.world / 'level.dat')
        info = dict(minY=-16, height=16, scale=1, levelSha256=digest, settingsSha256=digest)

        def closed(run, profile, source, habitat_revision=0):
            self.assertEqual(habitat_revision, 0)
            return self.row, {POS}, dict(info, seed=str(paths.index(run)))

        with patch.object(c, 'closed_run', side_effect=closed), patch.object(c, 'chunks', return_value=[
                (POS, sample()), ((1, 2), sample()), ((1, 3), None)]):
            report = c.census(paths, 6)
            self.assertEqual((report['full'], report['ticked']['full'], report['skipped']), (4, 2, 2))
            self.assertEqual(report['repeatedChunks'], 0)
            self.assertEqual(report['stats'][ABSENT], {})
            self.assertEqual(report['missing'], [ABSENT])
            self.assertEqual(report['ticked']['missing'], [ABSENT])
            self.assertNotIn(ABSENT, report['points'])
            self.assertEqual(report['ticked']['stats'][LAND]['surface'], 512)
            self.assertEqual(report['runs'][1]['surveyChunksMatched'], 1)
            with self.assertRaisesRegex(ValueError, '서로 다른'):
                c.census([paths[0], paths[0]], 6)
            with patch.object(c, 'chunks', return_value=[]), self.assertRaisesRegex(ValueError, '저장되지'):
                c.census(paths, 6)
            with patch.object(c, 'closed_run', side_effect=[
                    closed(paths[0], 6, ''), (dict(self.row, independentPalette=[LAND]), {POS}, info)]):
                with self.assertRaisesRegex(ValueError, '첫 시험'):
                    c.census(paths, 6)


if __name__ == '__main__':
    unittest.main()
