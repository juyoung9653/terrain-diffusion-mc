"""Synthetic fixture and receipt checks. No game, region writes or model calls."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from unittest.mock import patch
from types import SimpleNamespace

from . import run, verify_saved
from .realism_receipt import MINERALS, validate


def receipt():
    water = dict(x=-2, z=1, bed=68, water=70, material='minecraft:clay', cap='minecraft:water',
                 column=['minecraft:clay']*3 + ['minecraft:water']*2, sourceBlocks=2)
    edge = dict(x=-3, z=1, low=69, materials=['minecraft:stone']*2, outerX=-4, outerZ=1,
                outerBlock='minecraft:grass_block', outerFlowing=False)
    measurement = dict(water=[water], banks=[edge], leaks=0, missingSources=0, openBeds=0, currentMarkers=0,
                       unexpectedTops=0, checkedBankBlocks=2)
    geology = dict(cx=-1, cz=0, minY=-3, maxY=-2, scanned=512, ores={'minecraft:iron_ore':1},
                   minerals=dict.fromkeys(MINERALS,0), witnesses={'minecraft:iron_ore':[-9,-3,2]})
    return dict(success=True, seed=103, phase='fresh', scale=1, tickingTicks=100, version=10, naturalProfile=3,
                samples=[dict(x=-6,z=1,water=71,bed=69,ice=False)], projection=.2, initialCount=1, checkedCenters=2,
                sites=[[-1,0]], plan=[], curves=[], chunk=[-1,0], samplePoints=[], metrics=dict(tilesLoaded=1),
                structures=True, crossings=[{}], sharedCurves=1,
                village=dict(support=1,supportSites=[{}],locate=True,roundTrip=True,foundationColumns=4),
                stillWaterInRiverChunks=1,geologySites=[[-1,0]],geologyPoints=[],geology=[geology],
                lakeFound=True,lakePlan=dict(x=-2,z=1,waterY=70),lakeOpenDirections=3,
                lakeInitial=deepcopy(measurement),lakeFinal=measurement,findCommand='td-find lake 64',
                findResult=dict(kind='lake',x=-2,y=70,z=1,distance=0,evidence='blocks'))


class RealismTest(unittest.TestCase):
    def test_reef_prediction_requires_real_samples_in_both_stages(self):
        name = 'minecraft:warm_ocean'
        plan = dict(seed=103, windows=[[0, 0]], want=[name], sites=[[0, 0]], reefSearch=True)
        point = dict(x=16, z=0, bedY=52, temperature=26.0, exposure=.35)
        other = dict(point, x=32, exposure=.80)
        window = dict(x0=0, z0=0, sampled=65536, marine=40, warm=32, depth10to12=17,
                      candidateChunks=2, calm=1, calmChunks=1, hits=1, calmHits=1,
                      selected=[point], byCount=[other], byCountHits=16, byCountCalmHits=0,
                      selectionChanged=True, otherCandidateChunk=True)
        observed = dict(x=16, z=0, floorY=52, biome=name, waterMask=15, waterDepthCapped13=10,
                        floorToPlusFour=['sand'] + ['water'] * 4)
        data = dict(naturalProfile=6, scale=1, structures=True, independentPalette=run.independent_palette(),
                    surveySites=plan['sites'], surveyWindows=plan['windows'], surveyWant=plan['want'],
                    surveyChunks=[[0, 0], [1, 0]], surveyHeight=384, surveyMissing=[], predictedChunks={},
                    reefWindows=[window], reefSamples=[dict(observed, stage='initial')],
                    surveyMeasurements=[dict(cx=x, cz=0, tickingTicks=100, quartBiomes={name:1536},
                                             surfaceBiomes={name:256}) for x in (0, 1)])
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'plan.json'
            path.write_text(json.dumps(plan))
            self.assertEqual(run.survey_plan(path, 103), plan)
            path.write_text(json.dumps(dict(plan, windows=[[0, 0], [1020, 0]])))
            with self.assertRaises(ValueError):
                run.survey_plan(path, 103)
            def check():
                return run.check_survey(data, plan, 'fresh', path)
            self.assertEqual(check(), 'incomplete_reef_samples')
            data['reefSamples'].append(dict(observed, stage='tick100'))
            self.assertEqual(check(), 'success')
            point['exposure'] = .40
            self.assertEqual(check(), 'wrong_reef_exposure')
            point['exposure'] = .35
            window['calmHits'] = 0
            self.assertEqual(check(), 'invalid_reef_counts')

    def test_watched_blocks_need_both_snapshots_in_requested_order(self):
        names = ['minecraft:beach']
        plan = dict(seed=103, windows=[], want=names, sites=[[-1, 0], [0, 0]], watch=[[-1, 70, 0]])
        rows = [dict(cx=x, cz=0, tickingTicks=100, quartBiomes={names[0]:1536}, surfaceBiomes={names[0]:256})
                for x in (0, -1)]
        seen = [dict(seq=i, stage=stage, x=-1, y=70, z=0, detail='sample')
                for i, stage in enumerate(('sample.initial','sample.tick100'), 1)]
        d = dict(success=True, structures=True, phase='fresh', seed=103, naturalProfile=6, scale=1, version=12,
                 surveySites=plan['sites'], surveyWindows=[], surveyWant=names, surveyHeight=384,
                 surveyMissing=[], surveyMeasurements=rows, surveyChunks=[[0, 0],[-1, 0]], predictedChunks={},
                 biomeSource='probe', tickingTicks=100, independentPalette=run.independent_palette(),
                 habitatRevision=1, habitatWatch=plan['watch'], habitatDropped=0, habitatTrace=seen,
                 habitatCurrents=[dict(phase=s, cx=x, cz=0, moving=[1], water=[1], ice=[])
                                  for s in ('initial', 'tick100') for x in (0, -1)],
                 habitatCodec=dict(legacyRoundTrips=list(range(1, 7)), trialRoundTrips=[1, 2], rejected=8))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'sample.json'
            path.write_text(json.dumps(plan))
            self.assertEqual(run.survey_plan(path, 103), plan)
            for watch in ([], [[-17, 70, 0]], [[0, 65, 0]]*2, [[0, '65', 0]]):
                path.write_text(json.dumps(dict(plan, watch=watch)))
                with self.assertRaises(ValueError):
                    run.survey_plan(path, 103)

            def check(reverse=True, revision=1):
                path.write_text(json.dumps(d))
                return run.check(path, 103, 'fresh', 1, True, 6, [], independent=True, survey=plan,
                                 habitat_revision=revision, trace=plan['watch'], reverse=reverse)
            self.assertEqual(check(), 'success')
            self.assertEqual(check(False), 'wrong_survey_order')
            self.assertEqual(check(revision=0), 'wrong_habitat_revision')
            d['habitatCurrents'][0]['ice'] = [1]
            self.assertEqual(check(), 'invalid_current_observation')
            d['habitatCurrents'][0]['ice'] = []
            removed = d['habitatCurrents'].pop()
            self.assertEqual(check(), 'missing_current_observation')
            d['habitatCurrents'].append(removed)
            d['habitatCodec']['rejected'] = 3
            self.assertEqual(check(), 'invalid_habitat_codec')
            d['habitatCodec']['rejected'] = 8
            d['habitatRevision'] = 2
            self.assertEqual(check(revision=2), 'success')
            d['habitatCodec']['trialRoundTrips'] = [1]
            self.assertEqual(check(revision=2), 'invalid_habitat_codec')
            d['habitatCodec']['trialRoundTrips'] = [1, 2]
            d['habitatRevision'] = 1
            d['habitatDropped'] = 1
            self.assertEqual(check(), 'incomplete_habitat_trace')
            d['habitatDropped'] = 0
            seen.pop()
            self.assertEqual(check(), 'incomplete_habitat_tick100')

    def test_biome_survey_distinguishes_predictions_and_ticking_chunks(self):
        names = ['minecraft:beach', 'minecraft:deep_dark']
        plan = dict(seed=103, windows=[[-1024, 0]], want=names, sites=[[-1, 0]])
        row = dict(cx=-1, cz=0, tickingTicks=100, quartBiomes={names[0]:1536}, surfaceBiomes={names[0]:256})
        d = dict(success=True, structures=True, phase='fresh', seed=103, naturalProfile=6, scale=1, version=12,
                 surveySites=plan['sites'], surveyWindows=plan['windows'], surveyWant=names, surveyHeight=384,
                 surveyMissing=names[1:], surveyMeasurements=[row], surveyChunks=[[-1, 0]],
                 predictedChunks={names[1]:[-1, 0, 1]}, biomeSource='probe', tickingTicks=100,
                 independentPalette=run.independent_palette())
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'plan.json'
            path.write_text(json.dumps(plan))
            self.assertEqual(run.survey_plan(path, 103), plan)
            with self.assertRaises(ValueError):
                run.survey_plan(path, 104)
            path = Path(tmp) / 'surface-fresh.json'
            def check():
                path.write_text(json.dumps(d))
                return run.check(path, 103, d['phase'], 1, True, 6, [], independent=True, survey=plan)
            self.assertEqual(check(), 'success')
            path = Path(tmp) / 'surface-restart.json'
            d['phase'] = 'restart'
            self.assertEqual(check(), 'success')
            d['surveyMissing'] = []
            self.assertEqual(check(), 'unaccounted_biome')
            row['quartBiomes'] = {names[0]:1535, names[1]:1}
            self.assertEqual(check(), 'changed_saved_biomes')
            row['tickingTicks'] = 99
            self.assertEqual(check(), 'insufficient_survey_ticks')

    def test_witness_requires_both_stages_and_neighbours(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'surface-fresh.json'
            d = receipt()
            item = dict(xyz=[-2,70,1], blocks=['minecraft:water']*9, water=8, source=True,
                        flowX=0, flowZ=0, markerX=0, markerZ=0)
            def check():
                path.write_text(json.dumps(d))
                return run.check(path,103,'fresh',1,True,3,[],witness=[item['xyz']])
            d['witnessInitial'] = [item]
            self.assertEqual(check(), 'invalid_witnessFinal')
            d['witnessFinal'] = [deepcopy(item)]
            self.assertEqual(check(), 'success')
            item['blocks'].pop()
            self.assertEqual(check(), 'invalid_witnessInitial')

    def test_dedicated_independent_preset(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / 'source'
            for name in ('config/terrain-diffusion-mc.properties', 'config/terrain-diffusion-structures.json',
                         'mods/example.jar', 'mods/Terralith_test.jar',
                         *('terrain-diffusion-models/' + f for f in (
                             'base_model.onnx', 'coarse_model.onnx', 'decoder_model.onnx',
                             'pipeline_data.json', 'world_pipeline_config.json'))):
                file = source / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(name.encode())
            original = Path('world/datapacks/td-probe-world-preset') / run.PRESET
            pair = []
            for profile in (3, 4, 5, 6):
                folder = Path(tmp) / str(profile)
                run.prepare(source, folder, 95137, 1, True, ['example.jar'], profile)
                settings = run.probe_preset(folder, profile, 1)
                self.assertFalse((folder / original).exists())
                self.assertIn('level-type=terrain-diffusion-mc:td_surface_probe',
                              (folder / 'server.properties').read_text().splitlines())
                biome = settings['dimensions']['minecraft:overworld']['generator']['biome_source']
                self.assertNotIn('habitat_revision', biome)
                self.assertEqual(biome.pop('biome_profile'), profile)
                meta = json.loads((folder / 'input-manifest.json').read_bytes())
                self.assertEqual((meta.pop('naturalProfile'), meta['seed'], meta['mods']),
                                 (profile, 95137, ['example.jar']))
                self.assertEqual(meta['sha256'].pop(run.PROBE_PRESET), run._sha256(folder / run.PROBE_PRESET))
                pair.append((settings, meta))
                with self.assertRaises(ValueError):
                    run.probe_preset(folder, 4 if profile == 3 else 3, 1)
                (folder / 'server.properties').write_text('level-type=terrain-diffusion-mc:terrain_diffusion\n')
                with self.assertRaises(ValueError):
                    run.probe_preset(folder, profile, 1)
            self.assertEqual(pair[0], pair[1])
            self.assertEqual(pair[1], pair[2])
            self.assertEqual(pair[2], pair[3])
            second = Path(tmp) / 'dryland'
            run.prepare(source, second, 95137, 1, True, ['example.jar'], 6, 2)
            run.validate_preset(run.probe_preset(second, 6, 1), 6, 2)
            self.assertEqual(json.loads((second / 'input-manifest.json').read_bytes())['habitatRevision'], 2)
            hab = Path(tmp) / 'habitat'
            run.prepare(source, hab, 95137, 1, True, ['example.jar'], 6, 1)
            settings = run.probe_preset(hab, 6, 1)
            meta = json.loads((hab / 'input-manifest.json').read_bytes())
            run.validate_preset(settings, 6, 1)
            self.assertEqual(meta.pop('habitatRevision'), 1)
            self.assertEqual(meta.pop('naturalProfile'), 6)
            self.assertEqual(meta['sha256'].pop(run.PROBE_PRESET), run._sha256(hab / run.PROBE_PRESET))
            self.assertEqual(meta, pair[3][1])
            with self.assertRaises(ValueError):
                run.validate_preset(settings, 6, 0)
            biome = settings['dimensions']['minecraft:overworld']['generator']['biome_source']
            for changed in (dict(ecology_showcase='desert'), dict(terralith=True), dict(habitat_revision=True),
                            dict(natural_biomes=False), dict(biome_profile=5)):
                old = biome.copy()
                biome.update(changed)
                with self.assertRaises(ValueError):
                    run.validate_preset(settings, biome['biome_profile'], 1)
                biome.clear()
                biome.update(old)
            for profile, infinite, mods in ((1, False, []), (1, True, []), (2, True, []),
                                            (3, True, ['Terralith_test.jar'])):
                folder = Path(tmp) / f'legacy-{profile}-{infinite}'
                run.prepare(source, folder, 95137, 2, infinite, mods, profile)
                self.assertTrue((folder / original).is_file())
                settings = json.loads((folder / original).read_bytes())
                expected = dict(type='terrain-diffusion-mc:terrain_diffusion', biome_profile=2)
                if infinite:
                    expected.update(natural_biomes=True, biome_profile=profile, terralith=bool(mods))
                self.assertEqual(settings['dimensions']['minecraft:overworld']['generator']['biome_source'], expected)
                self.assertFalse((folder / run.PROBE_PRESET).exists())
                self.assertIn('level-type=terrain-diffusion-mc:terrain_diffusion',
                              (folder / 'server.properties').read_text().splitlines())

            for name in ('config/simple_datapacks.json', 'config/td-rpg-worldgen/compat.zip',
                         'mods/simple-datapacks-test.jar'):
                path = source / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(name.encode())
            for simple in (False, True):
                folder = Path(tmp) / f'bundled-{simple}'
                mods = ['Terralith_test.jar'] + (['simple-datapacks-test.jar'] if simple else [])
                run.prepare(source, folder, 95137, 2, True, mods, 6, 2, bundled_default=True)
                self.assertFalse((folder / 'world').exists())
                self.assertIn('level-type=terrain-diffusion-mc:terrain_diffusion',
                              (folder / 'server.properties').read_text().splitlines())
                meta = json.loads((folder / 'input-manifest.json').read_bytes())
                self.assertIs(meta['bundledDefault'], True)
                self.assertEqual((meta['scale'], meta['naturalProfile'], meta['habitatRevision']), (2, 6, 2))
                for key in ('config/simple_datapacks.json', 'config/td-rpg-worldgen/compat.zip'):
                    self.assertNotIn(key, meta['sha256'])
            with self.assertRaises(ValueError):
                run.prepare(source, Path(tmp) / 'invalid', 95137, 2, True, [], 6, 0, bundled_default=True)

    def test_bundled_surface_pack_and_reuse(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / 'source'
            for name in ('config/terrain-diffusion-mc.properties', 'config/terrain-diffusion-structures.json',
                         *('terrain-diffusion-models/' + f for f in (
                             'base_model.onnx', 'coarse_model.onnx', 'decoder_model.onnx',
                             'pipeline_data.json', 'world_pipeline_config.json'))):
                path = source / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(name.encode())
            pack = root / 'surface.zip'
            with zipfile.ZipFile(pack, 'w') as archive:
                archive.writestr('pack.mcmeta', '{"pack":{"pack_format":48}}')
                archive.writestr('data/terrain-diffusion-mc/worldgen/noise_settings/terrain_diffusion.json', '{}')
            folder = root / 'build/structure-density/bundled'
            with self.assertRaises(ValueError):
                run.prepare(source, folder, 95137, 2, True, [], 6, 2, surface_pack=pack)
            run.prepare(source, folder, 95137, 2, True, [], 6, 2, bundled_default=True, surface_pack=pack)
            meta = json.loads((folder / 'input-manifest.json').read_bytes())
            key = 'world/datapacks/surface.zip'
            self.assertEqual(meta['sha256'][key], run._sha256(pack))
            self.assertEqual((folder / key).read_bytes(), pack.read_bytes())
            argv = ['run.py', 'bundled', '--source', str(source), '--java-home', tmp, '--seed', '95137',
                    '--bundled-default', '--with-surface-pack', str(pack)]
            with (patch.object(run, 'ROOT', root), patch.object(run.sys, 'argv', argv),
                  patch.object(run, 'environment'), patch.object(run, 'exclusive_lock'),
                  patch.object(run, 'gradle_command'), patch.object(run, 'run_suite', return_value=7) as suite):
                self.assertEqual(run.main(), 7)
                with zipfile.ZipFile(pack, 'a') as archive:
                    archive.writestr('compat-manifest.json', '{}')
                with self.assertRaisesRegex(ValueError, 'matching surface pack'):
                    run.main()
                with zipfile.ZipFile(pack, 'a') as archive:
                    archive.writestr(run.PRESET, '{}')
                with self.assertRaisesRegex(ValueError, 'without world presets'):
                    run.main()
                suite.assert_called_once()
            with self.assertRaisesRegex(ValueError, 'without world presets'):
                run.prepare(source, root / 'reject', 95137, 2, True, [], 6, 2, bundled_default=True, surface_pack=pack)

    def test_still_water_is_not_a_current(self):
        d = receipt()
        self.assertEqual(validate(d)['sources'],2)
        for field in ('leaks','missingSources','openBeds','currentMarkers','unexpectedTops'):
            bad = deepcopy(d)
            bad['lakeInitial'][field] = bad['lakeFinal'][field] = 1
            with self.assertRaises(ValueError):
                validate(bad)
        d['lakeFinal']['water'][0]['sourceBlocks'] = 1
        with self.assertRaises(ValueError):
            validate(d)

    def test_reject_plan_or_mislocated_search_hit(self):
        for key, val in [('evidence','model'), ('x',-5), ('distance',1)]:
            bad = receipt()
            bad['findResult'][key] = val
            with self.assertRaises(ValueError):
                validate(bad)

    def test_recount_saved_blocks(self):
        d = receipt()
        states = {(-9,-3,2):'minecraft:iron_ore',(-4,70,1):'minecraft:grass_block'}
        for i, value in enumerate(d['lakeFinal']['water'][0]['column']):
            states[-2,i+66,1] = value
        chunk = SimpleNamespace(state=lambda x,y,z:states.get((x,y,z),'minecraft:stone'))
        with patch.object(verify_saved,'chunk',return_value=chunk):
            self.assertEqual(verify_saved.read_realism(None,d)['ores']['minecraft:iron_ore'],1)
            states[-5,-2,8] = MINERALS[0]
            with self.assertRaises(ValueError):
                verify_saved.read_realism(None,d)
            del states[-5,-2,8]
            states[-3,69,1] = 'minecraft:air'
            with self.assertRaises(ValueError):
                verify_saved.read_realism(None,d)

    def test_restart_and_required_point(self):
        with tempfile.TemporaryDirectory() as tmp:
            before = receipt()
            path = Path(tmp)/'surface-fresh.json'
            path.write_text(json.dumps(before))
            self.assertEqual(run.check(path,103,'fresh',1,True,3,[],[1,2]),'wrong_realism_sites')
            path = Path(tmp)/'surface-restart.json'
            before['phase'] = 'restart'
            path.write_text(json.dumps(before))
            self.assertEqual(run.check(path,103,'restart',1,True,3,[],[-2,1]),'success')
            before['geology'][0]['ores']['minecraft:iron_ore'] = 2
            path.write_text(json.dumps(before))
            self.assertEqual(run.check(path,103,'restart',1,True,3,[],[-2,1]),'changed_after_restart_geology')

    def test_absence_is_explicit_and_does_not_invent_minerals(self):
        d = receipt()
        for key in list(d):
            if key.startswith(('lake','find')):
                del d[key]
        d['lakeFound'] = False
        self.assertIsNone(validate(d)['lake'])
        self.assertEqual(sum(validate(d)['minerals'].values()),0)
        d['geology'][0]['witnesses'].clear()
        with self.assertRaises(ValueError):
            validate(d)


if __name__ == '__main__':
    unittest.main()
