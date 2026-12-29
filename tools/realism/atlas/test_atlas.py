"""python -X utf8 -B -m unittest tools.realism.atlas.test_atlas"""
import base64
from dataclasses import replace
from functools import lru_cache
import hashlib
import json
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np

from tools.realism.atlas import evidence, make, voxels


class EvidenceChecks(unittest.TestCase):
    def habitat_run(self, revision, *, reverse=False):
        order = [[1, 0], [2, 0]]
        if reverse:
            order.reverse()
        scope = ('survey', order)
        run = self.run_info(scope)
        run.row.update(naturalProfile=6, habitatRevision=revision)
        run.inputs = (run.inputs[0], {}, {}, scope, scope, None, None)
        for phase in ('fresh', 'restart'):
            run.info[phase] = dict(diagnosticInputsSha256='digest')
        run.launches = tuple(evidence.Launch((f'-PtdSurfaceAudit={phase}',
                                             f'-PtdSurfaceReverse={str(reverse).lower()}'),
                                            'jdk', ('probe',), 0) for phase in ('fresh', 'restart'))
        return run

    def test_habitat_and_repeat_require_both_launches_to_match(self):
        before = self.habitat_run(0)
        for revision in (0, 1):
            evidence.check_pair(before, self.habitat_run(revision))
            for i, phase in enumerate(('fresh', 'restart')):
                for change in ('java_home', 'diagnostics', 'command', 'digest'):
                    with self.subTest(phase=phase, change=change, revision=revision):
                        after = self.habitat_run(revision)
                        parts = list(after.launches)
                        if change == 'digest':
                            after.info[phase]['diagnosticInputsSha256'] = 'changed'
                        else:
                            value = dict(java_home='other', diagnostics=('other',),
                                         command=parts[i].command + ('-PtdHabitatSoil=true',))[change]
                            parts[i] = replace(parts[i], **{change: value})
                            after.launches = tuple(parts)
                        with self.assertRaisesRegex(ValueError, phase):
                            evidence.check_pair(before, after)
        before.row['naturalProfile'] = 5
        before.launches = ()
        evidence.check_pair(before, self.habitat_run(0))

    def test_reverse_requires_opposite_request_and_actual_order_for_each_phase(self):
        base = self.habitat_run(1)
        other = self.habitat_run(1, reverse=True)
        evidence.check_pair(base, other, reverse=True)
        evidence.check_pair(other, base, reverse=True)
        with self.assertRaises(ValueError):
            evidence.check_pair(base, other)
        with self.assertRaises(ValueError):
            evidence.check_pair(self.habitat_run(0), other, reverse=True)
        for i in (0, 1):
            chunks = list(other.inputs)
            chunks[i + 3] = base.inputs[i + 3]
            with self.assertRaisesRegex(ValueError, '청크 순서'):
                evidence.check_pair(base, replace(other, inputs=tuple(chunks)), reverse=True)
            for bad in (base.launches[i], replace(other.launches[i], command=other.launches[i].command + ('extra',))):
                launches = list(other.launches)
                launches[i] = bad
                with self.assertRaisesRegex(ValueError, '실행 옵션'):
                    evidence.check_pair(base, replace(other, launches=tuple(launches)), reverse=True)

    def test_soil_only_requires_unique_first_choices_at_generation(self):
        def launch(phase, rows, directory='soil', dropped=0):
            command = [f'-PtdSurfaceDir={directory}', '-PtdProbe.habitatTrace=true', '-PtdHabitatSoil=true']
            raw = json.dumps(dict(javaHome='jdk', command=command, diagnosticInputs=['probe'])).encode()
            stamp = dict(validationSha256=hashlib.sha256(raw).hexdigest())
            with patch.object(Path, 'read_bytes', return_value=raw):
                return evidence.launch(Path(directory), phase, dict(habitatTrace=rows, habitatDropped=dropped), stamp)

        land = dict(stage='soil.compare', x=1, z=2, detail='land biome=desert')
        shelf = dict(land, detail='shelf id=1')
        a = launch('fresh', [land, shelf])
        self.assertEqual(a.soil_choices, 2)
        self.assertEqual(a, launch('fresh', [land, shelf], 'another'))
        self.assertEqual(launch('restart', []).soil_choices, 0)
        for rows, dropped in (([], 0), ([dict(land, stage='sample.initial')], 0), ([land, land], 0), ([land], 1)):
            with self.assertRaisesRegex(ValueError, '첫 재료'):
                launch('fresh', rows, dropped=dropped)

    def test_habitat_pair_rejects_different_diagnostics_even_when_profile_matches(self):
        paths = (Path('old'), Path('new'))
        runs = [SimpleNamespace(info=dict(fresh=dict(diagnosticInputsSha256=v))) for v in ('A', 'B')]
        with (patch.object(make, 'source_fingerprint', return_value='current'),
              patch.object(make, 'read_run', side_effect=runs) as read,
              patch.object(make, 'process') as process):
            with self.assertRaisesRegex(ValueError, '진단 코드'):
                make.build([paths], Path('output.html'), habitat=True)
            self.assertEqual([t.args[1:] for t in read.call_args_list], [(6, 'current', 0), (6, 'current', 1)])
            process.assert_not_called()

    def test_second_habitat_trial_reads_only_adjacent_revisions(self):
        paths = (Path('one'), Path('two'))
        runs = [SimpleNamespace(info=dict(fresh=dict(diagnosticInputsSha256=v))) for v in ('A', 'B')]
        with (patch.object(make, 'source_fingerprint', return_value='current'),
              patch.object(make, 'read_run', side_effect=runs) as read):
            with self.assertRaisesRegex(ValueError, '진단 코드'):
                make.build([paths], Path('output.html'), habitat=True, habitat_trial=2)
            self.assertEqual([t.args[1:] for t in read.call_args_list], [(6, 'current', 1), (6, 'current', 2)])
            with self.assertRaises(ValueError):
                make.build([paths], Path('output.html'), habitat_trial=2)

    def run_info(self, scope, seed='791', hashes=None):
        info = dict(minY=-64, height=384, seed=seed, scale=1, mods=['test.jar'])
        row = dict(independentPalette=['a', 'b'], biomeSource='test')
        return evidence.Run(Path('.'), row, set(), info, (hashes or {'model': 'abc'}, scope))

    def test_plan_names_can_differ_but_chunk_order_must_match(self):
        first = dict(surveyChunks=[[0, 1], [1, 1]], surveyWant=['forest'])
        second = dict(first, surveyWant=['beach'])
        before = self.run_info(evidence.scope(first))
        evidence.check_pair(before, self.run_info(evidence.scope(second)))
        second['surveyChunks'] = second['surveyChunks'][::-1]
        with self.assertRaises(ValueError):
            evidence.check_pair(before, self.run_info(evidence.scope(second)))

    def test_profiles_alone_are_insufficient(self):
        row = dict(order=[{'x': 1, 'z': 2}], tileSize=512, sites=[[1, 1]],
                   geologySites=[[1, 1]], geologyPoints=[[16, 16]])
        key = evidence.scope(row)
        first = self.run_info(key)
        for other in (self.run_info(key, seed='792'), self.run_info(key, hashes={'model': 'changed'}),
                      self.run_info(evidence.scope(dict(row, geologyPoints=[]))),
                      self.run_info(evidence.scope(dict(row, sites=[[2, 1]])))):
            with self.assertRaises(ValueError):
                evidence.check_pair(first, other)

    def test_both_runs_require_current_source_before_extraction(self):
        paths = (Path('old'), Path('new'))
        with (patch.object(make, 'source_fingerprint', return_value='current'),
              patch.object(evidence, 'closed_run', side_effect=ValueError('stale')) as check,
              patch.object(make, 'process') as process):
            with self.assertRaisesRegex(ValueError, 'stale'):
                make.build([paths], Path('output.html'))
            check.assert_called_once_with(paths[0].resolve(), 5, 'current', 0)
            process.assert_not_called()
        with (patch.object(make, 'source_fingerprint', return_value='current'),
              patch.object(make, 'read_run', side_effect=[object(), ValueError('stale')]) as read,
              patch.object(make, 'process') as process):
            with self.assertRaisesRegex(ValueError, 'stale'):
                make.build([paths], Path('output.html'))
            read.assert_called_with(paths[1].resolve(), 6, 'current')
            process.assert_not_called()


class BlockChecks(unittest.TestCase):
    def setUp(self):
        self.palette = voxels.Palette()
        self.stone = self.palette.code('minecraft:stone')
        self.water = self.palette.code('minecraft:water')
        self.forest = voxels.IDS['terrain-diffusion-mc:ecology/temperate_forest']
        self.cave = voxels.IDS['minecraft:deep_dark']
        self.grid = np.full((4, 4, 4), self.cave, np.uint16)
        self.grid[3] = self.forest
        self.solid = np.full((16, 16, 16), self.stone, np.uint16)
        self.solid[13:] = 0

    def survey(self, blocks):
        view = object.__new__(voxels.Survey)
        view.low, view.height, view.seed = -16, 16, 781
        view.palette = self.palette
        view.samples = {(0, 0): voxels.sample(blocks, self.grid, self.palette)}
        view.read = lambda cx, cz: blocks
        return view

    def test_solid_or_lava_is_not_a_passage(self):
        stone = self.survey(self.solid)
        self.assertEqual(stone.samples[0, 0].openings.size, 0)
        lava = self.solid.copy()
        lava[5:8] = self.palette.code('minecraft:lava')
        found = {code for code, _, _ in make.candidates([stone, self.survey(lava)], (0, 0), {(0, 0)})}
        self.assertEqual(found, {self.forest})

    def test_paired_cutaway_keeps_rock_in_other_profile(self):
        for cover in (0, self.water):
            cavity = self.solid.copy()
            cavity[5:8, 4:12, 4:12] = cover
            surveys = [self.survey(self.solid), self.survey(cavity)]
            common = {(0, 0)}
            cases = {code: spot for code, _, spot in make.candidates(surveys, (0, 0), common)}
            shot = make.scene(surveys, common, 0, self.cave, cases[self.cave])
            self.assertEqual(shot['biomes'], [0, self.cave])
            self.assertEqual(shot['floors'], [-12, -12])
            self.assertEqual(shot['above'], [self.stone, cover])
            self.assertEqual(shot['size'], 16)
            self.assertEqual(shot['differences'], 3 * 8 * 8)
            self.assertLess(shot['cut'], shot['y1'])

    def test_decode_order_and_shapes(self):
        stone = 'minecraft:stone'
        snow = 'minecraft:snow'
        lower = 'minecraft:stone_slab'
        section = SimpleNamespace(blocks=[stone, snow, lower], snow=[0, 3, 0], half=[0, 0, 1],
                                  block_values=[0] * 4096, biomes=['minecraft:deep_dark'], biome_values=[0] * 64)
        section.block_values[256 + 16 + 2] = 1
        section.block_values[0] = 2
        blocks, quart = self.palette.decode(SimpleNamespace(sections={-1: section}), -16, 16)
        self.assertTrue(np.all(quart == self.cave))
        self.assertEqual(self.palette.blocks[blocks[1, 1, 2]], (snow, '3'))
        self.assertEqual(self.palette.blocks[blocks[0, 0, 0]], (lower, 'bottom'))

    def test_detail_preserves_exact_xyz_even_underwater(self):
        site, run, held = self.trial()
        blocks = self.solid.copy()
        blocks[11, 8, 8] = self.water
        details = [('물', 781, 8, -5, 8, 'water')]
        choices = {}
        for pair, tested in ((0, run), (1, held)):
            make.add_details(details, [site, self.survey(blocks)], {(0,0)}, [tested, tested], pair, choices)
        shot = choices[len(voxels.NAMES)][1]
        self.assertEqual(shot['floors'], [-5, -5])
        self.assertEqual(shot['bed'], [self.stone, self.water])
        self.assertEqual(shot['differences'], 1)
        self.assertEqual(shot['pair'], 1)
        self.assertTrue(shot['bothTicked'])

    def test_layer_starts_at_anchor_and_keeps_ice_above_both_versions(self):
        _, _, run = self.trial()
        ice = self.palette.code('minecraft:packed_ice')
        before = self.solid.copy()
        before[11:13] = self.water
        before[13] = ice
        after = before.copy()
        after[11, 7, 8] = self.stone
        modes = ('layer', 'water', 'bed', 'surface', 'cave')
        details = [(mode, 781, 8, -5, 7, mode) for mode in modes]
        chosen = {}
        make.add_details(details, [self.survey(before), self.survey(after)], {(0, 0)}, [run, run], 0, chosen)
        layer, water, bed, surface, cave = [item[1] for item in chosen.values()]
        self.assertEqual((layer['x'], layer['z'], layer['floors']), (8, 7, [-5, -5]))
        self.assertEqual(layer['bed'], [self.water, self.stone])
        self.assertEqual(layer['cut'], -5)
        self.assertEqual(layer['detail'], 'layer')
        self.assertFalse(layer['cave'])
        self.assertGreaterEqual(layer['y1'], -3)
        for shot in (water, bed, surface):
            self.assertEqual(shot['cut'], shot['y1'])
            self.assertEqual(shot['data'], layer['data'])
        self.assertEqual(cave['cut'], -3)
        for encoded in layer['data']:
            pairs = np.frombuffer(base64.b64decode(encoded), dtype='<u2').reshape(-1, 2)
            blocks = np.repeat(pairs[:, 0], pairs[:, 1]).reshape(-1, layer['size'], layer['size'])
            self.assertEqual(blocks[-3-layer['y0'], 7-layer['z0'], 8-layer['x0']], ice)

    def test_focus_uses_submerged_ground_and_open_cave_in_six(self):
        before, after = self.solid.copy(), self.solid.copy()
        self.grid[2] = self.forest
        after[12:14, 8, 8] = self.water
        after[5:8, 8, 8] = self.water
        surveys = [self.survey(before), self.survey(after)]

        def spot(code, y, views=surveys):
            return next(make.candidates(views, (0, 0), {(0, 0)}, (code, 8, y, 8)))[2]

        self.assertEqual(spot(self.forest, -5)['floors'], [-4, -5])
        self.assertEqual(spot(self.cave, -12)['biomes'], [0, self.cave])
        with self.assertRaisesRegex(ValueError, '바닥 높이'):
            spot(self.forest, -4)
        with self.assertRaisesRegex(ValueError, '열린 동굴'):
            spot(self.cave, -12, surveys[::-1])
        with self.assertRaisesRegex(ValueError, 'temperate_forest'):
            spot(voxels.IDS['minecraft:ocean'], -5)

    def trial(self):
        self.grid[2] = self.forest
        site = self.survey(self.solid)
        site.reader = None
        site.read = lru_cache()(site.read)
        run = SimpleNamespace(ticked=set(), path=Path('trial'), info=dict(seed='781', scale=1,
                              restart=dict(validationSha256='hash')), row=dict(independentPalette=set(voxels.IDS)-{''}))
        held = SimpleNamespace(**dict(vars(run), ticked={(0, 0)}))
        return site, run, held

    def test_focus_prefers_both_ticked_and_rejects_missing_chunks(self):
        requested = {self.forest: (781, 8, -4, 8)}
        errors, best = {self.forest: []}, {}
        site, run, held = self.trial()
        make.select_focus([site, site], set(), [run, run], requested, errors, {})
        self.assertIn('완성', errors[self.forest][0])
        with (patch.object(make, 'check_pair'), patch.object(make, 'stable'),
              patch.object(make, 'Survey', return_value=site)):
            for index, pair in enumerate(([held, run], [held, held], [run, held])):
                make.process(pair, index, self.palette, best, requested, errors)
        chosen = best[self.forest][1]
        self.assertEqual((chosen['x'], chosen['z'], chosen['pair']), (8, 8, 1))
        self.assertTrue(chosen['bothTicked'])

    def test_automatic_coverage_is_specific_to_the_selected_chunk(self):
        site, run, held = self.trial()
        best = {}
        with (patch.object(make, 'check_pair'), patch.object(make, 'stable'),
              patch.object(make, 'Survey', return_value=site)):
            make.process([run, held], 0, self.palette, best, {}, {})
            self.assertIs(best[self.forest][1]['bothTicked'], False)
            make.process([held, held], 1, self.palette, best, {}, {})
            make.process([held, run], 2, self.palette, best, {}, {})
        chosen = best[self.forest][1]
        self.assertIs(chosen['bothTicked'], True)
        self.assertEqual(chosen['pair'], 1)

    def test_automatic_coverage_breaks_biome_ties_before_view_quality(self):
        biome = self.forest
        both, six, five = [biome, biome], [0, biome], [biome, 0]
        for first, second in ((both, six), (six, five)):
            self.assertGreater(make.priority(biome, first, False, 0), make.priority(biome, second, True, 999))
        for case in (both, six, five):
            self.assertGreater(make.priority(biome, case, True, 0), make.priority(biome, case, False, 999))
            self.assertGreater(make.priority(biome, case, True, 1), make.priority(biome, case, True, 0))

    def test_invalid_focus_never_writes_output(self):
        name = voxels.NAMES[self.forest][0]
        request = (name, '8984794872968810960', '10151', '61', '-628')
        self.assertEqual(make.parse_focus([request])[self.forest], (8984794872968810960, 10151, 61, -628))
        with self.assertRaisesRegex(ValueError, '한 곳'):
            make.parse_focus([request, request])
        with (patch.object(make, 'source_fingerprint', return_value='current'),
              patch.object(Path, 'write_text') as write):
            with self.assertRaisesRegex(ValueError, '해당 시드'):
                make.build([], Path('atlas.html'), [request])
            write.assert_not_called()

    def test_long_runs_and_html_escaping(self):
        volume = np.full((72, 32, 32), 312, dtype=np.uint16)
        volume[0, 0, 7] = 0
        pairs = np.frombuffer(base64.b64decode(voxels.encode(volume)), dtype='<u2').reshape(-1, 2)
        np.testing.assert_array_equal(np.repeat(pairs[:, 0], pairs[:, 1]), volume.ravel())
        html = make.render(dict(run='</script><script>alert(1)</script>'))
        self.assertNotIn('<script>alert', html)
        self.assertNotIn('/*DATA*/', html)
        self.assertNotIn('src="https:', html)


if __name__ == '__main__':
    unittest.main()
