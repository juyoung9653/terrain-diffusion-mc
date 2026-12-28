"""Fresh, Streams-free TD river integration check, including restart without the opt-in flag."""
import argparse
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path[:0] = [str(ROOT / 'tools'), str(ROOT)]
from probe_suite import Job, atomic_json, environment, exclusive_lock, gradle_command, prepared_run, run_suite
from streams_probe.prepare import write_fresh_scale_marker, write_world_preset
from chunk_profile.independent import PRESET, validate_preset
from structure_placement.prepare_fixture import DIRECTORIES, _atomic_copy, _sha256, _walk_files
if __package__:
    from .realism_receipt import validate, REALISM_KEYS, PROBE_ID, PROBE_PRESET, probe_preset
else:
    from realism_receipt import validate, REALISM_KEYS, PROBE_ID, PROBE_PRESET, probe_preset


def prepare(source, target, seed, scale, infinite, mods, profile):
    # A level.dat clone cannot exercise the new-world gate. Use the same verified
    # fixture copier for assets, then create only a scale marker and a fresh preset.
    models = source / 'terrain-diffusion-models'
    config = source / 'config/terrain-diffusion-mc.properties'
    names = ['base_model.onnx', 'coarse_model.onnx', 'decoder_model.onnx',
             'pipeline_data.json', 'world_pipeline_config.json']
    if re.search(r'(?mi)^\s*(inference\.)?decoder_precision\s*=\s*fp16', config.read_text(encoding='utf-8')):
        names.append('decoder_model_fp16.onnx')
    inputs = [config, *(models / name for name in names)]
    if infinite:
        inputs.append(source / 'config/terrain-diffusion-structures.json')
    inputs.extend(source / 'mods' / name for name in mods)
    for prefix, rel in [('c2me-', 'c2me.toml'), ('lithostitched-', 'lithostitched.json'),
                        ('moogsstructurelib-', 'moogs_structures.json'), ('t_and_t-', 'towns_and_towers')]:
        if any(name.lower().startswith(prefix) for name in mods):
            path = source / 'config' / rel
            inputs.extend(_walk_files(path) if path.is_dir() else [path])
    if not all(path.is_file() for path in inputs):
        raise ValueError('Missing model or TD configuration')
    target.mkdir(parents=True, exist_ok=False)
    for folder in DIRECTORIES:
        (target / folder).mkdir()
    for path in inputs:
        _atomic_copy(path, target / path.relative_to(source), _sha256(path))
    (target / 'eula.txt').write_text('eula=true\n', encoding='ascii')
    terralith = any(name.lower().startswith('terralith_') for name in mods)
    independent = infinite and profile in (3, 4, 5, 6) and not terralith
    level_type = PROBE_ID if independent else 'terrain-diffusion-mc:terrain_diffusion'
    (target / 'server.properties').write_text(
        'server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nlevel-name=world\n'
        f'level-type={level_type}\n'
        f'generate-structures={str(infinite).lower()}\n'
        f'level-seed={seed}\nspawn-protection=0\nview-distance=2\nsimulation-distance=2\n'
        'max-tick-time=-1\nallow-nether=false\nspawn-animals=false\nspawn-monsters=false\n', encoding='ascii')
    write_fresh_scale_marker(target / 'world/data/terrain_diffusion_world_settings.dat', scale)
    preset = write_world_preset(target / 'world/datapacks/td-probe-world-preset', scale=scale, fixed_biome=None)
    if infinite:
        # Match the natural TD worlds used for this test. The bare server preset is legacy.
        settings = json.loads(preset.read_text(encoding='utf-8'))
        if independent:
            bundled = ROOT / 'neoforge/src/main/resources/compat/td_independent' / PRESET
            selected = json.loads(bundled.read_text(encoding='utf-8'))
            validate_preset(selected)
            selected['dimensions']['minecraft:overworld']['generator']['biome_source']['biome_profile'] = profile
            # Exercise the shipped preset with the requested historical or current profile and scale.
            selected['dimensions']['minecraft:overworld']['type'] = settings['dimensions']['minecraft:overworld']['type']
            settings = selected
            # Rename only the template just created inside this fresh fixture.
            preset = preset.rename(target / PROBE_PRESET)
        else:
            biome = settings['dimensions']['minecraft:overworld']['generator']['biome_source']
            biome.update(natural_biomes=True, biome_profile=profile, terralith=terralith)
        atomic_json(preset, settings)
        if independent:
            validate_preset(probe_preset(target, profile, scale), profile)
    hashes = {p.relative_to(target).as_posix(): _sha256(p) for p in _walk_files(target)}
    atomic_json(target / 'input-manifest.json', dict(version=1, seed=seed, scale=scale, mods=mods,
                generateStructures=infinite, naturalProfile=profile if infinite else 0,
                cacheMode='fresh river cache; fresh chunks', sha256=hashes))
    for name, digest in hashes.items():
        if _sha256(target / name) != digest:
            raise ValueError('Changed input: ' + name)
    print('Verified inputs', seed, 'scale', scale, 'structures', infinite, len(hashes),
          'files,', len(mods), 'extra mods, fresh terrain', flush=True)


def independent_palette():
    directory = ROOT / 'common/src/main/resources/data/terrain-diffusion-mc/worldgen/biome'
    expected = {'terrain-diffusion-mc:' + p.relative_to(directory).with_suffix('').as_posix()
                for kind in ('ecology', 'cave') for p in (directory / kind).glob('*.json')}
    expected.update('minecraft:' + name for name in (
        'ocean', 'warm_ocean', 'lukewarm_ocean', 'cold_ocean', 'frozen_ocean', 'deep_ocean',
        'deep_lukewarm_ocean', 'deep_cold_ocean', 'deep_frozen_ocean', 'beach', 'snowy_beach',
        'stony_shore', 'lush_caves', 'dripstone_caves', 'deep_dark'))
    return sorted(expected)


def survey_plan(path, seed):
    data = json.loads(path.read_bytes())
    if set(data) != {'seed', 'windows', 'sites', 'want'} or data['seed'] != seed:
        raise ValueError('Survey must name this seed, windows, sites and want')
    for key, limit in (('windows', 32), ('sites', 64)):
        points = data[key]
        if (not isinstance(points, list) or len(points) > limit or
                any(not isinstance(p, list) or len(p) != 2 or
                    any(type(i) is not int or abs(i) > 29_990_000 or (key == 'windows' and i % 4)
                        for i in p) for p in points)):
            raise ValueError('Bad survey coordinates for ' + key)
    if (not data['sites'] or not isinstance(data['want'], list) or
            not set(data['want']) <= set(independent_palette()) or len(set(data['want'])) != len(data['want'])):
        raise ValueError('Provide a control site and unique, registered biome names')
    return data


def check_survey(data, plan, phase, path):
    for key in ('sites', 'windows', 'want'):
        if data['survey' + key.title()] != plan[key]:
            return 'changed_survey_' + key
    actual = data['surveyChunks']
    fixed = {(x // 16, z // 16) for x, z in plan['sites']}
    predicted = data['predictedChunks']
    if not set(predicted) <= set(plan['want']):
        return 'unexpected_biome_target'
    for x, z, count in predicted.values():
        if not 1 <= count <= 16 or not any(a <= 16*x+15 and 16*x < a+1024 and b <= 16*z+15 and 16*z < b+1024
                                           for a, b in plan['windows']):
            return 'prediction_outside_survey'
    expected = fixed | {(x, z) for x, z, _ in predicted.values()}
    rows, height = data['surveyMeasurements'], data['surveyHeight']
    if (not data['structures'] or height <= 0 or height % 16 or len(expected) != len(actual)
            or set(map(tuple, actual)) != expected or [[r['cx'], r['cz']] for r in rows] != actual):
        return 'incomplete_survey_chunks'
    seen = set()
    for row in rows:
        if row['tickingTicks'] < 100:
            return 'insufficient_survey_ticks'
        for name, count in [('quartBiomes', height * 4), ('surfaceBiomes', 256)]:
            counts = row[name]
            if sum(counts.values()) != count or any(type(v) is not int or v <= 0 for v in counts.values()):
                return 'incomplete_survey_counts'
            seen.update(counts)
    if not seen <= set(data['independentPalette']) or set(data['surveyMissing']) != set(plan['want']) - seen:
        return 'unaccounted_biome'
    if phase == 'restart':
        first = json.loads((path.parent / 'surface-fresh.json').read_bytes())
        if (first['surveyChunks'] != actual or first['predictedChunks'] != predicted or
                [r['quartBiomes'] for r in first['surveyMeasurements']] != [r['quartBiomes'] for r in rows]):
            return 'changed_saved_biomes'
    print(f"Survey {phase}, {len(actual)} ticking chunks, {len(seen)} biomes, missing {data['surveyMissing']}", flush=True)
    return 'success'


def check(path, seed, phase, scale, infinite, profile, sample_points, lake=None, geology=(),
          independent=False, witness=(), survey=None):
    data = json.loads(path.read_text(encoding='utf-8'))
    if (data.get('success') is not True or data['seed'] != seed or data['phase'] != phase
            or data['scale'] != scale or data['tickingTicks'] < 100):
        return 'invalid_surface_result'
    if independent and (data.get('independentPalette') != independent_palette() or not data.get('biomeSource')):
        return 'invalid_independent_palette'
    if survey is not None:
        if (not independent or data['naturalProfile'] != profile
                or data['version'] != {3: 10, 4: 11, 5: 11, 6: 12}[profile]):
            return 'wrong_survey_profile'
        return check_survey(data, survey, phase, path)
    if (not data['samples'] or data['projection'] <= 0 or data['initialCount'] != len(data['samples'])
            or data['checkedCenters'] < 2):
        return 'invalid_surface_result'
    for key in ('witnessInitial', 'witnessFinal'):
        rows = data.get(key, [])
        if ([r['xyz'] for r in rows] != list(witness) or any(len(r['blocks']) != 9
                or not 0 <= r['water'] <= 8 or type(r['source']) is not bool
                or any(not -1 <= r[k] <= 1 for k in ('flowX','flowZ','markerX','markerZ')) for r in rows)):
            return 'invalid_' + key
    stable = ['plan', 'curves', 'samples', 'chunk', 'sites', 'checkedCenters']
    if independent:
        stable.extend(['biomeSource', 'independentPalette'])
    if infinite:
        wet = {(s['x'], s['z']) for s in data['samples']}
        if data.get('samplePoints') != sample_points or any(tuple(p) not in wet for p in sample_points):
            return 'missing_requested_river_sample'
        if (data['version'] != {3: 10, 4: 11, 5: 11, 6: 12}.get(profile, 9) or data['naturalProfile'] != profile
                or not data['structures'] or not data['crossings']
                or not data['sharedCurves'] or not data['village']['support']
                or len(data['village']['supportSites']) != data['village']['support']
                or not data['village']['locate'] or not data['village']['roundTrip']
                or not data['village']['foundationColumns']):
            return 'missing_river_structure_evidence'
        if phase == 'restart' and not data['metrics']['tilesLoaded']:
            return 'terrain_not_restored'
        stable.extend(['crossings', 'sharedCurves', 'village', 'samplePoints'])
        if profile >= 3:
            try:
                evidence = validate(data)
            except (KeyError, ValueError, TypeError, IndexError) as failure:
                print('Invalid realism data',failure,flush=True)
                return 'invalid_realism_evidence'
            if (lake is not None and evidence['lake'] != list(lake)) or data['geologyPoints'] != list(geology):
                return 'wrong_realism_sites'
            stable.extend(k for k in REALISM_KEYS if k in data)
            print(f'Profile {profile} blocks', phase, evidence, flush=True)
    elif phase == 'fresh' and data['projected']:
        rows = data['projected']
        if ([r['scale'] for r in rows] != list(range(1, 7)) or
                any(r['dry'] or r['rises'] or not r['sampled'] for r in rows)):
            return 'discontinuous_projected_channel'
    if phase == 'restart':
        before = json.loads((path.parent / 'surface-fresh.json').read_text(encoding='utf-8'))
        for key in stable:
            if data[key] != before.get(key):
                return 'changed_after_restart_' + key
    liquid = sum(s['water'] - int(s['ice']) > s['bed'] for s in data['samples'])
    print('Surface river audit', phase, data['sites'], liquid, 'flowing columns,',
          sum(s['ice'] for s in data['samples']), 'ice caps, item displacement along flow',
          data['projection'], flush=True)
    return 'success'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('name')
    parser.add_argument('--source', required=True, type=Path)
    parser.add_argument('--java-home', required=True)
    parser.add_argument('--neoforge-version', default='21.1.249')
    parser.add_argument('--seed', type=int, default=8984794872968810960)
    parser.add_argument('--scale', type=int, choices=range(1, 7), default=1)
    parser.add_argument('--infinite', action='store_true', help='Enable structures and test adjacent river tiles')
    parser.add_argument('--biome-profile', type=int, choices=(1, 2, 3, 4, 5, 6), default=1, help='Natural biome version for --infinite')
    parser.add_argument('--window', type=int, nargs=4, metavar=('X', 'Z', 'NX', 'NZ'),
                        help='Minimum tile coordinates and tile counts for the infinite-world audit')
    parser.add_argument('--reverse', action='store_true', help='Request tiles in reverse order on first launch')
    parser.add_argument('--sample', type=int, nargs=2, metavar=('X', 'Z'), action='append', default=[],
                        help='Also verify the wet column at these world coordinates and its entire chunk')
    parser.add_argument('--lake', type=int, nargs=2, metavar=('X', 'Z'),
                        help='Require this exact lake low point, even outside the river window (profile 3)')
    parser.add_argument('--geology', type=int, nargs=2, metavar=('X', 'Z'), action='append', default=[],
                        help='Include a 3x3 chunk square around these block coordinates in the mineral census (max 4)')
    parser.add_argument('--witness', type=int, nargs=3, metavar=('X', 'Y', 'Z'), action='append', default=[],
                        help='Record blocks, fluid and current at initial and final ticks (max 32)')
    parser.add_argument('--biome-survey', type=Path,
                        help='Separate independent biome survey with control sites and optional search windows')
    parser.add_argument('--with-mod', action='append', default=[], help='Exact file name under the instance mods directory')
    parser.add_argument('--origin-x', type=int, help='Minimum world X in blocks (default -512 times scale)')
    parser.add_argument('--origin-z', type=int, help='Minimum world Z in blocks (default -1536 times scale)')
    parser.add_argument('--size', type=int, default=2048)
    parser.add_argument('--spacing', type=int, default=32)
    args = parser.parse_args()
    if args.infinite and (args.origin_x is not None or args.origin_z is not None or
                          args.spacing != 32 or args.size != 2048):
        parser.error('Use --window to select the infinite-world test area')
    if (args.window or args.reverse or args.sample) and not args.infinite:
        parser.error('--window, --reverse and --sample require --infinite')
    if (args.lake or args.geology or args.witness) and not (args.infinite and args.biome_profile >= 3):
        parser.error('--lake, --geology and --witness require --infinite --biome-profile 3, 4, 5 or 6')
    if len(args.witness) > 32 or any(abs(n) > 29_990_000 for point in args.witness for n in point):
        parser.error('Use valid world coordinates and no more than 32 witness points')
    survey = None
    if args.biome_survey:
        if (not args.infinite or args.biome_profile < 3 or args.sample or args.geology or args.lake
                or args.witness or args.reverse or args.window or
                any(m.lower().startswith('terralith_') for m in args.with_mod)):
            parser.error('--biome-survey requires an independent infinite world with no river test options')
        args.biome_survey = args.biome_survey.resolve()
        if not args.biome_survey.is_relative_to(ROOT) or not args.biome_survey.is_file():
            parser.error('Survey plan must be a file in this workspace')
        survey = survey_plan(args.biome_survey, args.seed)
    if len(args.geology) > 4 or any(abs(n) > 29_990_000 for pair in [args.lake or [], *args.geology] for n in pair):
        parser.error('Use valid world coordinates and no more than four additional geology points')
    if args.biome_profile >= 4 and (not args.infinite or any(m.lower().startswith('terralith_') for m in args.with_mod)):
        parser.error('Profiles 4–6 require an independent infinite world')
    if args.infinite:
        args.window = args.window or [3, 0, 2, 2]
        if not all(1 <= n <= 6 for n in args.window[2:]) or args.window[2:] == [1, 1]:
            parser.error('Choose 1..6 tiles per axis and at least two in total')
    mods = sorted(set(args.with_mod))
    if any(not re.fullmatch(r'[^/\\:]+\.jar', name) for name in mods):
        parser.error('Expected a mod JAR file name')
    if args.origin_x is None:
        args.origin_x = -512 * args.scale
    if args.origin_z is None:
        args.origin_z = -1536 * args.scale
    if not re.fullmatch('[A-Za-z0-9_-]+', args.name):
        parser.error('Invalid fixture name')
    family = 'structure-density'
    run = ROOT / 'build' / family / args.name
    env = environment(args.java_home, str(ROOT / '.gradle'))
    with exclusive_lock(ROOT):
        if run.exists():
            prepared_run(ROOT, family, str(run), 'server.properties')
            manifest = json.loads((run / 'input-manifest.json').read_text(encoding='utf-8'))
            inputs = {p.relative_to(run).as_posix(): _sha256(p) for p in _walk_files(run)
                      if p != run / 'input-manifest.json'}
            if (manifest.get('seed') != args.seed or manifest.get('scale') != args.scale or manifest.get('mods') != mods or
                    manifest.get('generateStructures', False) != args.infinite or
                    manifest.get('naturalProfile', 0) != (args.biome_profile if args.infinite else 0) or
                    'world/level.dat' in inputs or 'launcher-output.txt' in inputs or
                    manifest.get('sha256') != inputs or
                    any(_sha256(args.source / key) != value for key, value in inputs.items()
                        if key.startswith(('config/', 'terrain-diffusion-models/', 'mods/')))):
                raise ValueError('Expected a new or identical unrun fixture')
            if (args.infinite and args.biome_profile in (3, 4, 5, 6)
                    and not any(name.lower().startswith('terralith_') for name in mods)):
                validate_preset(probe_preset(run, args.biome_profile, args.scale), args.biome_profile)
        else:
            prepare(args.source.resolve(), run, args.seed, args.scale, args.infinite, mods, args.biome_profile)
    for phase in ('fresh', 'restart'):
        prepared_run(ROOT, family, str(run), 'server.properties')
        options = ['-I', 'tools/river_planner/surface/probe.init.gradle',
                   f'-PtdSurfaceDir={run}', f'-PtdSurfaceAudit={phase}']
        if args.infinite:
            reverse = (phase == 'restart') != args.reverse
            options.extend(['-PtdSurfaceWindow=' + ','.join(map(str, args.window)),
                            '-PtdSurfaceReverse=' + str(reverse).lower()])
            if args.sample:
                options.append('-PtdSurfaceSamples=' + ','.join(str(v) for point in args.sample for v in point))
            if args.lake:
                options.append('-PtdSurfaceLake=' + ','.join(map(str,args.lake)))
            if args.geology:
                options.append('-PtdSurfaceGeology=' + ','.join(str(v) for point in args.geology for v in point))
            if args.witness:
                options.append('-PtdSurfaceWitness=' + ','.join(str(v) for point in args.witness for v in point))
            if args.biome_survey:
                options.append(f'-PtdBiomeSurvey={args.biome_survey}')
            if phase == 'fresh':
                options.append('-PtdRiver.surface=true')
        elif phase == 'fresh':
            options.extend(['-PtdRiver.surface=true', '-PtdRiver.mode=finite', f'-PtdRiver.originX={args.origin_x}',
                            f'-PtdRiver.originZ={args.origin_z}', f'-PtdRiver.size={args.size}',
                            f'-PtdRiver.spacing={args.spacing}'])
        job = Job(run, gradle_command(ROOT, options, False, args.neoforge_version), run / f'world/surface-{phase}.json',
                  lambda path: check(path, args.seed, phase, args.scale, args.infinite, args.biome_profile,
                                     args.sample, args.lake, args.geology,
                                     args.infinite and args.biome_profile >= 3
                                     and not any(m.lower().startswith('terralith_') for m in mods),
                                     args.witness, survey),
                  diagnostic_inputs=(HERE / 'java', HERE / 'probe.init.gradle', Path(__file__).resolve(),
                                     HERE / 'realism_receipt.py', ROOT / 'tools/chunk_profile/independent.py')
                                    + ((args.biome_survey,) if survey else ()))
        code = run_suite(ROOT, family, [job], env)
        if code:
            return code
        if phase == 'fresh':
            for name in ('launcher-output.txt', 'validation-evidence.json'):
                _atomic_copy(run / name, run / ('fresh-' + name), _sha256(run / name))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
