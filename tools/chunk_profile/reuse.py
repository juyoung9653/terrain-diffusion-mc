"""Match a frozen request to independently verified chunk-profile evidence."""
from __future__ import annotations

import argparse
import gzip
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from types import SimpleNamespace
import zipfile

from chunk_profile import compare_rpg as saved

RUNNER = Path(__file__).resolve().parents[3] / '실험자료/test-runner'
sys.path.insert(0, str(RUNNER))
import mc_test_runner as runner

STORE = RUNNER / 'results'
INVALID = saved.ERRORS + (RuntimeError, AttributeError, AssertionError)
FATAL = re.compile(
    r'AccessDeniedException|ZipError|Failed to save (?:chunk|level)|Rust disabled|OutOfMemoryError'
    r'|EXCEPTION_ACCESS_VIOLATION|Mixin apply failed|MixinTransformerError|InjectionError'
    r'|Different or missing generator|/FATAL\]|Encountered an unexpected exception'
    r'|\[RpgTerrain\].*(?:failed=[1-9]|disabled=true|mismatch)', re.I)


def read(path):
    return json.loads(path.read_text(encoding='utf-8'))


def report(args, status, source=None, key=None, **details):
    result = dict(status=status, name=args.name, key=key, source=source, **details)
    print(json.dumps(result, ensure_ascii=True, allow_nan=False), flush=True)
    return result


def target_for(api, name):
    path = api.WORK / api.launch.safe_name(name)
    if path.resolve().parent != api.WORK.resolve() or path.is_symlink() or getattr(path, 'is_junction', lambda: False)():
        raise ValueError('Linked or out-of-tree profile refused')
    return path


def candidates(work, first):
    yield first
    for path in sorted(work.glob('*/process.json'), key=lambda p: p.stat().st_mtime_ns, reverse=True):
        if path.parent != first and path.parent.resolve() == path.parent:
            yield path.parent


def identity(m):
    """Normalize a staged terrain add-on only when the effective file set remains identical."""
    saved.require(m['complete'] is True and type(m['seed']) is int and 1 <= m['scale'] <= 6,
                  'incomplete fixture')
    files = m['files']
    for name, info in files.items():
        path = Path(name)
        saved.require(not path.drive and not path.root and '..' not in path.parts and path.as_posix() == name
                      and saved.HEX.fullmatch(info['sha256']) and info['bytes'] >= 0, 'invalid file entry')
    mods = {name: info for name, info in files.items() if name.startswith('mods/')}
    saved.require(len(mods) == m['active_mod_jars'] == m['expected_active_mod_jars'] > 0,
                  'wrong mod count')
    saved.require(m['source_world_metadata_sha256']['level.dat'] == files[saved.WORLD+'level.dat']['sha256']
                  and saved.HEX.fullmatch(m['fresh_level_dat_sha256']), 'incomplete world input')
    result = dict(m)
    addon = result.pop('terrain_addon', None)
    if addon and not saved.lane_replacement(m):
        name = 'mods/' + addon['filename']
        saved.require(name not in m['source_files'] and
                      mods[name] == dict(sha256=addon['sha256'], bytes=addon['bytes']), 'wrong add-on')
        result['source_files'] = {**m['source_files'], name: mods[name]}
    return runner.key(result)


def flatten(src, dest):
    if src.is_symlink() or getattr(src, 'is_junction', lambda: False)() or dest.anchor or '..' in dest.parts:
        raise ValueError(f'Linked or unsafe input refused: {src}')
    if src.is_dir():
        for item in sorted(src.iterdir()):
            yield from flatten(item, dest / item.name)
    else:
        yield dest.as_posix(), src


def possible_history(work, target, args, source, world, sizes):
    """Rule out impossible history, never use metadata to approve reuse."""
    for old in candidates(work, target):
        try:
            process = read(old / 'process.json')
            if process['regions'] != args.regions or process['side'] != args.side:
                continue
            manifest = read(old / 'input-manifest.json')
            if (manifest['source'] != str(source) or manifest['source_world'] != str(world)
                    or {name: entry['bytes'] for name, entry in manifest['files'].items()} != sizes):
                continue
            if read(old / 'launch-result.json')['passed'] is True:
                return True
        except (FileNotFoundError, KeyError, TypeError, ValueError):
            # An absent or invalid record cannot satisfy the full verifier either.
            continue
        except INVALID:
            # For a temporarily inaccessible record, leave the decision to the full lookup.
            return True
    return False


def live_match(api, args, target, *, history_only=False):
    """Read each current input at most once. Never stage files or touch the source world."""
    source = api.launch.DEFAULT_INSTANCE
    api.require_live_inputs(source)
    world = (source / 'saves' / args.world if args.world else
             max((source / 'saves').glob('*/level.dat'), key=lambda p: p.stat().st_mtime_ns).parent)
    if world.resolve().parent != (source / 'saves').resolve():
        raise ValueError('Source world must be an installed save')
    pack = read(source.parent / 'mmc-pack.json')
    versions = {c['uid']: c['version'] for c in pack['components']}
    if versions['net.minecraft'] != api.launch.MC or versions['net.neoforged'] != api.launch.NEO:
        raise ValueError('Installed launcher version changed')
    if (args.without_streams or args.copy_streams_cache or args.decoder_fp16 or args.decoder_precision
            or args.keep_structure_templates or args.no_shaders or args.biome_review_plan):
        # These transformations must use the existing preparation code. Match the staged hashes on run.
        return None
    missing = []
    paths = {}
    for src, dest in api.source_payload(source, world, args, missing):
        paths.update(flatten(src, dest))
    mods = sorted((source / 'mods').glob('*.jar'))
    paths.update(('mods/' + f.name, f) for f in mods)
    replacement = None
    if args.terrain_addon:
        addon = args.terrain_addon
        if 'mods/' + addon.name in paths:
            replacement = api.lane_candidate(args, mods)
        paths['mods/' + addon.name] = addon
    # A byte-identical build also matches the baseline and the original extra-JAR trial.
    same_lane = bool(replacement and replacement['sha256'] == saved.LANE_SOURCE['sha256'])
    if args.td_jar:
        td, = [f for f in mods if 'terrain-diffusion-mc' in f.name.lower()]
        if Path(args.td_jar).resolve() == td.resolve():
            raise RuntimeError('Omit --td-jar for the installed baseline')
        paths['mods/' + td.name] = Path(args.td_jar)
    metadata = {name: runner.sha256(world / name) for name in api.WORLD_METADATA if (world / name).is_file()}
    sizes = {name: path.stat().st_size for name, path in paths.items()}
    if history_only and not possible_history(api.WORK, target, args, source, world, sizes):
        return None
    # Small, frequently rebuilt candidates are a cheaper rejection test than
    # reading the entire model set. Never accept a match by name or size alone.
    priority = [name for name, path in paths.items() if path in (args.terrain_addon, args.td_jar)
                or name in ('source-instance.cfg', 'options.txt')]
    hashes = {}
    for old in candidates(api.WORK, target):
        try:
            m = read(old / 'input-manifest.json')
            if (m['source'] != str(source) or m['source_world'] != str(world) or m['versions'] != versions
                    or m['source_world_metadata_sha256'] != metadata or m['input_overrides']
                    or m['streams_ablation']['enabled'] or m['streams_cache']['enabled']
                    or bool(m.get('streams_setup')) != args.fresh_streams_3
                    or m['shaders_disabled_for_diagnostic'] or m.get('keep_structure_templates')
                    or m['missing_selected_resourcepacks_in_source'] != missing
                    or m['terrain_diffusion_artifact']['kind'] != ('replacement' if args.td_jar else 'installed')
                    or {k: v['bytes'] for k, v in m['files'].items()} != sizes):
                continue
            if args.fresh_streams_3 and (m['streams_setup']['artifact']['sha256'] != api.STREAMS3_SHA
                                        or m['streams_setup']['kind'] != 'new-world-pre218'):
                continue
            if (args.terrain_addon and not same_lane
                    and m.get('terrain_addon', {}).get('filename') != args.terrain_addon.name):
                continue
            if (bool(replacement) and not same_lane) != saved.lane_replacement(m):
                continue
            identity(m)
            for name in priority:
                if name not in hashes:
                    hashes[name] = runner.sha256(paths[name])
                if m['files'][name]['sha256'] != hashes[name]:
                    break
            else:
                if len(hashes) != len(paths):
                    remaining = {name: path for name, path in paths.items() if name not in hashes}
                    digests = runner.sha256_many(remaining.values())
                    hashes.update((name, digests[path]) for name, path in remaining.items())
                if all(m['files'][name]['sha256'] == digest for name, digest in hashes.items()):
                    return old, m
        except INVALID:
            continue
    return None


# This is a compatibility boundary for the retained pre218 measurements only.
# Never refresh it from the requesting machine or from a newly written cache entry.
LEGACY_RUNTIMES = frozenset((
    '9b9e98ab1b2248521ce5b6eed171818742f4a03382275122f16355372218cd1f',  # timing
    'f010dc8c7503a50dfa809c719f598f3b96b08b0f66b622b94adca8864d71beda',  # verification
    '1b29f9b9bcce56c2d3e4d8de89e51a42d9b27d7e07eb2409fcaa5cf0bff86209',  # river audit
))


def graphics():
    """Read installed display adapters without starting a GPU process."""
    adapters, files = [], []
    if os.name == 'nt':
        import winreg
        key = r'SYSTEM\CurrentControlSet\Control\Class\{4d36e968-e325-11ce-bfc1-08002be10318}'
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, key) as parent:
            for i in range(winreg.QueryInfoKey(parent)[0]):
                sub = winreg.EnumKey(parent, i)
                if not sub.isdecimal():
                    continue
                with winreg.OpenKey(parent, sub) as device:
                    values = {}
                    for name in ('DriverDesc', 'DriverVersion', 'OpenGLDriverName'):
                        try:
                            values[name] = winreg.QueryValueEx(device, name)[0]
                        except FileNotFoundError:
                            pass
                    adapters.append([values.get('DriverDesc'), values.get('DriverVersion')])
                    drivers = values.get('OpenGLDriverName', [])
                    for driver in ([drivers] if isinstance(drivers, str) else drivers):
                        path = Path(os.path.expandvars(driver))
                        files.append(path if path.is_absolute() else Path(os.environ['SystemRoot']) / 'System32' / path)
        for name in ('nvcuda.dll', 'nvapi64.dll'):
            path = Path(os.environ['SystemRoot']) / 'System32' / name
            if path.is_file():
                files.append(path)
    return adapters, files


def runtime_evidence(launch, command, target):
    """Bind the exact command, runtime binaries and ordered production classpath to a run."""
    home = launch.DEFAULT_JAVA.parents[1]
    java = [launch.DEFAULT_JAVA, home / 'bin/server/jvm.dll', home / 'bin/java.dll',
            home / 'bin/jli.dll', home / 'lib/modules', home / 'release']
    cp, native, _ = launch.production_libraries(launch.DEFAULT_LIBRARIES)
    libraries = [*cp, *native, launch.DEFAULT_ASSETS / 'indexes' / (launch.ASSET_INDEX + '.json')]
    adapters, drivers = graphics()
    latest = 0

    def files(paths):
        nonlocal latest
        rows = []
        digests = runner.sha256_many(paths)
        for path in paths:
            info = path.stat()
            latest = max(latest, info.st_mtime_ns, getattr(info, 'st_birthtime_ns', 0))
            rows.append([str(path), digests[path]])
        return runner.key(rows)

    # Store no environment values or raw user-supplied JVM flags.
    env = {k: v for k, v in os.environ.items() if k.startswith((
        'JAVA_', '_JAVA_', 'JDK_', 'JVM_', 'CUDA_', 'NVIDIA_', 'OMP_', 'ORT_', 'MKL_', 'OPENBLAS_'))}
    if env.get('JAVA_HOME'):
        env['JAVA_HOME'] = str(Path(env['JAVA_HOME']))
    argv = [item.replace(str(target), '<fixture>') for item in command]
    return dict(schema=1, java=files(java), libraries=files(libraries), adapters=adapters,
                drivers=files(drivers), environment=runner.key(env), command=runner.key(argv),
                processors=os.cpu_count(), latest_ns=latest)


def compatibility_key(runtime):
    # Retain the whole command, including diagnostic properties. File times are checked separately.
    return runner.key({k: v for k, v in runtime.items() if k != 'latest_ns'})


def process_input(settings):
    # A touched but byte-identical file does not change a fully recorded runtime.
    return {**settings, 'runtime': compatibility_key(settings['runtime'])}


def settings_match(process, expected, path):
    actual = dict(process)
    actual.pop('pid')
    started = actual.pop('start_epoch')
    if 'runtime' not in actual:
        runtime = expected['runtime']
        if ('timeout_seconds' in actual or compatibility_key(runtime) not in LEGACY_RUNTIMES
                or runtime['latest_ns'] > started * 1e9):
            return False
        actual['runtime'] = runtime
    if 'timeout_seconds' not in actual:
        # Legacy launches stored the polling samples, not the outer watchdog.
        last = (path / 'resources.csv').read_text(encoding='utf-8').splitlines()[-1]
        elapsed = float(last.split(',')[1])
        if not 0 < elapsed < expected['timeout_seconds']:
            return False
        actual['timeout_seconds'] = expected['timeout_seconds']
    return runner.key(process_input(actual)) == runner.key(process_input(expected))


def validate_log(path, process, *, prep=False, lane=False, column=False):
    log = (path / 'logs/launcher.log').read_text(encoding='utf-8', errors='replace')
    saved.require('All dimensions are saved' in log and not FATAL.search(log), 'failed or incomplete log')
    if column:
        saved.require('[ColumnHeight] verified terrain inputs' in log
                      and '[ColumnHeight] first raw terrain height reused' in log
                      and '[ColumnHeight] original ' not in log, 'ColumnHeight inactive or not exercised')
    if lane:
        saved.require('[RPG Lane] Matched generators: true' in log and
                      re.search(r'\[RPG Lane\] reads=[1-9]\d* paired=[1-9]\d* modelMs=\d+ overlapMs=[1-9]\d*', log)
                      and 'RPG Lane climate bounds changed' not in log, 'RPG Lane disabled or no overlap')
        saved.require('[Decoder Storage] First shared gameplay window 256x256, owned bytes=262144' in log,
                      'RPG Lane decoder storage inactive')
        saved.require('[RPG Climate] Rust active ' in log and '[RPG Climate] Original calculation retained' not in log,
                      'RPG Lane climate inactive or native fallback')
    if prep or lane:
        saved.require('[RPG Prep] Matched generators: true' in log
                      and '[RPG Prep] Rust marine distances active' in log
                      and '[RPG Prep] Using original coast calculation' not in log,
                      'RPG Prep inactive or native fallback')
    if 'runtime' not in process:
        saved.require('JVM identified as Eclipse Adoptium OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS' in log
                      and 'OpenGL Renderer: NVIDIA GeForce RTX 5070 Ti' in log
                      and 'OpenGL Version: 4.6.0 NVIDIA 617.42' in log
                      and not re.search(r'(?:Picked up|Picked up env) (?:JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS)', log),
                      'historical JVM or display driver mismatch')
    latest = path / 'logs/latest.log'
    if latest.exists():
        saved.require(not FATAL.search(latest.read_text(encoding='utf-8', errors='replace')), 'game log error')
    verify = saved.VERIFY in process['instance_properties']
    saved.require(('columns verify=true' in log) == verify, 'different verification mode')
    if verify:
        saved.require(re.search(r'columns verify=true matched=[1-9]\d* failed=0 reused=0 disabled=false', log),
                      'no successful verification')
    saved.require(not (path / 'timeout-threads.txt').exists() and not (path / 'restart-process.json').exists()
                  and not any((path / 'crash-reports').glob('*.txt')), 'modified lifecycle')


def normal_chunks(path, m, p):
    """Ordinary profiles need their own complete save and a retained diagnostic."""
    result = read(path / 'launch-result.json')
    receipt = read(path / 'receipt.json')
    wetland = p['wetland_spatial_audit']
    saved.require(result['passed'] is True and result['exit_code'] == 0 and result['timed_out'] is False
                  and result['source_world_metadata_unchanged'] is True and result['receipt'] == receipt
                  and receipt['status'] == 'success' and receipt['verifyRestart'] is False
                  and receipt['world'] == 'chunk-profile' and receipt['timingIsolated'] is (not wetland)
                  and (wetland or not any('audit' in k.lower() for k in receipt)), 'invalid or instrumented receipt')
    starts = ([list(map(int, v.split(','))) for v in p['regions'].split(';')] if p['regions']
              else [[p['chunk_x'], p['chunk_z']]])
    saved.require(receipt['requestedRegions'] == starts and len(starts) == len(receipt['phases']), 'wrong targets')
    phases = [saved.phase_rows(row, starts[i], i, len(starts), p) for i, row in enumerate(receipt['phases'])]
    coords = [tuple(row['chunk']) for phase in phases for row in phase['samples']]
    saved.require(len(set(coords)) == len(coords), 'duplicate requests')
    jars = saved.jar_index(path)
    mods = {k[5:]: v['sha256'] for k, v in m['files'].items() if k.startswith('mods/')}
    extra, = set(jars) - mods.keys()
    saved.require(mods.keys() <= jars.keys() and extra.startswith('chunk-profile-')
                  and all(jars[k][1] in (None, h) for k, h in mods.items()), 'wrong JAR set')
    saved.jar(jars, extra, p['diagnostic_sha256'])
    td = m['terrain_diffusion_artifact']
    saved.require(mods[td['source_filename']] == td['sha256'], 'wrong TD artifact')
    saved.jar(jars, td['source_filename'], td['sha256'])
    world = path / saved.WORLD
    if m.get('streams_setup'):
        source = saved.SavedInputs(path)
        source.validate(coords, wetland)
        level_bytes = source.level
        if wetland:
            saved.wetland_proof(path, receipt, result, p, m, source.evidence)
        evidence = coords, source.chunk, source.description['kind']
    else:
        level_bytes = (world / 'level.dat').read_bytes()
        evidence = coords, lambda coord: saved.raw_chunk(world, *coord), 'world'
    level = saved.nbt_fields(gzip.decompress(level_bytes))
    gen = ('Data', 'WorldGenSettings')
    saved.require(level[gen + ('seed',)][3] == m['seed'] and
                  level[gen + ('dimensions', 'minecraft:overworld', 'type')][3] ==
                  f"terrain-diffusion-mc:terrain_diffusion_scale_{m['scale']}", 'wrong saved seed or scale')
    return evidence


def verify(path, m, p):
    result = read(path / 'launch-result.json')
    saved.require(result['thread_dump_requests'] == [], 'instrumented run')
    lane = m['files'].get('mods/rpg-lane-0.1.0.jar')
    column = False
    if lane:
        jar = saved.jar(saved.jar_index(path), 'rpg-lane-0.1.0.jar', lane['sha256'])
        with zipfile.ZipFile(jar) as archive:
            column = 'column_height.mixins.json' in archive.namelist()
    validate_log(path, p, prep='mods/rpg-prep-0.1.0.jar' in m['files'], lane=bool(lane), column=column)
    if m.get('streams_setup') and m['terrain_diffusion_artifact']['kind'] == 'installed':
        _, _, _, coords, source = saved.load_run(path, p['wetland_spatial_audit'])
        chunk, kind = source.chunk, source.description['kind']
    else:
        coords, chunk, kind = normal_chunks(path, m, p)
    for phase in result['receipt']['phases']:
        snapshot = phase['tdAfter']['snapshot']
        if 'windowTelemetry' in snapshot:
            saved.require(bool(snapshot['windowTelemetry']) == p['request_telemetry'], 'wrong telemetry mode')
    for coord in coords:
        fields = saved.nbt_fields(chunk(coord))
        saved.require(fields['Status',][3] == 'minecraft:full'
                      and tuple(fields[k,][3] for k in ('xPos', 'zPos')) == coord, 'missing saved FULL chunk')
    return kind


def descriptor(path):
    result = read(path / 'launch-result.json')
    p = read(path / 'process.json')
    diagnostic = p['request_telemetry'] or p['wetland_spatial_audit'] or saved.VERIFY in p['instance_properties']
    return dict(name=path.name, path=str(path), records=saved.provenance(path),
                measurement='diagnostic' if diagnostic else 'timing',
                runtime_evidence='recorded' if 'runtime' in p else 'legacy-log-and-file-dates',
                launcher_sha256=runner.sha256(path / 'logs/launcher.log'),
                elapsed_seconds=[p['elapsedSeconds'] for p in result['receipt']['phases']])


def flags(args):
    return dict(plan=args.plan, offline_only=args.offline_only, force=args.force)


def check(root, target, script, args, java_busy):
    """Cache each preflight independently. A passing log belongs to the original check."""
    paths = [root / script]
    if script.endswith('test_fastnoise_gate.py'):
        paths.extend((root / 'tools/streams_probe' / n for n in ('test_2162_gate.py', 'test_2171_gate.py')))
        paths.append(root / 'neoforge/src/main/java/com/github/xandergos/terraindiffusionmc/compat/streams/StreamsStructureShieldMixinPlugin.java')
    elif script.endswith('test_macro_context.py'):
        pipeline = root / 'common/src/main/java/com/github/xandergos/terraindiffusionmc/pipeline'
        paths.extend(pipeline / (name + '.java') for name in (
            'FastNoiseLite', 'BiomeClassifier', 'TerralithBiomeClassifier', 'ShoreClassifier', 'ShoreContext',
            'EcologyClassifier', 'WetlandEcology', 'WetlandTerrain', 'ElevationDetail', 'MacroBiomeContext'))
        paths.extend(root / 'tools/terrain_sampling' / name for name in
                     ('MacroBiomeContextParityTest.java', 'WetlandHabitatScaleTest.java'))
    else:
        paths.append(root / 'tools/terrain_sampling/analyze_wetland_spatial.py')
    inputs = dict(script=script, python=sys.version, files=runner.fingerprint(paths))
    if script.endswith(('test_fastnoise_gate.py', 'test_macro_context.py')):
        home = Path(os.environ.get('JAVA_HOME') or 'C:/Program Files/Java/jdk-21')
        inputs.update(java_home=str(home), path=os.getenv('PATH'),
                      release=runner.sha256(home / 'release') if (home / 'release').is_file() else None)

    def action():
        if 'java_home' in inputs and java_busy():
            raise RuntimeError('Java is running. Inspect before executing diagnostic checks.')
        path = target / (Path(script).stem + '.log')
        with path.open('x', encoding='utf-8') as log:
            code = subprocess.run([sys.executable, '-B', str(root / script)], cwd=root, stdout=log,
                                  stderr=subprocess.STDOUT, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0)).returncode
        if code:
            raise RuntimeError(f'Audit preflight failed before game launch: {script}, see {path}')
        return dict(path=str(path), exit_code=code, sha256=runner.sha256(path))

    def validate(source):
        try:
            path = Path(source['path'])
            return (path.resolve().is_relative_to((STORE / 'chunk-checks').resolve())
                    and source['exit_code'] == 0 and path.stat().st_size > 0 and source['sha256'] == runner.sha256(path))
        except INVALID:
            return False

    result = runner.execute(store=STORE, family='chunk-profile/check', kind='check', inputs=inputs,
                            action=action, validate=validate, **flags(args))
    return Path(result['source']['path']), 0, result['status']


def offline(api, args):
    wetland = args.wetland_spatial_audit or args.wetland_terrain_review or args.biome_review_plan is not None
    if not (args.fastnoise_biome_audit or wetland):
        return
    target = STORE / 'chunk-checks' / str(time.time_ns())
    target.mkdir(parents=True)
    api._audit_preflight(target, args.fastnoise_biome_audit, wetland, request=args)
    args._checks_passed = True
    args._check_receipt = target / 'audit-preflight.json'


def fresh_name(args):
    return args.name[:55] + '-' + str(time.time_ns())


def pending(target):
    return target.with_name(target.name + '.deferred.json')


def prepare(args, module):
    api = SimpleNamespace(**module)
    target = target_for(api, args.name)
    if args.force and (target.exists() or pending(target).exists()):
        args.name = fresh_name(args)
        target = target_for(api, args.name)
    if args.plan and os.getenv('MC_TEST_CHUNK_HISTORY_ONLY') == '1':
        match = live_match(api, args, target, history_only=True)
    else:
        match = None if args.force and not (args.plan or args.offline_only) else live_match(api, args, target)
    if args.plan or args.offline_only:
        if (args.fastnoise_biome_audit or args.streams_ground_marine_audit or args.wetland_terrain_review
                or args.biome_review_plan or (args.wetland_spatial_audit and not args.fresh_streams_3)):
            match = None  # These requests need a dedicated lifecycle even if their initial files match.
        if match:
            return profile(api, args, target, *match)
        if not args.plan:
            offline(api, args)
        return report(args, 'planned' if args.plan else 'offline', reason='fresh preparation required')
    if match:
        old, m = match
        recipe = dict(name=old.name, identity=identity(m), sha256=runner.sha256(old / 'input-manifest.json'))
        if saved.lane_replacement(m):
            recipe['lane_path'] = str(args.terrain_addon.resolve())
        if target.exists() and old != target:
            raise RuntimeError('Profile exists with different inputs. Choose a fresh name or --force.')
        if not target.exists():
            file = pending(target)
            if file.exists() and read(file)['identity'] != recipe['identity']:
                raise RuntimeError('A different preparation already owns this name')
            api.save(file, recipe)
        return report(args, 'deferred', key=recipe['identity'], reference=str(old),
                      seed=m['seed'], scale=m['scale'], mods=m['active_mod_jars'])
    if target.exists() or pending(target).exists():
        raise RuntimeError('Profile exists. Choose a fresh name or --force.')
    path = api._prepare(args)
    m = read(path / 'input-manifest.json')
    return report(args, 'prepared', key=identity(m), prepared=str(path), mods=m['active_mod_jars'],
                  seed=m['seed'], scale=m['scale'])


def materialize(api, args, m):
    """Only use a new directory. Never launch from an old result or its save."""
    prep = argparse.Namespace(**vars(args))
    prep.action = 'prepare'
    prep.world = Path(m['source_world']).name
    prep.fresh_streams_3 = bool(m.get('streams_setup'))
    prep.without_streams = m['streams_ablation']['enabled']
    surface_setup = m.get('td_surface_rivers', {})
    prep.td_surface_rivers = bool(surface_setup)
    prep.preview_profile = surface_setup.get('biome_profile')
    prep.habitat_revision = 0 if 'preserved_biome_settings' in surface_setup else surface_setup.get('habitat_revision', 0)
    prep.realism_preview = prep.preview_profile is not None
    independent = surface_setup.get('independent_biomes', {})
    prep.independent_biomes = bool(independent)
    prep.independent_companion = Path(independent['companion']['path']) if independent else None
    prep.copy_streams_cache = m['streams_cache']['enabled']
    prep.keep_structure_templates = bool(m.get('keep_structure_templates'))
    prep.no_shaders = m['shaders_disabled_for_diagnostic']
    td = m['terrain_diffusion_artifact']
    prep.td_jar = td['path'] if td['kind'] == 'replacement' else None
    decoder = m['decoder_precision']
    prep.decoder_precision = 'fp32' if decoder['selection'] == 'forced-fp32' else None
    prep.decoder_fp16 = (decoder['decoder_candidate']['source']['path']
                         if decoder['selection'] == 'candidate-override' else None)
    addon = m.get('terrain_addon')
    prep.terrain_addon = None
    if saved.lane_replacement(m):
        prep.terrain_addon = Path(getattr(args, '_lane_path', addon['path']))
        if prep.terrain_addon.name != saved.LANE or runner.sha256(prep.terrain_addon) != addon['sha256']:
            raise RuntimeError('Requested lane candidate changed. Prepare a fresh profile.')
    elif addon and not (api.launch.DEFAULT_INSTANCE / 'mods' / addon['filename']).exists():
        prep.terrain_addon = Path(addon['path'])
    if Path(m['source_world']).resolve().parent != (api.launch.DEFAULT_INSTANCE / 'saves').resolve():
        raise RuntimeError('Source world is no longer available under the instance')
    if not prep.without_streams:
        installed = {p.name for p in (api.launch.DEFAULT_INSTANCE / 'mods').glob('*.jar')}
        if prep.terrain_addon:
            installed.add(prep.terrain_addon.name)
        if installed != {name[5:] for name in m['files'] if name.startswith('mods/')}:
            raise RuntimeError('Active mods changed. Prepare a new request before launch.')
    path = api._prepare(prep)
    if identity(read(path / 'input-manifest.json')) != identity(m):
        raise RuntimeError('Live inputs changed. Prepare a new request before launch.')
    return path


def validate_files(path, m):
    digests = runner.sha256_many(path / name for name in m['files'])
    for relative, entry in m['files'].items():
        sha = (m['fresh_level_dat_sha256'] if relative == saved.WORLD + 'level.dat'
               else m.get('input_overrides', {}).get(relative, entry['sha256']))
        if digests[path / relative] != sha:
            raise RuntimeError(f'Prepared input changed: {relative}')
    if len(list((path / 'mods').glob('*.jar'))) != m['expected_active_mod_jars']:
        raise RuntimeError('Prepared staged mod set changed')
    if any((path / saved.WORLD / sub).exists() for sub in ('region', 'entities', 'poi')):
        raise RuntimeError('Fresh profile has generated world data')


def validate_fixture(api, path, m):
    validate_files(path, m)
    api._verify_staged_streams_cache(path, m)


def _finish_trial(args, target, result):
    """Only the newly measured private fixture belongs to this invocation."""
    if (not getattr(args, 'archive_trial', False) or args.plan or args.offline_only
            or result['status'] != 'ran'):
        return
    source = result['source']
    if (target.name != args.name or source['name'] != args.name or Path(source['path']) != target
            or target.resolve() != target or target.parent != saved.WORK.resolve()
            or os.path.lexists(target / 'analysis.json')
            or source['records'] != saved.provenance(target)):
        raise ValueError('Refusing to archive an unrelated or changed result')
    from chunk_profile import analyze, archive_trial
    analyze.summarize(target)
    result['archive'] = archive_trial.finish(target)


def profile(api, args, target, old, manifest):
    snapshot = identity(manifest)
    if getattr(args, 'archive_trial', False) and (
            not manifest.get('streams_setup') or args.keep_inputs
            or manifest['terrain_diffusion_artifact']['kind'] != 'installed'):
        raise ValueError('Only a new, one-shot pre218 profile with installed TD may be archived automatically')
    versions = manifest['versions']
    if versions['net.minecraft'] != api.launch.MC or versions['net.neoforged'] != api.launch.NEO:
        raise RuntimeError('Prepared launcher version differs from the validated launcher')
    sites, baseline = api._wetland_inputs(args, manifest, False)
    cfg = old / 'source-instance.cfg'
    if runner.sha256(cfg) != manifest['files']['source-instance.cfg']['sha256']:
        raise RuntimeError('Fixture JVM settings changed')
    settings = api._launch_settings(cfg, args, manifest, False)
    sources = api.probe_sources()
    probe = api.cached_probe(sources)
    expected = api._process_settings(args, manifest, False, runner.sha256(probe) if probe else None,
                                     *settings, sites, baseline, None)
    runtime = api._runtime(args, target, *settings, False, sites, None, probe)
    command = api.launch.make_command(runtime, target, target / 'natives')
    expected['runtime'] = runtime_evidence(api.launch, command, target)
    if args.streams_settle_seconds and not args.request_telemetry:
        raise RuntimeError('--streams-settle-seconds requires --request-telemetry')
    inputs = dict(manifest=snapshot, diagnostic_sources=sources)
    if baseline:
        inputs['baseline'] = saved.provenance(Path(baseline))
    if args.wetland_spatial_audit:
        inputs['wetland_analyzer'] = runner.sha256(api.ROOT / 'tools/terrain_sampling/analyze_wetland_spatial.py')
    unrun = target.exists() and not any((target / name).exists() for name in
                                       ('process.json', 'launch-result.json', 'receipt.json'))
    # A real launch validates the complete fixture once under the game lock,
    # after offline checks. Read-only requests and historical hits have no launch.
    checked = False
    if unrun and (args.plan or args.offline_only):
        validate_fixture(api, target, manifest)
        checked = True
    if args.force and target.exists() and not unrun:
        args.name = fresh_name(args)
        target = target_for(api, args.name)

    rejected = set()
    launched = False

    def discover():
        if probe is None:
            return
        for path in candidates(api.WORK, old):
            try:
                if path.name not in rejected and settings_match(read(path / 'process.json'), expected, path):
                    yield descriptor(path)
            except INVALID:
                continue

    def validate(source):
        nonlocal checked
        try:
            path = target_for(api, source['name'])
            p = read(path / 'process.json')
            m = read(path / 'input-manifest.json')
            if (not expected['diagnostic_sha256'] or not settings_match(p, expected, path)
                    or identity(m) != snapshot or source != descriptor(path)):
                raise ValueError('Prepared settings or result files changed')
            verify(path, m, p)
        except INVALID as error:
            if launched:
                raise RuntimeError(f'새 측정 검증 실패 ({target.name}) · {error}') from error
            if isinstance(source.get('name'), str):
                rejected.add(source['name'])
            return False
        if unrun and not checked and path != target:
            validate_fixture(api, target, manifest)
            checked = True
        return True

    def before():
        if target.exists() and not unrun and not args.offline_only:
            raise RuntimeError('Existing profile does not prove this request. Use --force or a fresh name.')
        offline(api, args)

    def action():
        nonlocal launched
        if not unrun:
            materialize(api, args, manifest)
        launch(api, args, target, False)
        launched = True
        return descriptor(target)

    # Without a compiled diagnostic there is no eligible historical result. Resolve its
    # actual hash before the runner commits a key, including its failed-attempt marker.
    preflight = before
    if probe is None and not args.plan and not args.offline_only:
        api._require_game(args)
        before()
        if api.active_java_workload():
            raise RuntimeError('Java is running. Inspect before building the diagnostic.')
        probe = api.build()
        if api.cached_probe(sources) != probe:
            raise RuntimeError('Diagnostic sources or probe changed during the build')
        expected['diagnostic_sha256'] = runner.sha256(probe)
        preflight = None
    inputs['process'] = process_input(expected)
    result = runner.execute(store=STORE, family='chunk-profile', inputs=inputs, action=action,
                            validate=validate, discover=discover, offline=preflight, **flags(args))
    _finish_trial(args, target, result)
    return report(args, **result)


def launch(api, args, target, restart):
    if hasattr(args, '_check_receipt'):
        api.save(target / 'audit-preflight.json', read(args._check_receipt))
    api._launch(args, restart)


def run(args, module, restart):
    api = SimpleNamespace(**module)
    target = target_for(api, args.name)
    old = target
    if not restart and not target.exists() and pending(target).is_file():
        recipe = read(pending(target))
        old = target_for(api, recipe['name'])
        if runner.sha256(old / 'input-manifest.json') != recipe['sha256']:
            raise RuntimeError('Deferred input record changed')
        if 'lane_path' in recipe:
            args._lane_path = recipe['lane_path']
    manifest = read(old / 'input-manifest.json')
    if (not restart and not args.biome_review_plan and not args.fastnoise_biome_audit
            and not args.wetland_terrain_review and not args.generation_trace_sites
            and not args.streams_ground_marine_audit
            and (not args.wetland_spatial_audit or manifest.get('streams_setup'))):
        return profile(api, args, target, old, manifest)
    if getattr(args, 'archive_trial', False):
        raise ValueError('This review requires a retained trial world')
    # Dedicated lifecycle reviews retain their existing guards, screenshots and restart snapshots.
    api._wetland_inputs(args, manifest, restart)
    if args.plan:
        return report(args, 'planned', reason='dedicated lifecycle')
    if not restart:
        offline(api, args)
    if args.offline_only:
        return report(args, 'offline')
    if not restart and (old != target or (target / 'process.json').exists()):
        if old == target:
            if not args.force:
                raise RuntimeError('Completed profile requires a fresh name or --force')
            args.name = fresh_name(args)
            target = target_for(api, args.name)
        materialize(api, args, manifest)
    launch(api, args, target, restart)
    return report(args, 'ran', source=dict(name=args.name, path=str(target), restart=restart))
