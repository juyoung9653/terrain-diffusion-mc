"""Prepare and validate a fresh scale-five River6 dedicated-server fixture."""

from functools import partial
from pathlib import Path
import argparse
import gzip
import json
import os
import shutil
import struct
import sys
import tempfile

HERE = Path(__file__).resolve().parent
WORKSPACE = HERE.parents[3]
ROOT = WORKSPACE / 'build/og-regional'
FAMILY = ROOT / 'build/structure-density'
REFERENCE = FAMILY / 'BclBenchMcaB'
STAGED = ROOT / 'build/cubic-bench/river_v6'
GAME = Path(os.environ['APPDATA']) / 'PrismLauncher/instances/1.21.1 neoforge rpg/minecraft'
SEED = 2167454744120196420
PROFILE = 'terrain_diffusion_orogeny_rivers.dat'
CUBIC_JARS = ('bettercubicchunks-neoforge-1.21.1-0.1.10.jar', 'bettercubiclod-1.0.7-td5-experimental.jar')

sys.path[:0] = [str(ROOT / 'tools/structure_placement'), str(ROOT / 'tools')]
from build_evidence import sha256
from prepare_fixture import prepare
from prepare_orogeny import NBT_FIELDS, stage_world
from probe_suite import Job, atomic_json, environment, gradle_command, prepared_run, run_suite
from run_orogeny import inspect_fixture
from saved import read_nbt, verify_saved


def world_metadata(stage, fixture_reference, source, seed):
    stage_world(source, stage, seed=seed, expected_scale=5)
    file = stage / 'level.dat'
    raw = gzip.decompress(file.read_bytes())
    reference = read_nbt(fixture_reference / 'world/level.dat')['Data']['DataPacks']
    fields = NBT_FIELDS(raw)
    edits = []
    for name in ('Enabled', 'Disabled'):
        kind, begin, end, _ = fields['Data', 'DataPacks', name]
        if kind != 9 or raw[begin] != 8:
            raise ValueError(f'Expected string list DataPacks.{name}')
        packs = [v.encode('utf8') for v in reference[name] if v != 'file/td_bcc_scale2']
        payload = struct.pack('>BI', 8, len(packs))
        payload += b''.join(struct.pack('>H', len(v)) + v for v in packs)
        edits.append((begin, end, payload))
    for begin, end, payload in sorted(edits, reverse=True):
        raw = raw[:begin] + payload + raw[end:]
    file.write_bytes(gzip.compress(raw, mtime=0))
def prepare_run(target, fixture_reference, source_world, center, bed_y, water_y, candidate, surface_repair, require_slab):
    if target.exists():
        raise FileExistsError(f'Choose an unrun target: {target}')
    if json.loads((fixture_reference / 'validation-evidence.json').read_bytes()).get('success') is not True:
        raise ValueError('The reference fixture did not pass')
    reference = json.loads((fixture_reference / 'input-manifest.json').read_bytes())['sha256']
    seed = read_nbt(source_world / 'level.dat')['Data']['WorldGenSettings']['seed']
    use_installed = {'config/bettercubicchunks.json', 'config/c2me.toml',
                     'config/modernfix-mixins.properties', 'config/zfastnoise.mixin.properties'}
    extra = {}
    if candidate is not None:
        extra[f'mods/{CUBIC_JARS[1]}'] = candidate
    if surface_repair is not None:
        extra[f'mods/{surface_repair.name}'] = surface_repair
    for artifact in extra.values():
        if artifact.suffix != '.jar' or not artifact.resolve().is_relative_to(WORKSPACE) or not artifact.is_file():
            raise ValueError(f'Expected a candidate JAR from the workspace: {artifact}')
    for name in CUBIC_JARS:
        if f'mods/{name}' not in extra and sha256(GAME / 'mods' / name) != reference[f'mods/{name}']:
            raise ValueError(f'Installed cubic JAR differs from the successful reference: {name}')

    with tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='stage-river6-') as folder:
        stage = Path(folder)
        (stage / 'defaultconfigs').mkdir()
        for name, expected in reference.items():
            if name.startswith(('world/', 'density-')) or name in extra:
                continue
            source = (GAME if name in use_installed else fixture_reference) / name
            modified = name in use_installed or name == 'server.properties'
            if not modified and sha256(source) != expected:
                raise ValueError(f'Reference input changed: {name}')
            destination = stage / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, destination)
        for name, source in extra.items():
            shutil.copy2(source, stage / name)
        control = stage / 'server.properties'
        replacements = {'level-seed': str(seed), 'server-port': '0', 'server-ip': '127.0.0.1'}
        lines = control.read_text(encoding='latin-1').splitlines()
        for i, line in enumerate(lines):
            key = line.partition('=')[0]
            if key in replacements:
                lines[i] = f'{key}={replacements[key]}'
        control.write_text('\n'.join(lines) + '\n', encoding='latin-1')
        world_metadata(stage / 'world', fixture_reference, source_world, seed)
        result = prepare(stage, target, center=','.join(str(value) for value in center), radius=1)
    manifest = json.loads((target / 'input-manifest.json').read_bytes())
    origin = {'source': str(fixture_reference), 'metadataSource': str(source_world), 'seed': seed, 'scale': 5,
              'installedSettings': sorted(use_installed), 'mods': sum(k.startswith('mods/') for k in manifest['sha256']),
              'selectedCenter': center, 'maxSearchRadius': 384, 'expectedBedY': bed_y, 'expectedWaterY': water_y,
              'requiresUnderwaterSlab': require_slab,
              'cacheMode': manifest['cacheMode'], 'fixtureOverrides': {name: manifest['sha256'][name] for name in extra}}
    (target / 'river6-inputs.json').write_text(json.dumps(origin, indent=2) + '\n', encoding='utf8')
    code = STAGED / target.name
    code.mkdir(parents=True, exist_ok=True)
    shutil.copytree(HERE / 'java', code / 'java', dirs_exist_ok=True)
    shutil.copy2(HERE / 'probe.gradle', code / 'probe.gradle')
    shutil.copy2(HERE / 'saved.py', code / 'saved.py')
    return result


def preflight(run):
    inspect_fixture(run)
    world = run / 'world'
    if any((world / name).exists() for name in ('cubes', 'bettercubicchunks', 'dimensions', 'river6-cubic.json')):
        raise ValueError('Fixture already has cubic world output')
    data = read_nbt(world / 'level.dat')['Data']
    gen = data['WorldGenSettings']
    saved = read_nbt(world / 'data/terrain_diffusion_world_settings.dat')['data']
    metadata = json.loads((run / 'river6-inputs.json').read_bytes())
    if (data.get('initialized') or 'Player' in data or gen['seed'] != metadata['seed'] or saved.get('scale') != 5
            or gen['dimensions']['minecraft:overworld']['type'] != 'bettercubiclod:terrain_diffusion_scale_5'):
        raise ValueError('Expected fresh cubic terrain scale five, with the original seed')
    overrides = metadata['fixtureOverrides']
    expected = {f'mods/{name}': sha256(GAME / 'mods' / name) for name in CUBIC_JARS
                if f'mods/{name}' not in overrides}
    for name, digest in (expected | overrides).items():
        if sha256(run / name) != digest:
            raise ValueError(f'Fixture mod differs from its expected artifact: {name}')
    for relative in ('probe.gradle', 'java/River6Probe.java', 'saved.py'):
        if sha256(STAGED / run.name / relative) != sha256(HERE / relative):
            raise ValueError(f'Diagnostic source was edited; restage {relative} before executing')
    print(f'River6 preflight passed: {run}', flush=True)


def validate(receipt):
    report = json.loads(receipt.read_bytes())
    if report.get('status') != 'success':
        return 'failed_river6_probe:' + str(report.get('error', 'unknown'))
    metadata = json.loads((receipt.parent.parent / 'river6-inputs.json').read_bytes())
    profile = report['profile']
    if not (profile['version'] == 6 and profile['scale'] == 5 and profile['seed'] == metadata['seed']):
        return 'wrong_runtime_profile'
    marker = read_nbt(receipt.parent / 'data' / PROFILE)
    if any(marker.get(key) != profile[key] for key in ('version', 'scale', 'seed', 'terrainProfile')):
        return 'mismatched_saved_profile'
    after = report['after']
    if after['tick'] - report['before']['tick'] < 120 or len(after['water']) < 8 or not after['land']:
        return 'missing_settled_samples'
    requires_slab = metadata.get('requiresUnderwaterSlab', False)
    if report.get('requiresUnderwaterSlab', False) is not requires_slab:
        return 'wrong_underwater_slab_mode'
    if requires_slab and not any(row['generated'] and row['source'] for row in after.get('underwaterSlabs', [])):
        return 'missing_generated_underwater_slab'
    if metadata.get('expectedBedY') is not None:
        target = report.get('target', {})
        if ([target.get('x'), target.get('z')] != metadata['selectedCenter'] or target.get('bedBlock') != 'minecraft:dirt'
                or target.get('bed') != metadata['expectedBedY'] or target.get('top') != metadata['expectedWaterY']):
            return 'reported_bed_mismatch'
    details = verify_saved(receipt.parent, after)
    atomic_json(receipt.parent / 'river6-storage-audit.json', details)
    print(json.dumps(details, sort_keys=True), flush=True)
    if b'AccessDeniedException' in (receipt.parent.parent / 'launcher-output.txt').read_bytes():
        return 'zipfs_access_denied'
    return 'success'


def coordinate(value):
    try:
        x, z = (int(part) for part in value.split(','))
        return x, z
    except ValueError as exc:
        raise argparse.ArgumentTypeError('Use X,Z integers') from exc


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('name', nargs='?', default='River6A')
    parser.add_argument('--reference', default=REFERENCE.name, help='Successful workspace fixture to copy')
    parser.add_argument('--save-number', type=int, default=11, help='Read only level metadata from this RPG save number')
    parser.add_argument('--center', type=coordinate, default=(-1889, -1983), help='Inspect river terrain near X,Z')
    parser.add_argument('--expected-bed-y', type=int, help='Require dirt at this bed height at the exact center')
    parser.add_argument('--expected-water-y', type=int, help='Require this river surface height at the exact center')
    parser.add_argument('--bcl-candidate', type=Path, help='Select a workspace BCL JAR during preparation')
    parser.add_argument('--surface-repair', type=Path, help='Include a workspace surface repair JAR during preparation')
    parser.add_argument('--require-underwater-slab', action='store_true',
                        help='Inspect additional bed steps and require a generated submerged slab')
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--prepare', action='store_true')
    mode.add_argument('--check-metadata', action='store_true')
    mode.add_argument('--preflight', action='store_true')
    mode.add_argument('--execute', action='store_true')
    args = parser.parse_args()
    target = FAMILY / args.name
    if not args.name.isalnum() or not args.name.startswith('River6'):
        parser.error('Use a River6 fixture name')
    if not args.reference.isalnum():
        parser.error('Use an existing fixture name without directory components')
    fixture_reference = FAMILY / args.reference
    if (args.expected_bed_y is None) != (args.expected_water_y is None):
        parser.error('Supply both expected heights')
    if not args.prepare and (args.bcl_candidate or args.surface_repair or args.require_underwater_slab):
        parser.error('Set fixture inputs when preparing a fresh fixture')
    if args.prepare or args.check_metadata:
        source_world, = (GAME / 'saves').glob(f'* ({args.save_number})')
    if args.check_metadata:
        seed = read_nbt(source_world / 'level.dat')['Data']['WorldGenSettings']['seed']
        with tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='river6-metadata-') as folder:
            world = Path(folder) / 'world'
            world_metadata(world, fixture_reference, source_world, seed)
            generation = read_nbt(world / 'level.dat')['Data']['WorldGenSettings']
            print(json.dumps({'seed': generation['seed'], 'overworld': generation['dimensions']['minecraft:overworld']},
                             ensure_ascii=False))
        return 0
    if args.prepare:
        print(json.dumps(prepare_run(target, fixture_reference, source_world, args.center, args.expected_bed_y,
                                     args.expected_water_y, args.bcl_candidate, args.surface_repair,
                                     args.require_underwater_slab), indent=2))
    run = prepared_run(ROOT, 'structure-density', str(target), 'input-manifest.json')
    if not args.execute:
        preflight(run)
        return 0
    code = STAGED / run.name
    opts = ['-I', str(code / 'probe.gradle'), f'-PtdStructureProbeDir={run}']
    settings = json.loads((run / 'river6-inputs.json').read_bytes())
    x, z = settings['selectedCenter']
    opts.extend((f'-PtdRiver6Seed={settings["seed"]}', f'-PtdRiver6CenterX={x}', f'-PtdRiver6CenterZ={z}'))
    if settings.get('expectedBedY') is not None:
        opts.extend((f'-PtdRiver6BedY={settings["expectedBedY"]}', f'-PtdRiver6WaterY={settings["expectedWaterY"]}'))
    if settings.get('requiresUnderwaterSlab', False):
        opts.append('-PtdRiver6RequireUnderwaterSlab=true')
    job = Job(run, gradle_command(ROOT, opts, False, neoforge_version='21.1.264'),
              run / 'world/river6-cubic.json', validate, prepare=partial(preflight, run),
              diagnostic_inputs=(code / 'java', code / 'probe.gradle', code / 'saved.py'))
    env = environment(str(Path(os.environ['APPDATA']) / 'PrismLauncher/java/java-runtime-delta'), str(WORKSPACE / '.gradle'))
    return run_suite(ROOT, 'structure-density', [job], env, force=True)


if __name__ == '__main__':
    raise SystemExit(main())
