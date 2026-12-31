"""Profile fresh generation in a private copy of the installed client modpack."""
from __future__ import annotations

import argparse
from contextlib import nullcontext
import gzip
import importlib.util
import json
import math
import os
import re
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import time
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/optimization_bench'))
sys.path.insert(0, str(ROOT / 'tools'))
from probe_suite import exclusive_lock, atomic_json
from runtime_inputs import finished_client, require_live_inputs
import launch
from build_evidence import source_fingerprint
from biome_review.contract import changed_biome_resource_ids, capture_tool_fingerprint
from biome_review.contract import fixed_camera_poses, matches_site_views
from biome_review.budget import check_budget, scope as review_scope
from biome_review.presets import verify_plan as verify_preset_plan, verify_underground
try:
    import psutil
except ModuleNotFoundError:
    _paths = sys.path.copy()
    try:
        sys.path.insert(0, str(ROOT.parent / '실험자료/test-runner/python-deps'))
        import psutil
    except ImportError:
        psutil = None  # Only planning and read-only reuse work without the process guard.
    finally:
        sys.path[:] = _paths
        del _paths

from chunk_profile import independent, reuse

WORK = ROOT / 'build/chunk-profile'
FLAGS = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
FP16_DECODER_SHA256 = 'af32fdd6955f15611c5fe4696f5a6c96dd008657b361f391db1c948739d125ee'
FP16_DECODER_BYTES = 56077790
PACK_AND_RENDER_INPUTS = ('globalresources', 'datapacks', 'moonlight-global-datapacks', 'purescale_natives')
STREAMS3_SHA = 'd021190b5fc6375aaf17f8b5270a62a70ef914dd0a8335b13719d597898b37db'
RIVER_MARKERS = ('data/terrain_diffusion_natural_rivers.dat', 'data/terrain_diffusion_streams_exact_v1.txt')
TD_SURFACE_CACHE = 'data/terrain_diffusion_surface_rivers'
TD_SURFACE_VERSIONS = (3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
TD_SURFACE_EXCLUDED = (TD_SURFACE_CACHE, RIVER_MARKERS[1], 'streamsreflowing', 'region', 'entities', 'poi',
                       'td-river-preview-cache-v1.bin.gz', 'td-river-preview-cache-v2.bin.gz')
TD_SURFACE_HEADER = struct.Struct('>iiq' + 'i' * 10)
PREVIEW_NEO = '21.1.268'
PREVIEW_PROFILES = (1, 3, 4, 5, 6)
BIOME_SOURCE = ('Data', 'WorldGenSettings', 'dimensions', 'minecraft:overworld', 'generator', 'biome_source')
BIOME_PROFILE = BIOME_SOURCE + ('biome_profile',)
HABITAT_REVISION = BIOME_SOURCE + ('habitat_revision',)


def save(path, obj):
    atomic_json(path, obj)


def helper():
    spec = importlib.util.spec_from_file_location('chunk_profile_nbt', ROOT / 'tools/river_planner/prepare-playtest.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def copy_group(pairs, manifest):
    staged = reuse.runner.copy_verified(pairs)
    manifest.update((path.relative_to(manifest_root).as_posix(), entry) for path, entry in staged.items())


def copy_checked(source, destination, manifest, *, exclude=()):
    relative = destination.relative_to(manifest_root)
    copy_group(((path, manifest_root / name) for name, path in reuse.flatten(source, relative)
                if name not in exclude), manifest)


def td_identity(path):
    """Require an actual TD NeoForge artifact before it can replace a cloned mod."""
    if not path.is_file() or path.suffix.lower() != '.jar':
        raise RuntimeError(f'--td-jar must name a regular JAR: {path}')
    try:
        with zipfile.ZipFile(path) as archive:
            text = archive.read('META-INF/neoforge.mods.toml').decode('utf-8')
    except (KeyError, OSError, zipfile.BadZipFile) as failure:
        raise RuntimeError(f'--td-jar is not a readable NeoForge mod JAR: {path}') from failure
    if not re.search(r'(?m)^\s*modId\s*=\s*"terrain_diffusion_mc"\s*$', text):
        raise RuntimeError(f'--td-jar does not declare modId terrain_diffusion_mc: {path}')
    return {'path': str(path.resolve()), 'sha256': launch.sha256(path), 'bytes': path.stat().st_size}


def lane_candidate(args, mods):
    """The sole supported collision is an explicit clone-only replacement of the pinned lane JAR."""
    saved = reuse.saved
    names = {p.name: p for p in mods}
    path = args.terrain_addon
    original = names.get(saved.LANE)
    if (not args.fresh_streams_3 or args.without_streams or args.copy_streams_cache or args.td_jar
            or path.name != saved.LANE or not original or 'rpg-terrain-0.1.0.jar' not in names
            or 'rpg-prep-0.1.0.jar' in names or saved.STREAMS not in names
            or launch.sha256(names[saved.STREAMS]) != saved.STREAMS_SHA
            or any(not p.is_file() or p.is_symlink() or p.stat().st_nlink != 1 for p in (path, original))
            or path.samefile(original) or original.stat().st_size != saved.LANE_SOURCE['bytes']
            or launch.sha256(original) != saved.LANE_SOURCE['sha256']):
        raise RuntimeError('Terrain add-on would overwrite an installed mod')
    with zipfile.ZipFile(path) as archive:
        meta = tomllib.loads(archive.read('META-INF/neoforge.mods.toml').decode('utf-8'))
        if [m.get('modId') for m in meta.get('mods', [])] != ['rpglane']:
            raise RuntimeError('Expected only the rpglane mod')
    return dict(filename=path.name, path=str(path.resolve()), bytes=path.stat().st_size,
                sha256=launch.sha256(path), replaces_installed=dict(saved.LANE_SOURCE))


def stage_terrain_addon(path, target, files, replacement=None):
    """Include the opt-in performance mod without replacing the installed TD artifact."""
    if not path.is_file() or path.is_symlink() or path.suffix.lower() != '.jar':
        raise RuntimeError('Expected a regular --terrain-addon JAR')
    destination = target / 'mods' / path.name
    if destination.exists():
        raise RuntimeError('Terrain add-on would overwrite an installed mod')
    with zipfile.ZipFile(path) as archive:
        metadata = tomllib.loads(archive.read('META-INF/neoforge.mods.toml').decode('utf-8'))
        ids = [m.get('modId') for m in metadata.get('mods', [])]
        extensions = {'rpgprep': 'rpg-prep-0.1.0.jar', 'rpglane': 'rpg-lane-0.1.0.jar'}
        if len(ids) == 1 and ids[0] in extensions:
            if (path.name != extensions[ids[0]] or 'mods/rpg-terrain-0.1.0.jar' not in files
                    or any('mods/' + name in files for name in extensions.values())):
                raise RuntimeError('This extension requires RPG Terrain and must be the only inference extension')
        elif ids != ['rpgterrain']:
            raise RuntimeError('Expected the rpgterrain mod')
    files['mods/' + path.name] = reuse.runner.copy_verified([(path, destination)])[destination]
    result = {'path': str(path.resolve()), 'filename': path.name, **files['mods/' + path.name]}
    if replacement:
        result['replaces_installed'] = dict(reuse.saved.LANE_SOURCE)
        if result != replacement:
            raise RuntimeError('Lane candidate changed while staging')
    return result


def streams_identity(path, *, disabled=False):
    """Require the installed StreamsReflowing mod, rather than excluding by a loose filename."""
    suffix = '.jar.disabled' if disabled else '.jar'
    if not path.is_file() or not path.name.lower().endswith(suffix) or 'streamsreflowing' not in path.name.lower():
        raise RuntimeError(f'Expected a StreamsReflowing JAR filename: {path}')
    try:
        with zipfile.ZipFile(path) as archive:
            metadata = tomllib.loads(archive.read('META-INF/neoforge.mods.toml').decode('utf-8'))
    except (KeyError, OSError, UnicodeDecodeError, tomllib.TOMLDecodeError, zipfile.BadZipFile) as failure:
        raise RuntimeError(f'StreamsReflowing JAR has unreadable NeoForge metadata: {path}') from failure
    mods = metadata.get('mods')
    if not isinstance(mods, list) or not any(isinstance(mod, dict) and mod.get('modId') == 'streamsreflowing' for mod in mods):
        raise RuntimeError(f'StreamsReflowing JAR does not declare modId streamsreflowing: {path}')
    return {'source_filename': path.name, 'path': str(path.resolve()),
            'sha256': launch.sha256(path), 'bytes': path.stat().st_size,
            'mod_id': 'streamsreflowing'}


def fp16_decoder_identity(path):
    """Accept only the reviewed FP16 decoder artifact used by this benchmark."""
    if not path.is_file() or path.suffix.lower() != '.onnx':
        raise RuntimeError(f'--decoder-fp16 must name a regular .onnx file: {path}')
    size = path.stat().st_size
    if size != FP16_DECODER_BYTES:
        raise RuntimeError(f'--decoder-fp16 has unexpected byte length: {size}')
    digest = launch.sha256(path)
    if digest != FP16_DECODER_SHA256:
        raise RuntimeError('--decoder-fp16 does not match the validated FP16 decoder SHA-256')
    return {'path': str(path.resolve()), 'sha256': digest, 'bytes': size,
            'validated_sha256': FP16_DECODER_SHA256}


def set_property(path, key, value):
    """Change one clone-local properties entry while refusing ambiguous input."""
    content = path.read_text(encoding='utf-8')
    pattern = re.compile(rf'(?m)^(\s*{re.escape(key)}\s*=\s*)[^\r\n]*$')
    content, count = pattern.subn(lambda match: match[1] + value, content)
    if count > 1:
        raise RuntimeError(f'Expected at most one {key} setting in clone config')
    if count == 0:
        if content and not content.endswith(('\n', '\r')):
            content += '\n'
        content += f'{key}={value}\n'
    path.write_text(content, encoding='utf-8')


def property_value(path, key):
    """Read one active properties entry without treating duplicate input as valid."""
    pattern = re.compile(rf'^\s*{re.escape(key)}\s*=\s*([^\r\n]*)$')
    values = [match[1].strip() for line in path.read_text(encoding='utf-8').splitlines()
              if (match := pattern.match(line))]
    if len(values) > 1:
        raise RuntimeError(f'Expected at most one {key} setting in clone config')
    return values[0] if values else None


def _keep_structure_templates(target, overrides):
    """Retain vanilla structure templates in this prepared clone only."""
    relative = 'config/modernfix-mixins.properties'
    config = target / relative
    key = 'mixin.perf.dynamic_structure_manager'
    if not config.is_file():
        raise RuntimeError('ModernFix configuration is absent from clone')
    previous = property_value(config, key)
    set_property(config, key, 'false')
    overrides[relative] = launch.sha256(config)
    return {'path': relative, 'property': key, 'previous_override': previous, 'value': 'false'}


def disable_natural_rivers(path):
    """Disable a clone's natural-river profile, leaving an already disabled profile byte-identical."""
    raw = gzip.decompress(path.read_bytes())
    nbt = helper()
    fields = nbt.nbt_fields(raw)
    enabled = fields.get(('data', 'enabled'))
    identity = {key: fields.get(('data', key)) for key in ('version', 'seed', 'scale')}
    if (enabled is None or enabled[0] != 1 or enabled[3] not in (0, 1)
            or any(identity[key] is None or identity[key][0] != kind
                   for key, kind in (('version', 3), ('seed', 4), ('scale', 3)))):
        raise RuntimeError('Expected a persisted natural-river profile in source world metadata')
    if enabled[3] == 1:
        start, end = enabled[1], enabled[2]
        updated = raw[:start] + b'\x00' + raw[end:]
        verified = nbt.nbt_fields(updated)
        if verified[('data', 'enabled')][0] != 1 or verified[('data', 'enabled')][3] != 0:
            raise RuntimeError('Natural-river clone disable verification failed')
        if any(verified[('data', key)][3] != value[3] for key, value in identity.items()):
            raise RuntimeError('Natural-river identity changed while disabling clone profile')
        path.write_bytes(gzip.compress(updated, mtime=0))
    return {'path': RIVER_MARKERS[0], 'previous_enabled': enabled[3],
            'enabled': 0, 'version': identity['version'][3], 'seed': identity['seed'][3],
            'scale': identity['scale'][3], 'sha256': launch.sha256(path)}


manifest_root = None


def _idle_gradle_daemon(process, argv):
    """Trust only the matching local Gradle distribution's live status report."""
    if (len(argv) < 6 or argv[-2] != 'org.gradle.launcher.daemon.bootstrap.GradleDaemon'
            or not re.fullmatch(r'[0-9]+\.[0-9]+(?:\.[0-9]+)?', argv[-1])
            or argv[-5] != '-cp'
            or any(not arg.startswith(('-D', '-X', '--add-opens=', '--add-exports=')) for arg in argv[1:-5])):
        return False
    version = argv[-1]
    home = Path.home() / '.gradle'
    # Never run a command supplied by the inspected process or download a wrapper.
    cache = home / 'wrapper/dists' / f'gradle-{version}-bin'
    try:
        for lib in cache.glob(f'*/gradle-{version}/lib'):
            agent = lib / 'agents' / f'gradle-instrumentation-agent-{version}.jar'
            if (Path(argv[-4]) != lib / f'gradle-daemon-main-{version}.jar'
                    or argv[-3] != f'-javaagent:{agent}'):
                continue
            cli = lib / f'gradle-gradle-cli-main-{version}.jar'
            result = subprocess.run(
                [launch.DEFAULT_JAVA.with_name('java.exe'), '-jar', cli, '--status', '--offline',
                 '--console=plain', '--gradle-user-home', home],
                capture_output=True, text=True, check=True, timeout=15, creationflags=FLAGS)
            pid = str(process.pid)
            rows = [line.split() for line in result.stdout.splitlines()]
            return [row for row in rows if row and row[0] == pid] == [[pid, 'IDLE', version]]
    except (OSError, UnicodeError, subprocess.SubprocessError):
        return False
    return False


def _java_workloads():
    if psutil is None:
        raise RuntimeError('psutil is required to guard client preparation and launch')
    for process in psutil.process_iter(['name']):
        if (process.info['name'] or '').lower() not in ('java.exe', 'javaw.exe'):
            continue
        try:
            argv = process.cmdline()
        except psutil.NoSuchProcess:
            continue
        except (psutil.AccessDenied, OSError):
            argv = []
        # Oracle's Windows javapath shim can linger after a version query.
        if argv[1:] not in (['-version'], ['--version']):
            yield process, argv


def active_java_workload():
    idle = []
    for process, argv in _java_workloads():
        if not _idle_gradle_daemon(process, argv):
            return True
        idle.append((process, argv))
    # A game or build may have started while the status clients were running.
    return bool(idle) and any(item not in idle for item in _java_workloads())


def _generation_trace_sites(value):
    """Parse a small, normal-generation trace selector without a review plan."""
    if value is None:
        return []
    if not re.fullmatch(r'-?\d+,-?\d+(;-?\d+,-?\d+){0,7}', value):
        raise RuntimeError('--generation-trace-sites requires 1..8 x,z pairs separated by semicolons')
    return [tuple(map(int, pair.split(','))) for pair in value.split(';')]


def _copy_streams_cache(source_world, output_world, files):
    """Copy saved Streams routing inputs to a fresh clone and prove every byte."""
    source_cache = source_world / 'streamsreflowing'
    if not source_cache.is_dir():
        raise RuntimeError('--copy-streams-cache requires source world streamsreflowing cache')
    staged_cache = output_world / 'streamsreflowing'
    copy_checked(source_cache, staged_cache, files)
    source_entries = {}
    for source_file in sorted(path for path in source_cache.rglob('*') if path.is_file()):
        relative = source_file.relative_to(source_cache).as_posix()
        staged = staged_cache / relative
        source_hash = launch.sha256(source_file)
        if not staged.is_file() or launch.sha256(staged) != source_hash:
            raise RuntimeError(f'Streams cache staging verification failed: {relative}')
        source_entries[relative] = source_hash
    if not source_entries:
        raise RuntimeError('--copy-streams-cache refuses an empty Streams cache')
    staged_entries = {path.relative_to(staged_cache).as_posix()
                      for path in staged_cache.rglob('*') if path.is_file()}
    if staged_entries != set(source_entries):
        raise RuntimeError('Streams cache staging file set differs from source')
    return {'enabled': True, 'source_files': source_entries,
            'staged_root': 'saves/chunk-profile/streamsreflowing'}


def _verify_staged_streams_cache(target, manifest):
    if manifest.get('td_surface_rivers'):
        _verify_td_surface_inputs(target, manifest)
    cache = manifest.get('streams_cache', {'enabled': False})
    if setup := manifest.get('streams_setup'):
        world = target / 'saves/chunk-profile'
        artifact = setup.get('artifact', {})
        supplied = manifest['files'].get('mods/' + artifact.get('source_filename', ''), {})
        if (setup.get('kind') != 'new-world-pre218' or artifact.get('sha256') != STREAMS3_SHA
                or supplied.get('sha256') != STREAMS3_SHA or cache.get('enabled')
                or any((world / p).exists() for p in (*RIVER_MARKERS, 'streamsreflowing', 'region', 'entities', 'poi'))):
            raise RuntimeError('Streams 3 requires the verified pre218 mod and a new world without old rivers or chunks')
    if not cache.get('enabled'):
        return
    files, root = cache.get('source_files'), cache.get('staged_root')
    if not isinstance(files, dict) or not files or root != 'saves/chunk-profile/streamsreflowing':
        raise RuntimeError('Copied Streams cache provenance is incomplete')
    staged = target / root
    actual = {path.relative_to(staged).as_posix(): launch.sha256(path)
              for path in staged.rglob('*') if path.is_file()} if staged.is_dir() else {}
    if actual != files:
        raise RuntimeError('Prepared copied Streams cache changed')


def _source_world(source, name):
    return (source / 'saves' / name if name else
            max((source / 'saves').glob('*/level.dat'), key=lambda path: path.stat().st_mtime).parent)


def _biome_int_edit(fields, path, value):
    encoded = struct.pack('>i', value)
    if path in fields:
        _, start, end, _ = fields[path]
        return start, end, encoded
    end = fields[BIOME_SOURCE][2] - 1
    key = path[-1].encode('ascii')
    return end, end, struct.pack('>BH', 3, len(key)) + key + encoded


def _profile_edit(fields, profile=3):
    """Change only the clone's TD overworld. The codec omits its default profile 1."""
    if type(profile) is not int or profile not in PREVIEW_PROFILES:
        raise RuntimeError('Realism preview requires TD biome_profile 1, 3, 4, 5 or 6')
    if (fields.get(BIOME_SOURCE, (None,))[0] != 10
            or fields.get(BIOME_SOURCE + ('type',), (None,))[-1] != 'terrain-diffusion-mc:terrain_diffusion'
            or fields.get(BIOME_SOURCE + ('natural_biomes',), (None,))[-1] != 1):
        raise RuntimeError('Realism preview requires an existing natural TD overworld')
    if BIOME_PROFILE in fields:
        kind, _, _, old = fields[BIOME_PROFILE]
        if kind != 3 or old not in (1, 2, 3, 4, 5, 6):
            raise RuntimeError('Unexpected TD biome_profile')
    return _biome_int_edit(fields, BIOME_PROFILE, profile)


def _habitat_revision(setup):
    revision = setup.get('habitat_revision', 0)
    independent_preview = bool(setup.get('independent_biomes'))
    preserve = 'preserved_biome_settings' in setup
    if (type(revision) is not int or revision not in (0, 1, 2)
            or preserve and (independent_preview or revision != 2 or not isinstance(setup['preserved_biome_settings'], dict))
            or revision and (setup.get('biome_profile') != 6 or not (independent_preview or preserve))):
        raise RuntimeError('A habitat revision requires an independent profile 6 preview')
    return revision


def _saved_biome_settings(raw, fields, expected=None):
    """Record the installed world configuration without relying on NBT key order."""
    biome = {key[-1]: [kind, value] for key, (kind, _, _, value) in fields.items()
             if len(key) == len(BIOME_SOURCE) + 1 and key[:-1] == BIOME_SOURCE}
    # The game omits default values when it writes the biome source again.
    for key, default in {
        'terralith': [1, 0], 'ecology_showcase': [8, ''], 'underground': [1, 0],
        'underground_scale': [3, 0], 'underground_rivers': [1, 0],
        'underground_river_version': [3, 1], 'underground_profile_version': [3, 1],
    }.items():
        biome.setdefault(key, default)
    required = {
        'type': [8, independent.EXPECTED['type']], 'natural_biomes': [1, 1],
        'biome_profile': [3, 6], 'habitat_revision': [3, 2],
        'terralith': [1, 0], 'ecology_showcase': [8, ''],
    }
    if (fields.get(BIOME_SOURCE, (None,))[0] != 10
            or any(biome.get(key) != value for key, value in required.items())
            or any(kind not in (1, 3, 8) for kind, _ in biome.values())):
        raise RuntimeError('Preserving profile 6 requires the saved natural TD biome source with habitat_revision=2, terralith=false and no ecology_showcase')
    packs = {}
    for key in ('Enabled', 'Disabled'):
        tag = fields.get(independent.PACKS + (key,))
        if tag is None or tag[0] != 9:
            raise RuntimeError('Preserving the installed world requires saved data pack lists')
        packs[key] = ([] if raw[tag[1]:tag[2]] == b'\0' * 5 else
                      [item.decode('utf-8') for item in independent.read_packs(raw, fields, key)])
    settings = {'biome_source': biome, 'data_packs': packs}
    if expected is not None and settings != expected:
        raise RuntimeError('The saved biome source or data pack selection changed')
    return settings


def _disabled_streams(source):
    paths = list((source / 'mods').glob('*StreamsReflowing*.jar.disabled'))
    if len(paths) != 1 or (identity := streams_identity(paths[0], disabled=True))['sha256'] != STREAMS3_SHA:
        raise RuntimeError('Realism preview requires the verified disabled Streams pre218 JAR')
    return identity


def _independent_companion(source, candidate):
    """Only the separately generated no-Terralith variant of the installed roster is accepted."""
    from structure_placement import independent_families as families
    original = source / 'mods' / families.NAME
    if not candidate or not original.is_file():
        raise ValueError('The independent preview requires the installed family pack and --independent-companion')
    candidate = Path(candidate).resolve()
    if candidate.name != families.NAME or candidate == original.resolve():
        raise ValueError('Use a separate standalone structure family build with the original filename')
    info = families.verify(original, candidate)
    return {'file': 'mods/' + families.NAME, 'path': str(candidate),
            'original': {'sha256': info['source_sha256'], 'bytes': original.stat().st_size},
            'staged': {'sha256': info['sha256'], 'bytes': info['bytes']}}


def _registry_stop(log, offset, pending):
    """Read only new output. A failed data-pack load opens a modal dialog in an unattended clone."""
    with log.open('rb') as stream:
        stream.seek(offset)
        buf = pending + stream.read()
        offset = stream.tell()
    # Ignore unrelated asset warnings or a transient initial registry reload.
    fatal = b"Failed to load level data or datapacks, can't proceed with server load" in buf
    detail = re.search(rb'Unbound values in registry [^\r\n]{1,1100}', buf)
    if fatal and b'Failed to load registries' in buf:
        return offset, b'', (detail[0].decode('utf-8', errors='replace') if detail else 'Failed to load registries')
    return offset, buf[-65536:], None


def _td_surface_setup(args, source, world):
    if (not args.without_streams or not args.td_jar or getattr(args, 'fresh_streams_3', False)
            or getattr(args, 'copy_streams_cache', False) or getattr(args, 'terrain_addon', None)
            or getattr(args, 'update_addon', False)):
        raise RuntimeError('--td-surface-rivers requires --without-streams and a compatible --td-jar without other river or mod changes')
    if world.resolve().parent != (source / 'saves').resolve():
        raise RuntimeError('Source world must be an installed save')
    replacement = Path(args.td_jar)
    td_identity(replacement)
    parser = helper()
    raw = gzip.decompress((world / 'level.dat').read_bytes())
    level = parser.nbt_fields(raw)
    kind, _, _, saved_revision = level.get(HABITAT_REVISION, (3, None, None, 0))
    realism_preview = getattr(args, 'realism_preview', False)
    independent_preview = getattr(args, 'independent_biomes', False)
    profile = getattr(args, 'preview_profile', None)
    revision = getattr(args, 'habitat_revision', 0)
    preserve = (realism_preview and profile == 6 and not independent_preview and not revision
                and kind == 3 and saved_revision == 2)
    if preserve:
        revision = saved_revision
    with zipfile.ZipFile(replacement) as archive:
        river = 'com/github/xandergos/terraindiffusionmc/world/river/'
        classes = set(archive.namelist())
        biome_class = 'com/github/xandergos/terraindiffusionmc/world/TerrainDiffusionBiomeSource.class'
        if revision and (biome_class not in classes or b'habitat_revision' not in archive.read(biome_class)):
            raise RuntimeError('The selected TD build does not support habitat_revision')
        if revision == 2 and b'DRYLAND_HABITAT_REVISION' not in archive.read(biome_class):
            raise RuntimeError('The selected TD build does not support habitat_revision=2')
        if realism_preview and 'com/github/xandergos/terraindiffusionmc/world/Realism.class' not in classes:
            raise RuntimeError('Realism preview requires a TD build supporting biome_profile 3')
        if river + 'SurfaceRiverTiles.class' not in classes:
            raise RuntimeError('--td-surface-rivers requires a TD build with infinite surface rivers')
        # Later JARs retain earlier classes. Check the newest marker first.
        if river + 'SurfaceRiverMouth$Shelf.class' in classes:
            version = 9
        elif river + 'SurfaceRiverMouth.class' in classes:
            version = 8
        elif river + 'SurfaceRiverChannel.class' in classes:
            version = 7
        elif river + 'SurfaceRiverShore.class' in classes:
            version = 6
        elif river + 'SurfaceRiverMorphology.class' in classes:
            version = 5
        elif river + 'SurfaceRiverPlan$ReachHydraulics.class' in classes:
            version = 4
        else:
            version = 3
    if kind != 3 or (saved_revision != 0 and not preserve):
        raise RuntimeError('Expected an original world without an active habitat_revision')
    preserved = _saved_biome_settings(raw, level) if preserve else None
    if revision and level.get(BIOME_SOURCE + ('ecology_showcase',), ('',))[-1] != '':
        raise RuntimeError('habitat_revision cannot be enabled for an ecology_showcase world')
    if realism_preview:
        if profile is None:
            profile = 6 if independent_preview else 3
        if profile in (4, 5, 6) and not (independent_preview or preserve):
            raise RuntimeError('Profiles 4–6 require the independent biome pack')
        if not preserve:
            _profile_edit(level, profile)
    exclusions = {}
    if independent_preview:
        if not realism_preview or profile not in (3, 4, 5, 6):
            raise RuntimeError('Independent biomes require a fresh profile 3, 4, 5 or 6 preview')
        exclusions = independent.exclusions(source, replacement)
        exclusions['companion'] = _independent_companion(source, getattr(args, 'independent_companion', None))
        independent.level_edits(raw, level)
    active_profile = profile if realism_preview else level.get(BIOME_PROFILE, (1,))[-1]
    if active_profile == 6 and not {
        'com/github/xandergos/terraindiffusionmc/world/ecology/CanopyPolicy$Crown.class',
        river + 'SurfaceLakes$Fill$Cut.class',
    }.issubset(classes):
        raise RuntimeError('Profile 6 requires a TD build supporting the new independent water and forest rules')
    if active_profile in (5, 6) and 'com/github/xandergos/terraindiffusionmc/pipeline/RegionalStrata.class' not in classes:
        raise RuntimeError('Profiles 5 and 6 require regional rock layers')
    if active_profile in (4, 5, 6):
        if 'com/github/xandergos/terraindiffusionmc/pipeline/RealisticTerrain$TerrainTrace.class' not in classes:
            raise RuntimeError('Profiles 4–6 require terrain tracing support')
        version = 12 if active_profile == 6 else 11
    if active_profile == 3 and river + 'SurfaceLakes.class' in classes:
        version = 10
    features = level.get(('Data', 'WorldGenSettings', 'generate_features'))
    if features is None or features[0] != 1 or features[3] not in (0, 1):
        raise RuntimeError('Source world lacks a valid structure generation setting')
    preview_path = world / 'data/terrain_diffusion_river_preview.dat'
    if preview_path.is_file():
        river_enabled = parser.nbt_fields(gzip.decompress(preview_path.read_bytes())).get(('data', 'enabled'))
        if river_enabled is not None and (river_enabled[0] != 1 or river_enabled[3] != 0):
            raise RuntimeError('TD surface rivers require a source world without enabled river preview')
    setup = {'version': version, 'mode': 'infinite', 'activation': 'fresh-jvm', 'initial_river_cache': 'empty',
             'generate_features': features[3], 'excluded_paths': list(TD_SURFACE_EXCLUDED),
             'source_td_surface_cache': (world / TD_SURFACE_CACHE).exists(), 'habitat_revision': revision,
             **({'independent_biomes': exclusions} if exclusions else {}),
             **({'preserved_biome_settings': preserved} if preserve else {}),
             **({'biome_profile': profile, 'source_biome_profile': level.get(BIOME_PROFILE, (1,))[-1]} if realism_preview else {})}
    if not _habitat_revision(setup):
        del setup['habitat_revision']
    return setup


def _verify_td_surface_inputs(target, manifest):
    setup = manifest['td_surface_rivers']
    revision = _habitat_revision(setup)
    world = target / 'saves/chunk-profile'
    ablation = manifest.get('streams_ablation', {})
    removed = ablation.get('removed_artifact') or {}
    removed_name = 'mods/' + removed.get('source_filename', '')
    original = {name for name in manifest['source_files'] if name.startswith('mods/')}
    staged = {name for name in manifest['files'] if name.startswith('mods/')}
    artifact = manifest['terrain_diffusion_artifact']
    td_name = 'mods/' + artifact.get('source_filename', '')
    if setup.get('independent_biomes'):
        original.remove(independent.verify_exclusions(target, manifest))
        family = setup['independent_biomes']['companion']
        if (manifest['source_files'].get(family['file']) != family['original']
                or manifest['files'].get(family['file']) != family['staged']
                or launch.sha256(target / family['file']) != family['staged']['sha256']):
            raise ValueError('Unverified independent structure family pack')
    disabled = ablation.get('disabled_artifact')
    if disabled:
        streams_excluded = (setup.get('biome_profile') in PREVIEW_PROFILES and removed == {}
                            and disabled.get('mod_id') == 'streamsreflowing'
                            and disabled.get('sha256') == STREAMS3_SHA
                            and disabled.get('source_filename', '').lower().endswith('.jar.disabled')
                            and staged == original and not any('streamsreflowing' in n.lower() for n in staged))
    else:
        streams_excluded = (removed.get('mod_id') == 'streamsreflowing' and removed_name in original
                            and staged == original - {removed_name} and not (target / removed_name).exists())
    if (setup.get('version') not in TD_SURFACE_VERSIONS or setup.get('mode') != 'infinite' or setup.get('activation') != 'fresh-jvm'
            or setup.get('initial_river_cache') != 'empty' or setup.get('excluded_paths') != list(TD_SURFACE_EXCLUDED)
            or not ablation.get('enabled') or not streams_excluded
            or ablation.get('natural_river_profile', {}).get('enabled') != 0
            or manifest.get('streams_setup') or manifest['streams_cache']['enabled']
            or artifact.get('kind') != 'replacement' or td_name not in staged
            or manifest['files'][td_name]['sha256'] != artifact['sha256']
            or any(os.path.lexists(world / path) for path in TD_SURFACE_EXCLUDED)):
        raise RuntimeError('TD surface rivers require a fresh clone with Streams and prior river caches excluded')
    parser = helper()
    raw = gzip.decompress((world / 'level.dat').read_bytes())
    fields = parser.nbt_fields(raw)
    if setup.get('independent_biomes'):
        independent.verify_level(raw, fields, setup['biome_profile'], revision)
    elif 'preserved_biome_settings' in setup:
        _saved_biome_settings(raw, fields, setup['preserved_biome_settings'])
    elif fields.get(HABITAT_REVISION, (0,))[-1] != 0:
        raise RuntimeError('Unexpected habitat_revision in the prepared world')
    if 'biome_profile' in setup:
        profile = setup['biome_profile']
        _profile_edit(fields, profile)
        if fields.get(BIOME_PROFILE, (None,))[-1] != profile:
            raise RuntimeError(f'Fresh preview requires TD biome_profile {profile}')
    initialized = fields.get(('Data', 'initialized'), (None, None, None, None))
    features = fields.get(('Data', 'WorldGenSettings', 'generate_features'), (None, None, None, None))
    natural = parser.nbt_fields(gzip.decompress((world / RIVER_MARKERS[0]).read_bytes()))
    natural_enabled = natural.get(('data', 'enabled'), (None, None, None, None))
    if ((initialized[0], initialized[3]) != (1, 0) or ('Data', 'Player') in fields
            or features[0] != 1 or features[3] not in (0, 1) or features[3] != setup.get('generate_features')
            or (natural_enabled[0], natural_enabled[3]) != (1, 0)):
        raise RuntimeError('TD surface rivers require initialized=0 with unchanged structure generation and natural rivers disabled')


def _td_surface_receipt(target, manifest):
    setup = manifest['td_surface_rivers']
    revision = _habitat_revision(setup)
    directory = target / 'saves/chunk-profile' / TD_SURFACE_CACHE
    marker = directory / 'infinite.bin.gz'
    expected = setup['version']
    if os.path.lexists(directory / 'terrain.bin.gz') or not marker.is_file():
        raise RuntimeError(f'Fresh TD surface rivers did not create the v{expected} world marker')
    with gzip.open(marker, 'rb') as source:
        header = source.read(TD_SURFACE_HEADER.size + 1)
    if len(header) != TD_SURFACE_HEADER.size:
        raise RuntimeError(f'Invalid TD v{expected} river marker length')
    magic, version, seed, scale, profile, resolution, natural_profile, side, spacing, core, halo, tx, tz = (
        TD_SURFACE_HEADER.unpack(header))
    if (expected not in TD_SURFACE_VERSIONS or version == 10 and natural_profile != 3
            or (version == 11) != (natural_profile in (4, 5))
            or (version == 12) != (natural_profile == 6)
            or (magic, version, seed, scale, tx, tz) != (0x54445349, expected, manifest['seed'], manifest['scale'], 0, 0)
            or natural_profile != setup.get('biome_profile', natural_profile)
            or profile not in (1, 2) or min(resolution, side, spacing, core, halo) <= 0):
        raise RuntimeError(f'TD v{expected} river marker does not match the prepared world')
    tiles = sum(path.is_file() for path in directory.glob('*/*/input.bin.gz'))
    if tiles == 0:
        raise RuntimeError(f'TD v{expected} river generation produced no persisted terrain tiles')
    biome_result = {}
    if setup.get('independent_biomes') or 'preserved_biome_settings' in setup:
        raw = gzip.decompress((target / 'saves/chunk-profile/level.dat').read_bytes())
        fields = helper().nbt_fields(raw)
        if setup.get('independent_biomes'):
            biome_result['independent_biomes'] = independent.verify_level(raw, fields, natural_profile, revision)
        else:
            _saved_biome_settings(raw, fields, setup['preserved_biome_settings'])
            biome_result['preserved_biome_settings'] = {'biome_profile': natural_profile, 'habitat_revision': revision}
    return {'version': version, 'seed': seed, 'scale': scale, 'natural_profile': natural_profile, **biome_result,
            'marker_sha256': launch.sha256(marker), 'tiles': tiles}


WORLD_METADATA = ['level.dat', 'data/terrain_diffusion_world_settings.dat',
                'data/terrain_diffusion_natural_rivers.dat', 'data/terrain_diffusion_streams_exact_v1.txt',
                'data/terrain_diffusion_hybrid_aquatic.properties', 'data/terrain_diffusion_river_preview.dat',
                'data/td-structure-placement.json']


def source_payload(source, world, args, missing_packs):
    fresh_streams = getattr(args, 'fresh_streams_3', False)
    for folder in ('config', 'defaultconfigs', 'terrain-diffusion-models', *PACK_AND_RENDER_INPUTS):
        if (source / folder).exists():
            yield source / folder, Path(folder)
    yield source / 'options.txt', Path('options.txt')
    options = dict(line.split(':', 1) for line in (source / 'options.txt').read_text(encoding='utf-8').splitlines() if ':' in line)
    for name in json.loads(options.get('resourcePacks', '[]')):
        if not name.startswith('file/'):
            continue
        relative = name[5:]
        path = source / 'resourcepacks' / relative
        if path.exists():
            yield path, Path('resourcepacks') / relative
        else:
            missing_packs.append(relative)
    iris = dict(line.split('=', 1) for line in (source / 'config/iris.properties').read_text(encoding='utf-8').splitlines() if '=' in line and not line.startswith('#'))
    shader = iris.get('shaderPack')
    if shader:
        for name in (shader, shader + '.txt'):
            if (source / 'shaderpacks' / name).exists():
                yield source / 'shaderpacks' / name, Path('shaderpacks') / name
    yield source.parent / 'instance.cfg', Path('source-instance.cfg')
    for folder in ('datapacks', 'serverconfig'):
        if (world / folder).exists():
            yield world / folder, Path('saves/chunk-profile') / folder
    excluded_streams_marker = 'data/terrain_diffusion_streams_exact_v1.txt'
    for name in WORLD_METADATA:
        if fresh_streams and name in RIVER_MARKERS:
            continue
        if args.without_streams and name == excluded_streams_marker:
            continue
        if (world / name).exists():
            yield world / name, Path('saves/chunk-profile') / name


def prepare(args):
    if getattr(args, 'update_addon', False):
        return _update_addon(args)
    if getattr(args, 'td_surface_rivers', False) and (getattr(args, 'plan', False) or getattr(args, 'offline_only', False)):
        source = launch.DEFAULT_INSTANCE
        _td_surface_setup(args, source, _source_world(source, args.world))
    return reuse.prepare(args, globals())


def _update_addon(args):
    """Refresh only a same-named add-on in a never-launched pre218 clone.

    Keep old inputs and provenance until both writes succeed. The ordinary
    pre-launch hash check still covers every single staged file.
    """
    api = SimpleNamespace(**globals())
    target = reuse.target_for(api, args.name)
    file = target / 'input-manifest.json'
    if (not args.terrain_addon or not args.fresh_streams_3 or args.force or args.offline_only
            or not file.is_file() or file.resolve() != file or reuse.pending(target).exists()
            or any((target / name).exists() for name in ('process.json', 'receipt.json', 'launch-result.json',
                       'logs', 'saves/chunk-profile/region', 'saves/chunk-profile/poi', 'saves/chunk-profile/entities'))):
        raise RuntimeError('Update requires a fresh, unrun pre218 profile with no prior attempt')
    started = time.monotonic()
    m = reuse.read(file)
    previous = reuse.identity(m)
    old = m.get('terrain_addon')
    name = args.terrain_addon.name
    dest = target / 'mods' / name
    relative = 'mods/' + name
    replacement = None
    first = old is None
    if name == reuse.saved.LANE and relative in m['source_files']:
        replacement = lane_candidate(args, (launch.DEFAULT_INSTANCE / 'mods').glob('*.jar'))
        if first:
            old = dict(filename=name, **reuse.saved.LANE_SOURCE)
        if m['files'].get(relative) != dict(sha256=old['sha256'], bytes=old['bytes']):
            raise RuntimeError('Unexpected installed lane source')
    if args.plan and not replacement:
        raise RuntimeError('Update planning is only available for installed lane replacement')
    if (not old or old['filename'] != name or not dest.is_file() or dest.resolve() != dest
            or dest.stat().st_nlink != 1 or args.terrain_addon.resolve() == dest):
        raise RuntimeError('Only an existing extra JAR with the same filename can be updated')
    # Match all installed inputs including the world and the original staged JAR.
    prior = argparse.Namespace(**vars(args))
    prior.terrain_addon = None if first else dest
    match = reuse.live_match(api, prior, target)
    if not match or match[0] != target or reuse.identity(match[1]) != previous:
        raise RuntimeError('Live inputs changed. Prepare a fresh profile.')
    if replacement:
        if launch.sha256(dest) != old['sha256']:
            raise RuntimeError('Staged lane changed')
        original_build = replacement['sha256'] == reuse.saved.LANE_SOURCE['sha256']
        if args.plan:
            records = {**m['files'], relative: dict(sha256=replacement['sha256'], bytes=replacement['bytes'])}
            planned = dict(m, files=records, terrain_addon=replacement)
            if original_build:
                planned.pop('terrain_addon')
            key = reuse.identity(planned)
            return reuse.report(args, 'planned', key=key, changed=previous!=key)
    with tempfile.TemporaryDirectory(dir=target) as tmp:
        stage = Path(tmp)
        records = dict(m['files'])
        del records[relative]
        current = stage_terrain_addon(args.terrain_addon, stage, records, replacement)
        changed = dict(m, files=records, terrain_addon=current)
        if replacement and original_build:
            changed.pop('terrain_addon')
        key = reuse.identity(changed)
        if previous == key:
            return reuse.report(args, 'unchanged', key=key)
        archive = target / 'addon-builds' / old['sha256']
        if archive.resolve() != archive:
            raise RuntimeError('Linked archive refused')
        archive.mkdir(parents=True, exist_ok=True)
        for src, dst in [(dest, archive / name), (file, archive / 'input-manifest.json')]:
            if not dst.exists():
                reuse.runner.copy_verified([(src, dst)])
            if dst.resolve() != dst or reuse.runner.sha256(src) != reuse.runner.sha256(dst):
                raise RuntimeError('Previous add-on archive changed')
        (stage / relative).replace(dest)
        try:
            save(file, changed)
        except BaseException:
            restore = stage / 'rollback.jar'
            reuse.runner.copy_verified([(archive / name, restore)])
            restore.replace(dest)
            raise
    receipt = dict(previous=previous, key=key, seconds=time.monotonic()-started,
                   changed_input_bytes=current['bytes'], retained_files=len(records)-1)
    save(target / 'addon-update.json', receipt)
    return reuse.report(args, 'updated', **receipt)


def _prepare(args):
    global manifest_root
    prepare_started = time.monotonic()
    if plan_path := getattr(args, 'biome_review_plan', None):
        plan = json.loads(Path(plan_path).read_text(encoding='utf-8'))
        _validate_native_biome_plan(plan)
        if not plan.get('playerPhotos'):
            check_budget(plan)
    source = launch.DEFAULT_INSTANCE
    require_live_inputs(source)
    if args.decoder_fp16 and args.decoder_precision:
        raise RuntimeError('--decoder-fp16 cannot be combined with --decoder-precision')
    if getattr(args, 'copy_streams_cache', False) and args.without_streams:
        raise RuntimeError('--copy-streams-cache is incompatible with --without-streams')
    target = WORK / launch.safe_name(args.name)
    if target.exists():
        raise RuntimeError('Fixture already exists; choose a fresh name')
    if active_java_workload():
        raise RuntimeError('Java is running; inspect before preparing a fixture')
    pack = json.loads((source.parent / 'mmc-pack.json').read_text(encoding='utf-8'))
    versions = {c['uid']: c['version'] for c in pack['components']}
    if versions['net.minecraft'] != launch.MC or versions['net.neoforged'] != launch.NEO:
        raise RuntimeError('Installed versions differ from the validated direct launcher')
    launch.production_libraries(launch.DEFAULT_LIBRARIES)
    world = _source_world(source, args.world)
    if not (world / 'level.dat').is_file():
        raise RuntimeError('Source world metadata absent')
    surface_setup = _td_surface_setup(args, source, world) if getattr(args, 'td_surface_rivers', False) else None
    if plan_path and 'previewProfile' in plan and plan['previewProfile'] != (surface_setup or {}).get('biome_profile'):
        raise RuntimeError('Photo plan and requested preview profile differ')
    target.mkdir(parents=True)
    manifest_root = target
    files = {}
    source_jars = sorted((source / 'mods').glob('*.jar'))
    streams_sources = [jar for jar in source_jars if 'streamsreflowing' in jar.name.lower()]
    disabled = _disabled_streams(source) if (not streams_sources and surface_setup
                                            and surface_setup.get('biome_profile') in PREVIEW_PROFILES) else None
    if not disabled and len(streams_sources) != 1:
        raise RuntimeError(f'Expected exactly one StreamsReflowing JAR filename, found: {[p.name for p in streams_sources]}')
    source_streams = disabled or streams_identity(streams_sources[0])
    fresh_streams = getattr(args, 'fresh_streams_3', False)
    if fresh_streams:
        if source_streams['sha256'] != STREAMS3_SHA or args.without_streams or getattr(args, 'copy_streams_cache', False):
            raise RuntimeError('Use installed Streams pre218 with fresh graph files')
    addon = getattr(args, 'terrain_addon', None)
    lane = lane_candidate(args, source_jars) if addon and any(jar.name == addon.name for jar in source_jars) else None
    if lane and lane['sha256'] == reuse.saved.LANE_SOURCE['sha256']:
        lane = addon = None
    copy_started = time.monotonic()
    omit = (surface_setup or {}).get('independent_biomes', {})
    family = omit.get('companion', {})
    copy_group(((Path(family['path']) if 'mods/' + jar.name == family.get('file') else jar,
                 target / 'mods' / jar.name) for jar in source_jars
                if (not lane or jar.name != addon.name) and 'mods/' + jar.name != omit.get('jar')), files)
    copy_seconds = {'mods': time.monotonic() - copy_started}
    source_files = json.loads(json.dumps(files))
    if omit:
        source_files[omit['jar']] = omit['removed'][omit['jar']]
        source_files[family['file']] = family['original']
    if lane:
        source_files['mods/' + addon.name] = dict(lane['replaces_installed'])
    river_setup = None
    if fresh_streams:
        river_setup = {'kind': 'new-world-pre218', 'artifact': source_streams,
                       'excluded_metadata': list(RIVER_MARKERS)}
    addon_identity = stage_terrain_addon(addon, target, files, lane) if addon else None
    streams_ablation = {'enabled': bool(args.without_streams), 'removed_artifact': None}
    if disabled:
        streams_ablation['disabled_artifact'] = disabled
    elif args.without_streams:
        staged = target / 'mods' / streams_sources[0].name
        relative = staged.relative_to(target).as_posix()
        if not staged.is_file() or launch.sha256(staged) != source_streams['sha256']:
            raise RuntimeError('Staged StreamsReflowing artifact changed before clone-only exclusion')
        staged.unlink()
        files.pop(relative, None)
        streams_ablation['removed_artifact'] = source_streams
    td_sources = [jar for jar in source_jars
                  if jar.name.lower().endswith('.jar') and 'terrain-diffusion-mc' in jar.name.lower()]
    if len(td_sources) != 1:
        raise RuntimeError(f'Expected exactly one active Terrain Diffusion JAR, found: {[p.name for p in td_sources]}')
    source_td = {'source_filename': td_sources[0].name, **td_identity(td_sources[0])}
    selected_td = {'kind': 'installed', **source_td}
    if args.td_jar:
        replacement = Path(args.td_jar).resolve()
        candidate = td_identity(replacement)
        if replacement == td_sources[0].resolve():
            raise RuntimeError('--td-jar must be a different built artifact; omit it for the installed baseline')
        destination = target / 'mods' / td_sources[0].name
        shutil.copy2(replacement, destination)
        if launch.sha256(destination) != candidate['sha256']:
            raise RuntimeError('TD replacement changed while copying')
        relative = destination.relative_to(target).as_posix()
        files[relative] = {'sha256': candidate['sha256'], 'bytes': candidate['bytes']}
        selected_td = {'kind': 'replacement', 'source_filename': td_sources[0].name, **candidate}
    output_world = target / 'saves/chunk-profile'
    missing_packs = []
    for src, relative in source_payload(source, world, args, missing_packs):
        copy_started = time.monotonic()
        copy_checked(src, target / relative, files, exclude=omit.get('removed', ()))
        group = relative.parts[0]
        copy_seconds[group] = copy_seconds.get(group, 0) + time.monotonic() - copy_started
    excluded_streams_marker = 'data/terrain_diffusion_streams_exact_v1.txt'
    streams_cache = {'enabled': False}
    if getattr(args, 'copy_streams_cache', False):
        streams_cache = _copy_streams_cache(world, output_world, files)
    raw = gzip.decompress((output_world / 'level.dat').read_bytes())
    nbt = helper()
    fields = nbt.nbt_fields(raw)
    seed = fields[('Data', 'WorldGenSettings', 'seed')][3]
    edits = []
    edit_biomes = surface_setup and 'biome_profile' in surface_setup and 'preserved_biome_settings' not in surface_setup
    if edit_biomes:
        edits.append(_profile_edit(fields, surface_setup['biome_profile']))
        if revision := _habitat_revision(surface_setup):
            edits.append(_biome_int_edit(fields, HABITAT_REVISION, revision))
    if omit:
        edits.extend(independent.level_edits(raw, fields))
    player = fields.get(('Data', 'Player'))
    if player:
        kind, start, end, _ = player
        header = bytes([10]) + struct.pack('>H', 6) + b'Player'
        if raw[start-len(header):start] != header:
            raise RuntimeError('Unexpected Player tag header')
        edits.append((start-len(header), end, b''))
    kind, start, end, _ = fields[('Data', 'initialized')]
    if kind != 1:
        raise RuntimeError('Unexpected initialized tag')
    edits.append((start, end, b'\x00'))
    for start, end, replacement in sorted(edits, reverse=True):
        raw = raw[:start] + replacement + raw[end:]
    final_fields = nbt.nbt_fields(raw)
    if ('Data', 'Player') in final_fields or final_fields[('Data', 'WorldGenSettings', 'seed')][3] != seed:
        raise RuntimeError('Fresh world metadata verification failed')
    (output_world / 'level.dat').write_bytes(gzip.compress(raw, mtime=0))
    settings = nbt.nbt_fields(gzip.decompress((output_world / 'data/terrain_diffusion_world_settings.dat').read_bytes()))
    # The saved codec omits its semantic default, scale 2.
    saved_scale = settings.get(('data', 'scale'), (None, None, None, 2))[3]
    if type(saved_scale) is not int or not 1 <= saved_scale <= 6:
        raise RuntimeError(f'Invalid saved Terrain Diffusion scale: {saved_scale!r}')
    source_metadata = {name: launch.sha256(world / name) for name in WORLD_METADATA if (world / name).is_file()}
    overrides = {}
    template_override = None
    if getattr(args, 'keep_structure_templates', False):
        template_override = _keep_structure_templates(target, overrides)
    if args.without_streams:
        natural = output_world / 'data/terrain_diffusion_natural_rivers.dat'
        if not natural.is_file():
            raise RuntimeError('Streams ablation requires persisted natural-river world metadata')
        natural_profile = disable_natural_rivers(natural)
        relative = natural.relative_to(target).as_posix()
        overrides[relative] = natural_profile['sha256']
        streams_ablation['natural_river_profile'] = natural_profile
        marker_source = world / excluded_streams_marker
        streams_ablation['excluded_exact_marker'] = {
            'path': excluded_streams_marker, 'present_in_source': marker_source.is_file(),
            'source_sha256': launch.sha256(marker_source) if marker_source.is_file() else None,
            'staged': False,
        }
    config = target / 'config' / 'terrain-diffusion-mc.properties'
    if not config.is_file():
        raise RuntimeError('Terrain Diffusion configuration is absent from clone')
    precision_value = property_value(config, 'inference.decoder_precision')
    if precision_value not in (None, 'fp32', 'fp16'):
        raise RuntimeError(f'Unsupported inference.decoder_precision in clone config: {precision_value!r}')
    precision = {'mode': 'fp32', 'decoder_candidate': None, 'selection': 'installed-default'}
    if args.decoder_fp16:
        candidate = fp16_decoder_identity(Path(args.decoder_fp16).resolve())
        destination = target / 'terrain-diffusion-models' / 'decoder_model_fp16.onnx'
        shutil.copy2(candidate['path'], destination)
        if launch.sha256(destination) != candidate['sha256']:
            raise RuntimeError('FP16 decoder changed while copying')
        relative = destination.relative_to(target).as_posix()
        files[relative] = {'sha256': candidate['sha256'], 'bytes': candidate['bytes']}
        set_property(config, 'inference.decoder_precision', 'fp16')
        overrides['config/terrain-diffusion-mc.properties'] = launch.sha256(config)
        precision = {'mode': 'fp16', 'decoder_candidate': {
            'source': candidate,
            'staged_path': relative,
            'selected_config': 'inference.decoder_precision=fp16',
        }, 'selection': 'candidate-override'}
    elif args.decoder_precision == 'fp32':
        set_property(config, 'inference.decoder_precision', 'fp32')
        overrides['config/terrain-diffusion-mc.properties'] = launch.sha256(config)
        precision = {'mode': 'fp32', 'decoder_candidate': None, 'selection': 'forced-fp32'}
    elif precision_value == 'fp16':
        source_candidate = source / 'terrain-diffusion-models' / 'decoder_model_fp16.onnx'
        candidate = fp16_decoder_identity(source_candidate)
        destination = target / 'terrain-diffusion-models' / 'decoder_model_fp16.onnx'
        fp16_decoder_identity(destination)
        precision = {'mode': 'fp16', 'decoder_candidate': {
            'source': candidate,
            'staged_path': destination.relative_to(target).as_posix(),
            'selected_config': 'inference.decoder_precision=fp16',
        }, 'selection': 'installed-fp16'}
    elif precision_value == 'fp32':
        precision = {'mode': 'fp32', 'decoder_candidate': None, 'selection': 'installed-fp32'}
    if args.no_shaders:
        config = target / 'config/iris.properties'
        content, count = re.subn(r'(?m)^enableShaders=true$', 'enableShaders=false', config.read_text(encoding='utf-8'))
        if count != 1:
            raise RuntimeError('Expected exactly one enabled shader setting in source')
        config.write_text(content, encoding='utf-8')
        overrides['config/iris.properties'] = launch.sha256(config)
    active_mod_jars = len(list((target / 'mods').glob('*.jar')))
    extra = addon_identity is not None and 'replaces_installed' not in addon_identity
    expected_active_mod_jars = len(source_jars) - int(args.without_streams and not disabled) + int(extra) - int(bool(omit))
    if active_mod_jars != expected_active_mod_jars:
        raise RuntimeError(f'Unexpected staged mod count: {active_mod_jars}, expected {expected_active_mod_jars}')
    manifest = {
        'source': str(source), 'source_world': str(world), 'versions': versions, 'seed': seed,
        'scale': saved_scale, 'active_mod_jars': active_mod_jars,
        'expected_active_mod_jars': expected_active_mod_jars,
        'files': files, 'source_files': source_files,
        'streams_ablation': streams_ablation,
        **({'streams_setup': river_setup} if river_setup else {}),
        **({'td_surface_rivers': surface_setup} if surface_setup else {}),
        'source_terrain_diffusion_artifact': source_td,
        **({'terrain_addon': addon_identity} if addon_identity else {}),
        'terrain_diffusion_artifact': selected_td,
        'source_world_metadata_sha256': source_metadata,
        'fresh_level_dat_sha256': launch.sha256(output_world / 'level.dat'),
        'excluded_world_data': ['regions', 'entities', 'poi', 'playerdata', 'structure index']
            + ([] if getattr(args, 'copy_streams_cache', False) else ['Streams graphs'])
            + (['TD surface river tiles', 'TD preview river caches'] if surface_setup else []),
        'streams_cache': streams_cache,
        'world_edits': ['remove copied Data.Player', 'initialized=0']
            + ([f"overworld biome_profile={surface_setup['biome_profile']}"] if edit_biomes else [])
            + ([f"overworld habitat_revision={surface_setup['habitat_revision']}"] if edit_biomes and surface_setup.get('habitat_revision') else [])
            + (['terralith=false; select the independent TD pack, exclude Terralith and its compatibility pack'] if omit else [])
            + (['natural-river data.enabled=0 for Streams removal ablation',
                'exclude Streams exact-terrain marker'] if args.without_streams else [])
            + ([f"enable TD v{surface_setup['version']} surface rivers in the fresh client launch"] if surface_setup else []),
        'input_overrides': overrides, 'shaders_disabled_for_diagnostic': args.no_shaders,
        **({'keep_structure_templates': template_override} if template_override else {}),
        'decoder_precision': precision,
        'missing_selected_resourcepacks_in_source': missing_packs,
        'complete': True,
    }
    if surface_setup:
        _verify_td_surface_inputs(target, manifest)
    save(target / 'input-manifest.json', manifest)
    save(target / 'prepare-timing.json', {'throughManifestSeconds': time.monotonic() - prepare_started,
                                          'verifiedCopySecondsByGroup': copy_seconds})
    return target


def probe_sources():
    base = ROOT / 'tools/chunk_profile'
    hashes = {p.relative_to(base).as_posix(): launch.sha256(p) for folder in ('java', 'resources')
              for p in sorted((base / folder).rglob('*')) if p.is_file()}
    return hashes


def cached_probe(hashes):
    cache = WORK / ('compiled-probe-268.json' if launch.NEO == PREVIEW_NEO else 'compiled-probe.json')
    if cache.is_file():
        prior = json.loads(cache.read_text(encoding='utf-8'))
        if prior['sources'] == hashes and Path(prior['jar']).is_file() and launch.sha256(Path(prior['jar'])) == prior['sha256']:
            return Path(prior['jar'])
    return None


def build():
    base = ROOT / 'tools/chunk_profile'
    hashes = probe_sources()
    if jar := cached_probe(hashes):
        return jar
    cache = WORK / ('compiled-probe-268.json' if launch.NEO == PREVIEW_NEO else 'compiled-probe.json')
    classes = WORK / f'classes-{time.time_ns()}'
    classes.mkdir(parents=True)
    sources = sorted((base / 'java').rglob('*.java'))
    if not sources:
        raise RuntimeError('Diagnostic source missing')
    result = subprocess.run([str(launch.DEFAULT_JAVA.with_name('javac.exe')), '-encoding', 'UTF-8', '--release', '21',
        '-proc:none', '-cp', launch.compile_classpath(launch.DEFAULT_LIBRARIES), '-d', str(classes), *map(str, sources)],
        capture_output=True, text=True, errors='replace', creationflags=FLAGS)
    (classes / 'compile.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    if result.returncode:
        raise RuntimeError(result.stdout + result.stderr)
    jar = WORK / f'chunk-profile-{time.time_ns()}.jar'
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as archive:
        for directory in (classes, base / 'resources'):
            for path in directory.rglob('*'):
                if path.is_file() and path.name != 'compile.log':
                    archive.write(path, path.relative_to(directory).as_posix())
    save(cache, {'sources': hashes, 'jar': str(jar), 'sha256': launch.sha256(jar)})
    return jar


def requested_thread_dump(target, pid, mtime_ns):
    """Capture a diagnostic dump only after the operator changes the clone-local request file."""
    output = target / f'threads-request-{mtime_ns}.txt'
    command = [str(launch.DEFAULT_JAVA.with_name('jcmd.exe')), str(pid), 'Thread.print']
    record = {'mtime_ns': mtime_ns, 'file': output.name, 'command': 'jcmd Thread.print'}
    def output_bytes(value):
        return value if isinstance(value, bytes) else b'' if value is None else str(value).encode('utf-8', errors='replace')
    try:
        result = subprocess.run(command, capture_output=True, creationflags=FLAGS, timeout=30)
        payload = output_bytes(result.stdout) + output_bytes(result.stderr)
        record['exit_code'] = result.returncode
    except subprocess.TimeoutExpired as failure:
        payload = output_bytes(failure.stdout) + output_bytes(failure.stderr)
        record['error'] = 'TimeoutExpired'
    except OSError as failure:
        payload = str(failure).encode('utf-8', errors='replace')
        record['error'] = failure.__class__.__name__
    try:
        output.write_bytes(payload)
    except OSError as failure:
        record['write_error'] = failure.__class__.__name__
    return record


def _tree_hashes(root):
    """Hash a clone-local mutable tree after the first successful lifecycle."""
    if not root.exists():
        return {}
    return {path.relative_to(root).as_posix(): launch.sha256(path)
            for path in sorted(root.rglob('*')) if path.is_file()}


def _audit_passed(receipt):
    audit = receipt.get('fastnoiseBiomeAudit') if isinstance(receipt, dict) else None
    if not isinstance(audit, dict) or audit.get('status') != 'passed':
        return False
    is_restart = receipt.get('verifyRestart') is True
    if not is_restart:
        cardinalities = audit.get('cardinalities')
        required = {1, 2, 3, 4, 7, 8, 9, 10, 16, 17, 32, 33, 64}
        if (not isinstance(cardinalities, list) or not required.issubset(set(cardinalities))
                or len(cardinalities) < 25):
            return False
    # The concrete generated target is recorded per phase, separately from the
    # synthetic 1..64 cardinality cases at the receipt root.
    if is_restart and audit.get('mode') != 'saved-chunk-reload':
        return False
    delivery = receipt.get('fastnoiseClientDelivery')
    if (not isinstance(delivery, dict) or delivery.get('status') != 'passed'
            or not delivery.get('actualClientPacket') or receipt.get('saveFlushed') is not True):
        return False
    chunks = [sample for phase in receipt.get('phases', ()) if isinstance(phase, dict)
              for sample in phase.get('chunks', ()) if isinstance(sample, dict)]
    audits = [sample.get('fastnoiseBiomeAudit') for sample in chunks]
    return (bool(chunks)
            and all(isinstance(audit, dict) and audit.get('status') == 'passed'
                    and audit.get('biomeFingerprint')
                    and isinstance(audit.get('maxBiomeCardinality'), int)
                    for audit in audits)
            and any(audit['maxBiomeCardinality'] > 8 for audit in audits))


def _wetland_spatial_audit_passed(receipt, target):
    """Validate the fresh, clone-local spatial CSV referenced by its receipt."""
    audit = receipt.get('wetlandSpatialAudit') if isinstance(receipt, dict) else None
    if (not isinstance(audit, dict) or audit.get('status') != 'passed'
            or not isinstance(audit.get('samples'), int) or audit['samples'] < 262144
            or audit.get('file') != 'wetland-spatial.csv'
            or not isinstance(audit.get('csvSha256'), str)):
        return False
    csv = target / audit['file']
    return csv.is_file() and launch.sha256(csv) == audit['csvSha256']


def _wetland_sites(value):
    """Accept exactly four block-coordinate sites in the diagnostic's wire format."""
    if value is None:
        return None
    if not re.fullmatch(r'-?\d+,-?\d+(;-?\d+,-?\d+){3}', value):
        raise RuntimeError('--wetland-sites requires exactly four x,z pairs separated by semicolons')
    return value


def _wetland_site_string(audit):
    sites = audit.get('sites', [])
    names = ['reed', 'mangrove', 'freshwater', 'riparian']
    if ([site.get('name') for site in sites] != names
            or any(not isinstance(site.get('center'), list) or len(site['center']) != 2
                   or any(type(number) is not int for number in site['center']) for site in sites)):
        raise RuntimeError('Wetland receipt requires four named integer-coordinate sites')
    return ';'.join(','.join(map(str, site['center'])) for site in sites)


def _wetland_input_hashes(manifest):
    """Compare prepared inputs, allowing only the TD implementation to change."""
    td = 'mods/' + manifest['terrain_diffusion_artifact']['source_filename']
    hashes = {Path(name).as_posix(): entry['sha256'] for name, entry in manifest['files'].items()}
    hashes.update(manifest.get('input_overrides', {}))
    if td not in hashes or not manifest.get('fresh_level_dat_sha256'):
        raise RuntimeError('Wetland baseline lacks prepared artifact/world identity')
    hashes.pop(td)
    hashes['saves/chunk-profile/level.dat'] = manifest['fresh_level_dat_sha256']
    return hashes


def _wetland_inputs(args, manifest, restart):
    """Reject mismatched coordinate provenance before compilation or game launch."""
    sites = _wetland_sites(getattr(args, 'wetland_sites', None))
    seed = getattr(args, 'wetland_seed', None)
    baseline = getattr(args, 'wetland_baseline', None)
    enabled = getattr(args, 'wetland_spatial_audit', False)
    if (sites is not None or seed is not None or baseline is not None) and not enabled:
        raise RuntimeError('Wetland sites/seed/baseline require --wetland-spatial-audit')
    if baseline is not None:
        if restart:
            raise RuntimeError('--wetland-baseline is for fresh comparisons, not restart')
        baseline = Path(baseline).resolve()
        previous = json.loads((baseline / 'input-manifest.json').read_text(encoding='utf-8'))
        process = json.loads((baseline / 'process.json').read_text(encoding='utf-8'))
        result = json.loads((baseline / 'launch-result.json').read_text(encoding='utf-8'))
        receipt = json.loads((baseline / 'receipt.json').read_text(encoding='utf-8'))
        if (result.get('exit_code') != 0 or result.get('timed_out') is not False
                or result.get('passed') is not True or receipt.get('status') != 'success'
                or not process.get('wetland_spatial_audit')
                or not _wetland_spatial_audit_passed(receipt, baseline)):
            raise RuntimeError('Wetland baseline requires successful retained spatial evidence')
        audit = receipt['wetlandSpatialAudit']
        for key in ('seed', 'scale', 'versions'):
            if key not in previous or previous[key] != manifest.get(key):
                raise RuntimeError(f'Wetland baseline {key} differs from prepared inputs')
        if audit.get('seed') != manifest['seed']:
            raise RuntimeError('Wetland baseline receipt seed differs from prepared inputs')
        if _wetland_input_hashes(previous) != _wetland_input_hashes(manifest):
            raise RuntimeError('Wetland baseline mods/settings/models/initial caches differ')
        # Chunk order and diagnostic switches also affect the inference workload.
        for key in ('side', 'chunk_x', 'chunk_z', 'regions', 'request_telemetry',
                    'streams_settle_seconds', 'streams_ground_marine', 'streams_batch_sampling',
                    'streams_ground_marine_audit', 'fastnoise_biome_audit'):
            if key not in process or process[key] != getattr(args, key):
                raise RuntimeError(f'Wetland baseline launch setting differs: {key}')
        for key, value in (('settle_seconds', args.settle), ('phase_timeout_seconds', args.phase_timeout)):
            if process.get(key) != value:
                raise RuntimeError(f'Wetland baseline lacks matching launch setting: {key}')
        prior_sites = _wetland_site_string(audit)
        if sites is not None and sites != prior_sites:
            raise RuntimeError('Wetland comparison sites differ from baseline')
        sites = prior_sites
        if seed is not None and seed != manifest['seed']:
            raise RuntimeError('Wetland coordinate seed differs from prepared world')
        seed = manifest['seed']
    if sites is not None and seed is None:
        raise RuntimeError('--wetland-sites requires --wetland-seed or --wetland-baseline')
    if seed is not None and seed != manifest['seed']:
        raise RuntimeError('Wetland coordinate seed differs from prepared world')
    return sites, None if baseline is None else str(baseline)


def _audit_preflight(target, fastnoise, wetland, *, request=None):
    """Cheap source/fixture checks fail closed before diagnostic build or GPU use."""
    checks = []
    if fastnoise:
        checks.append('tools/streams_probe/test_fastnoise_gate.py')
    if wetland:
        checks.extend(('tools/test_macro_context.py',
                       'tools/terrain_sampling/test_analyze_wetland_spatial.py'))
    if not checks:
        return
    evidence = {'status': 'running', 'scope': 'repository source checks; runtime JAR audited in game',
                'checks': []}
    for index, script in enumerate(checks):
        if request is not None:
            log_path, code, status = reuse.check(ROOT, target, script, request, active_java_workload)
        else:
            log_path = target / f'audit-preflight-{index}.log'
            with log_path.open('w', encoding='utf-8') as log:
                code = subprocess.run([sys.executable, '-B', str(ROOT / script)], cwd=ROOT,
                                      stdout=log, stderr=subprocess.STDOUT, creationflags=FLAGS).returncode
            status = 'ran'
        evidence['checks'].append({'script': script, 'exit_code': code,
                                   'log': str(log_path) if request else log_path.name, 'status': status})
        evidence['status'] = 'failed' if code else 'running'
        save(target / 'audit-preflight.json', evidence)
        if code:
            raise RuntimeError(f'Audit preflight failed before game launch: {script}; see {log_path}')
    evidence['status'] = 'passed'
    save(target / 'audit-preflight.json', evidence)


def _wetland_report(receipt, target, manifest, sites, baseline):
    """Require measured grid geometry, then retain metrics separately from visual acceptance."""
    if not _wetland_spatial_audit_passed(receipt, target):
        raise RuntimeError('Wetland spatial receipt or CSV hash is invalid')
    audit = receipt['wetlandSpatialAudit']
    measured_sites = _wetland_site_string(audit)
    if (audit.get('seed') != manifest['seed'] or audit.get('samples') != 262144
            or audit.get('windows') != 4 or audit.get('sideBlocks') != 1024
            or audit.get('stepBlocks') != 4 or (sites is not None and sites != measured_sites)):
        raise RuntimeError('Wetland runtime seed/sites/grid differs from requested inputs')
    spec = importlib.util.spec_from_file_location('wetland_analysis',
                                                 ROOT / 'tools/terrain_sampling/analyze_wetland_spatial.py')
    analyzer = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(analyzer)
    report = analyzer.analyse(target / audit['file'], target / 'wetland-analysis')
    if set(report['windows']) != {site['name'] for site in audit['sites']}:
        raise RuntimeError('Wetland CSV window names differ from runtime receipt')
    for site in audit['sites']:
        window = report['windows'][site['name']]
        x, z = site['center']
        if (window['sampleCount'] != 65536 or window['gridStepBlocks'] != 4
                or window['extentBlocks'] != {'x': [x - 512, x + 512], 'z': [z - 512, z + 512]}):
            raise RuntimeError(f'Wetland CSV geometry differs from receipt: {site["name"]}')
    report['provenance'] = {'seed': manifest['seed'], 'scale': manifest['scale'],
                            'sites': measured_sites, 'csvSha256': audit['csvSha256'],
                            'inputManifestSha256': launch.sha256(target / 'input-manifest.json'),
                            'tdArtifact': manifest['terrain_diffusion_artifact'], 'baseline': baseline}
    save(target / 'wetland-analysis/summary.json', report)
    return {'status': 'measured', 'qualityAcceptance': 'review_required',
            'summary': 'wetland-analysis/summary.json',
            'summarySha256': launch.sha256(target / 'wetland-analysis/summary.json')}


def _freeze_restart_inputs(target):
    snapshot = {
        'version': 1,
        'mutable': {name: _tree_hashes(target / name)
                    for name in ('config', 'terrain-diffusion-models', 'saves/chunk-profile', *PACK_AND_RENDER_INPUTS)},
        'mods': _tree_hashes(target / 'mods'),
    }
    save(target / 'restart-input-manifest.json', snapshot)
    return snapshot


def _verify_restart_inputs(target, snapshot):
    for name, expected in snapshot['mutable'].items():
        actual = _tree_hashes(target / name)
        if actual != expected:
            raise RuntimeError(f'Restart input changed after freeze: {name}')
    if _tree_hashes(target / 'mods') != snapshot['mods']:
        raise RuntimeError('Restart mod set changed after freeze')


def _verify_initial_mods(target, manifest, diagnostic_sha256):
    """Bind a reload to exactly the active artifacts selected at preparation."""
    expected = {}
    for relative, entry in manifest['files'].items():
        if Path(relative).parent.as_posix() != 'mods':
            continue
        expected[Path(relative).name] = manifest.get('input_overrides', {}).get(relative, entry['sha256'])
    actual = {path.name: launch.sha256(path) for path in (target / 'mods').glob('*.jar')}
    diagnostic_names = [name for name, digest in actual.items() if digest == diagnostic_sha256]
    if len(diagnostic_names) != 1:
        raise RuntimeError('Prior diagnostic JAR is missing, duplicated, or changed')
    expected[diagnostic_names[0]] = diagnostic_sha256
    if actual != expected:
        raise RuntimeError('Restart mod artifacts differ from the initial manifest')


def _requested_chunks(regions, side, fallback_x, fallback_z):
    starts = [(fallback_x, fallback_z)] if not regions else [tuple(map(int, pair.split(','))) for pair in regions.split(';')]
    return [(x + dx, z + dz) for x, z in starts for dx in range(side) for dz in range(side)]


def _saved_chunk_headers_present(world, chunks):
    """A restart must read prior FULL chunks rather than silently regenerate them."""
    for chunk_x, chunk_z in chunks:
        path = world / 'region' / f'r.{chunk_x >> 5}.{chunk_z >> 5}.mca'
        if not path.is_file() or path.stat().st_size < 4096:
            return False
        with path.open('rb') as region:
            index = ((chunk_z & 31) * 32 + (chunk_x & 31)) * 4
            region.seek(index)
            if region.read(4)[:3] == b'\0\0\0':
                return False
    return True


def _wetland_terrain_review_passed(receipt, target):
    """Require the bounded final-world review without treating it as the spatial census."""
    review = receipt.get('wetlandTerrainReview') if isinstance(receipt, dict) else None
    if not isinstance(review, dict) or review.get('status') != 'passed':
        return False
    if review.get('seed') != -2049264310295890081 or review.get('scale') != 1:
        return False
    sites = review.get('sites')
    expected = {'freshwater': [17383, 3260], 'mangrove': [17647, 3406],
                'swamp_ruin': [17828, 3408]}
    if (not isinstance(sites, list) or len(sites) != len(expected)
            or {site.get('name') for site in sites if isinstance(site, dict)} != set(expected)):
        return False
    root = target.resolve()
    for site in sites:
        if not isinstance(site, dict) or site.get('status') != 'passed':
            return False
        if expected.get(site.get('name')) != site.get('center'):
            return False
        if site.get('reachedServerTicks', 0) < 100 or site.get('fullChunkCount') != 9:
            return False
        if site.get('siteChunkCount') != 9 or not site.get('clientTargetChunkArrived'):
            return False
        snapshots = site.get('surfaceWaterMudTreeSupportSnapshots')
        eligibility = site.get('tickEligibility')
        if (site.get('phase') != 'after_100_actual_server_ticks_before_ticket_release'
                or not isinstance(snapshots, list) or len(snapshots) != 9
                or not isinstance(eligibility, dict)
                or eligibility.get('ticketLevel') != 31
                or eligibility.get('allBlockTickEligible') is not True):
            return False
        path = site.get('screenshotPath')
        if not isinstance(path, str):
            return False
        try:
            screenshot = Path(path).resolve()
            screenshot.relative_to(root)
        except (OSError, ValueError):
            return False
        if not screenshot.is_file() or screenshot.stat().st_size < 1024:
            return False
    return True


def _biome_review_plan(args, manifest, target, restart):
    """Stage a review plan only after binding it to current sources and the clone JAR."""
    supplied = getattr(args, 'biome_review_plan', None)
    if not supplied:
        return None
    source = Path(supplied).resolve()
    if not source.is_file():
        raise RuntimeError(f'Biome review plan is not a file: {source}')
    try:
        plan = json.loads(source.read_text(encoding='utf-8'))
    except (OSError, ValueError) as failure:
        raise RuntimeError(f'Biome review plan is invalid JSON: {source}') from failure
    if not isinstance(plan, dict) or plan.get('schema') != 1:
        raise RuntimeError('Biome review plan must have schema 1')
    _validate_native_biome_plan(plan)
    if not plan.get('playerPhotos'):
        check_budget(plan)
    fingerprint = source_fingerprint(ROOT)
    artifact = manifest['terrain_diffusion_artifact']['sha256']
    if plan.get('sourceFingerprint') != fingerprint:
        raise RuntimeError('Biome review plan sourceFingerprint differs from current production sources')
    if plan.get('artifactSha256') != artifact:
        raise RuntimeError('Biome review plan artifactSha256 differs from the selected fixture JAR')
    if plan.get('seed') != manifest.get('seed') or plan.get('scale') != manifest.get('scale'):
        raise RuntimeError('Biome review plan seed/scale differs from the prepared fixture')
    if 'previewProfile' in plan and plan['previewProfile'] != manifest.get('td_surface_rivers', {}).get('biome_profile'):
        raise RuntimeError('Photo plan and prepared preview profile differ')
    if not isinstance(plan.get('requiredBiomes'), list) or not plan['requiredBiomes']:
        raise RuntimeError('Biome review plan requires nonempty requiredBiomes')
    try:
        verify_preset_plan(plan, manifest, target, ROOT, changed_biome_resource_ids(ROOT), stage=True)
    except (ValueError, OSError) as failure:
        raise RuntimeError(str(failure)) from failure
    if not isinstance(plan.get('windows'), list) or not plan['windows']:
        raise RuntimeError('Biome review plan requires windows')
    for field in ('regressionSites', 'explicitSites'):
        for site in plan.get(field, []):
            if not isinstance(site, dict) or not isinstance(site.get('x'), int) or not isinstance(site.get('z'), int):
                raise RuntimeError(f'Biome review {field} must contain integer x/z')
            if not any(window['minX'] <= site['x'] <= window['maxX'] and window['minZ'] <= site['z'] <= window['maxZ']
                       for window in plan['windows'] if isinstance(window, dict)):
                raise RuntimeError('Biome review sites must stay inside plan windows')
    staged = target / ('biome-visual-review-restart-plan.json' if restart else 'biome-visual-review-plan.json')
    if staged.is_symlink() or (staged.exists() and (not staged.is_file() or launch.sha256(source) != launch.sha256(staged))):
        raise RuntimeError(f'Biome review plan destination already exists: {staged}')
    if not staged.exists():
        shutil.copy2(source, staged)
    if launch.sha256(source) != launch.sha256(staged):
        raise RuntimeError('Biome review plan changed during staging')
    return {'path': staged, 'sha256': launch.sha256(staged), 'source_fingerprint': fingerprint,
            'artifact_sha256': artifact, 'capture_tool_fingerprint': capture_tool_fingerprint(ROOT), 'data': plan}


def _validate_native_biome_plan(plan):
    """Reject plan shapes that BiomeVisualReview would reject after client launch."""
    def integer(value):
        return isinstance(value, int) and not isinstance(value, bool)

    windows = plan.get('windows')
    if not isinstance(windows, list) or not windows:
        raise RuntimeError('Biome review plan requires nonempty windows')
    window_ids = set()
    for window in windows:
        if not isinstance(window, dict):
            raise RuntimeError('Biome review window must be an object')
        identifier = window.get('id')
        values = tuple(window.get(key) for key in ('minX', 'maxX', 'minZ', 'maxZ'))
        if not isinstance(identifier, str) or not identifier.strip() or not all(map(integer, values)):
            raise RuntimeError('Biome review window has malformed id or bounds')
        min_x, max_x, min_z, max_z = values
        if (identifier in window_ids or min_x > max_x or min_z > max_z
                or min_x % 16 or min_z % 16 or (max_x + 1) % 16 or (max_z + 1) % 16):
            raise RuntimeError('Biome review window bounds must be unique inclusive whole chunks')
        window_ids.add(identifier)

    def inside(x, z):
        return any(w['minX'] <= x <= w['maxX'] and w['minZ'] <= z <= w['maxZ'] for w in windows)

    site_ids = set()
    for field in ('regressionSites', 'explicitSites'):
        rows = plan.get(field, [])
        if not isinstance(rows, list):
            raise RuntimeError(f'Biome review {field} must be an array')
        for site in rows:
            if (not isinstance(site, dict) or not isinstance(site.get('id'), str)
                    or not site['id'].strip() or not integer(site.get('x')) or not integer(site.get('z'))):
                raise RuntimeError(f'Biome review {field} contains a malformed site')
            if site['id'] in site_ids or not inside(site['x'], site['z']):
                raise RuntimeError(f'Biome review {field} site must be unique and inside a window')
            if 'riverPlayerTrials' in site:
                trials = site['riverPlayerTrials']
                if (field != 'explicitSites' or plan.get('playerPhotos') is not True
                        or not isinstance(trials, dict) or set(trials) != {'floating', 'grounded'}):
                    raise RuntimeError('River trials require floating and grounded starts on an explicit player photo site')
                for trial in trials.values():
                    if (not isinstance(trial, dict) or not all(integer(trial.get(k))
                            and abs((trial[k] >> 4) - (site[k] >> 4)) <= 1 for k in ('x', 'z'))):
                        raise RuntimeError('River trial starts must be inside the ticketed 3x3 chunks')
                    if 'camera' in trial:
                        camera = trial['camera']
                        if not isinstance(camera, dict) or not all(type(camera.get(k)) in (int, float)
                                and math.isfinite(camera[k]) for k in ('x', 'y', 'z', 'yaw', 'pitch')):
                            raise RuntimeError('River trial camera requires a finite eye position, yaw and pitch')
            site_ids.add(site['id'])

    try:
        fixed_camera_poses(plan)
    except ValueError as error:
        raise RuntimeError(str(error)) from error
    if 'playerPhotos' in plan:
        if (plan['playerPhotos'] is not True or not site_ids
                or plan.get('regressionSites') or plan.get('inspectionRequests') or plan.get('reviewScope')):
            raise RuntimeError('Player photos require explicit sites')
    if 'previewProfile' in plan or 'panoramaRadius' in plan:
        profile, radius = plan.get('previewProfile'), plan.get('panoramaRadius')
        if not isinstance(plan.get('requiredBiomes'), list) or not plan['requiredBiomes']:
            raise RuntimeError('Biome review plan requires nonempty requiredBiomes')
        if (not integer(profile) or profile not in PREVIEW_PROFILES or not integer(radius) or not 2 <= radius <= 16
                or plan.get('playerPhotos') is not True or plan.get('motionClips')
                or any('fixedCamera' not in s or 'fixedAerialCamera' not in s or 'riverPlayerTrials' in s
                       for s in plan['explicitSites'])):
            raise RuntimeError('Preview comparison needs profile 1, 3, 4, 5 or 6, radius 2..16 and two fixed player cameras')
    if 'motionClips' in plan and (type(plan['motionClips']) is not bool or
            plan['motionClips'] and not plan.get('playerPhotos')):
        raise RuntimeError('motionClips requires player photos')
    requests = plan.get('inspectionRequests', [])
    if not isinstance(requests, list):
        raise RuntimeError('Biome review inspectionRequests must be an array')
    request_ids = set()
    for request in requests:
        if (not isinstance(request, dict) or not isinstance(request.get('id'), str)
                or not request['id'].strip() or request.get('kind') not in {'root', 'bank', 'underwater', 'boundary'}
                or not integer(request.get('x')) or not integer(request.get('z'))):
            raise RuntimeError('Biome review inspection request is malformed')
        detail_view = request.get('detailView', 'bed')
        if (detail_view not in {'bed', 'waterline'}
                or (detail_view == 'waterline' and request['kind'] != 'underwater')):
            raise RuntimeError('Biome review waterline detail requires underwater inspection')
        if request['id'] in request_ids or not inside(request['x'], request['z']):
            raise RuntimeError('Biome review inspection request must be unique and inside a window')
        request_ids.add(request['id'])

    # A scoped report is a bounded bug review.  Its frozen criteria name the
    # only rendered sites; broad biome sampling remains the unscoped workflow.
    try:
        scoped = review_scope(plan)
    except ValueError as failure:
        raise RuntimeError(str(failure)) from failure
    if scoped is not None:
        scoped_ids = {site_id for criterion in scoped['criteria'] for site_id in criterion['siteIds']}
        selected_ids = site_ids | request_ids
        if len(selected_ids) != len(site_ids) + len(request_ids):
            raise RuntimeError('Scoped biome review site and inspection IDs must be globally unique')
        unknown = scoped_ids - selected_ids
        if unknown:
            raise RuntimeError(f'Scoped biome review criteria name undefined sites: {sorted(unknown)}')
        missing = {row['id'] for row in plan.get('regressionSites', [])} - scoped_ids
        if missing:
            raise RuntimeError(f'Scoped criteria omit reported regression sites: {sorted(missing)}')
        planned = {row['id']: (row['x'], row['z'])
                   for field in ('regressionSites', 'explicitSites') for row in plan.get(field, [])}
        fixed = [point for site_id, point in planned.items() if site_id in scoped_ids]
        if len(fixed) != len(set(fixed)):
            raise RuntimeError('Give each frozen fixed coordinate one ID; use that ID in every applicable criterion')
        planned.update({row['id']: (row['x'], row['z']) for row in requests})
        facts_ref = scoped['baseline']['facts']
        facts_path = Path(facts_ref['path'])
        if not facts_path.is_absolute():
            facts_path = ROOT / facts_path
        if not facts_path.is_file():
            raise RuntimeError('Scoped biome review baseline facts are unavailable')
        if launch.sha256(facts_path) != facts_ref['sha256']:
            raise RuntimeError('Scoped biome review baseline facts changed')
        try:
            facts = json.loads(facts_path.read_text(encoding='utf-8-sig'))
            fact_sites = {row['id']: (row['x'], row['z']) for row in facts['sites']}
        except (KeyError, TypeError, ValueError, OSError) as failure:
            raise RuntimeError('Scoped biome review baseline facts are malformed') from failure
        mismatched = sorted(site_id for site_id in scoped_ids
                            if fact_sites.get(site_id) != planned[site_id])
        if mismatched:
            raise RuntimeError('Scoped baseline facts differ from frozen requested sites: ' + ', '.join(mismatched))

    maximum = plan.get('maxSites', 16)
    if not integer(maximum) or not 1 <= maximum <= 64:
        raise RuntimeError('Biome review maxSites must be 1..64')
    if scoped is not None and maximum < len(scoped_ids):
        raise RuntimeError('Scoped biome review maxSites is below its frozen evidence sites')
    for field in ('terrainTraceSites', 'generationTraceSites'):
        rows = plan.get(field, [])
        if not isinstance(rows, list) or len(rows) > 8 or any(not isinstance(row, dict)
                or not integer(row.get('x')) or not integer(row.get('z')) for row in rows):
            raise RuntimeError(f'Biome review {field} requires at most 8 integer x/z positions')


def _biome_plan_chunks(plan):
    chunks = []
    for window in plan['windows']:
        if not isinstance(window, dict) or not all(isinstance(window.get(key), int) for key in ('minX', 'maxX', 'minZ', 'maxZ')):
            raise RuntimeError('Biome review plan has malformed window')
        if window['minX'] > window['maxX'] or window['minZ'] > window['maxZ']:
            raise RuntimeError('Biome review plan window bounds are inverted')
        chunks.extend((x, z) for x in range(window['minX'] >> 4, (window['maxX'] >> 4) + 1)
                      for z in range(window['minZ'] >> 4, (window['maxZ'] >> 4) + 1))
    return chunks


def _motion_clip_captured(clip, root):
    if not isinstance(clip, dict) or clip.get('durationTicks') != 80:
        return False
    frames = clip.get('frames')
    if not isinstance(frames, list) or not 1 <= len(frames) <= 80:
        return False
    try:
        directory = Path(clip['directory']).resolve()
        directory.relative_to(root)
        previous = -1
        for index, frame in enumerate(frames):
            elapsed = frame['elapsedTicks']
            path = (directory / f'frame-{index}.bmp').resolve()
            if (type(elapsed) not in (float, int) or not previous < elapsed < 80
                    or index == 0 and elapsed != 0 or frame['file'] != path.name
                    or path.parent != directory or not path.is_file() or path.stat().st_size < 1024):
                return False
            previous = elapsed
    except (KeyError, TypeError, ValueError, OSError):
        return False
    return True


def _river_player_trials_captured(site, requested, root):
    try:
        for name, start in requested.items():
            trial = site['riverPlayerTrials'][name]
            if (trial['restoredSpectator'] is not True or not _motion_clip_captured(trial['motionClip'], root)
                    or any(trial['start'][k] != start[k] + .5 for k in ('x', 'z'))):
                return False
            for side in ('client', 'server'):
                track = trial[side]
                if len(track) != 81 or not any(r['marked'] and r['inWater'] for r in track):
                    return False
                if not any(r['onGround'] == (name == 'grounded') and r['inWater'] for r in track):
                    return False
                for i, row in enumerate(track):
                    if (row['index'] != i or row['tick'] != track[0]['tick'] + i
                            or row['mode'] != 'survival' or row['flying']):
                        return False
                    if i and any(row['d' + k] != row[k] - track[i-1][k] for k in 'xyz'):
                        return False
                    if row['marked']:
                        c = row['current']
                        expected = .19 * math.sqrt(math.hypot(c['flowX'], c['flowZ']))
                        if not expected > 0 or not math.isclose(c['expectedSpeed'], expected):
                            return False
                    if side == 'client':
                        keys = row['input']
                        if keys['forward'] or keys['left'] or keys['shift'] or keys['jump'] != (name == 'floating'):
                            return False
    except (TypeError, KeyError, ValueError, IndexError):
        return False
    return True


def _biome_visual_review_captured(receipt, target, plan):
    review = receipt.get('biomeVisualReview') if isinstance(receipt, dict) else None
    if not isinstance(review, dict) or review.get('status') != 'captured':
        return False
    if review.get('sourceFingerprint') != plan['source_fingerprint'] or review.get('artifactSha256') != plan['artifact_sha256']:
        return False
    if review.get('captureToolFingerprint') != plan.get('capture_tool_fingerprint'):
        return False
    if review.get('captureToolFingerprint') != capture_tool_fingerprint(ROOT):
        return False
    if review.get('diagnosticJarSha256') != plan.get('diagnostic_jar_sha256'):
        return False
    if review.get('coverageGaps') or not isinstance(review.get('sites'), list) or not review['sites']:
        return False
    data = plan.get('data', {})
    try:
        verify_underground(data, review)
    except ValueError:
        return False
    if 'previewProfile' in data:
        if (review.get('activeBiomeProfile') != data['previewProfile']
                or [(s.get('id'), s.get('x'), s.get('z')) for s in review['sites']]
                != [(s['id'], s['x'], s['z']) for s in data['explicitSites']]):
            return False
    root = target.resolve()
    trials = {s['id']: s['riverPlayerTrials'] for s in plan.get('data', {}).get('explicitSites', [])
              if 'riverPlayerTrials' in s}
    for index, site in enumerate(review['sites']):
        if site.get('status') != 'captured' or site.get('reachedServerTicks', 0) < 100 or site.get('tickEligible') is not True:
            return False
        images = site.get('images')
        if site.get('id') in trials and not _river_player_trials_captured(site, trials.pop(site['id']), root):
            return False
        if data.get('motionClips') and index < 2 and not _motion_clip_captured(site.get('motionClip'), root):
            return False
        if not matches_site_views(site, fixed_camera_poses(data), data.get('playerPhotos') is True):
            return False
        for image in images:
            if 'previewProfile' in data:
                radius = data['panoramaRadius']
                if (image.get('clientChunkRadius') != radius or image.get('targetClientChunkRadius') != radius
                        or type(image.get('effectiveRenderDistance')) is not int or image['effectiveRenderDistance'] < radius
                        or type(image.get('fov')) is not int or image.get('renderWaitMode') != 'full-wait'
                        or image.get('renderDelaySeconds', 0) < 3):
                    return False
            try:
                path = Path(image['path']).resolve()
                path.relative_to(root)
            except (KeyError, OSError, ValueError):
                return False
            if not path.is_file() or path.stat().st_size < 1024:
                return False
    return not trials


def run(args, restart=False):
    if hasattr(args, 'plan'):
        if os.getenv('MC_TEST_PLAN') == '1':
            args.plan = True
        if os.getenv('MC_TEST_OFFLINE_ONLY') == '1':
            args.offline_only = True
        return reuse.run(args, globals(), restart)
    return _launch(args, restart)


def _game_block(args):
    """Also guard callers that construct their own Namespace without the CLI defaults."""
    for flag in ('plan', 'offline_only'):
        if getattr(args, flag, False) or os.getenv('MC_TEST_' + flag.upper()) == '1':
            return flag
    return None


def _require_game(args, *, allow_preflight=False):
    blocked = _game_block(args)
    if blocked and not (allow_preflight and blocked == 'offline_only'):
        raise RuntimeError(f"Game launch blocked by --{blocked.replace('_', '-')}")


def _launch(args, restart=False):
    target = WORK / launch.safe_name(args.name)
    if _game_block(args):
        # Never restore or retire a client's archived inputs for a read-only request.
        return _run_client(args, target, restart)
    result = 'restart-launch-result.json' if restart else 'launch-result.json'
    with finished_client(ROOT, target, result, keep=getattr(args, 'keep_inputs', False),
                         locked=True, restart=restart):
        _run_client(args, target, restart)


def _instance_java_settings(value):
    # Preserve only the known optimization switches from the Prism photo instance.
    # Never forward arbitrary JVM options from a copied instance.cfg.
    flags = ('markernames.enabled', 'sabledistance.enabled', 'sablechunkallocation.enabled',
             'resourcepathallocation.enabled', 'c2meallocation.enabled', 'emfchildren.enabled',
             'shadernames.enabled', 'soundallocation.rayboxes', 'gamealloc.backpack')
    props = [f'{flag}=true' for flag in flags]
    if value == '"-XX:+UseZGC ' + ' '.join('-D' + prop for prop in props) + '"':
        return 'zgc-default', props
    current = props + [f'{flag}=true' for flag in (
        'gamealloc.packed', 'renderallocation.slabChecks', 'renderallocation.villagerKeys',
        'renderallocation.releaseIdle', 'voxycold.enabled')]
    indexed = [*current, 'soundchunkindex.enabled=true']
    rays = [*indexed, 'soundcursor.enabled=true']
    for approved in (current, indexed, rays, [*rays, 'emfempty.enabled=true']):
        if value == '"' + ' '.join((*launch.RPG_SHENANDOAH, *('-D' + p for p in approved))) + '"':
            return 'rpg-shenandoah', approved
    if value == '-XX:+UseZGC -XX:+ZGenerational':
        return 'zgc', []
    if value == '-XX:+UseZGC':
        return 'zgc-default', []
    raise RuntimeError('Unexpected source JVM settings')


def _launch_settings(cfg_path, args, manifest, restart):
    cfg = dict(line.split('=', 1) for line in cfg_path.read_text(encoding='utf-8').splitlines() if '=' in line)
    flags = cfg.get('JvmArgs')
    if manifest.get('td_surface_rivers', {}).get('biome_profile') in PREVIEW_PROFILES and flags:
        # The instance already requests surface rivers. Keep activation fresh-launch only.
        flags = re.sub(r' -Dtd\.rivers\.surface=true"$', '"', flags)
    collector, instance_properties = _instance_java_settings(flags)
    if manifest.get('td_surface_rivers') and not restart:
        instance_properties.extend(('td.rivers.surface=true', 'td.rivers.mode=infinite'))
    if getattr(args, 'verify_terrain_columns', False):
        if not manifest.get('terrain_addon') or restart:
            raise RuntimeError('Column verification requires a fresh --terrain-addon clone')
        instance_properties.append('rpgterrain.verifyColumns=true')
    return cfg, collector, instance_properties


def _process_settings(args, manifest, restart, diagnostic_sha256, cfg, collector,
                      instance_properties, wetland_sites, wetland_baseline, biome_review):
    streams_ablation = manifest.get('streams_ablation', {'enabled': False, 'removed_artifact': None})
    fastnoise_biome_audit = getattr(args, 'fastnoise_biome_audit', False)
    wetland_spatial_audit = getattr(args, 'wetland_spatial_audit', False)
    wetland_terrain_review = getattr(args, 'wetland_terrain_review', False)
    standalone_trace_sites = _generation_trace_sites(getattr(args, 'generation_trace_sites', None))
    trace_only = getattr(args, 'generation_trace_only', False)
    trace_min_y = getattr(args, 'generation_trace_min_y', None)
    return {'timeout_seconds': args.timeout, 'diagnostic_sha256': diagnostic_sha256,
        'collector': collector, 'instance_properties': instance_properties, 'java': str(launch.DEFAULT_JAVA),
        'side': args.side, 'chunk_x': args.chunk_x, 'chunk_z': args.chunk_z, 'prefetch': 8,
        'regions': args.regions, 'shaders_disabled_for_diagnostic': manifest.get('shaders_disabled_for_diagnostic', False),
        'request_telemetry': args.request_telemetry,
        'streams_settle_seconds': args.streams_settle_seconds,
        'settle_seconds': args.settle,
        'phase_timeout_seconds': args.phase_timeout,
        'streams_ground_marine': args.streams_ground_marine,
        'streams_batch_sampling': args.streams_batch_sampling,
        'streams_ground_marine_audit': args.streams_ground_marine_audit,
        'fastnoise_biome_audit': fastnoise_biome_audit,
        'wetland_spatial_audit': wetland_spatial_audit,
        'wetland_terrain_review': wetland_terrain_review,
        'wetland_sites': wetland_sites,
        'wetland_baseline': wetland_baseline,
        'biome_review_plan': None if biome_review is None else str(biome_review['path']),
        'biome_review_plan_sha256': None if biome_review is None else biome_review['sha256'],
        'biome_capture_tool_fingerprint': None if biome_review is None else biome_review['capture_tool_fingerprint'],
        'biome_review_diagnostic_jar_sha256': None if biome_review is None else biome_review['diagnostic_jar_sha256'],
        'restart': restart,
        'streams_ablation': streams_ablation,
        'copied_streams_cache': manifest.get('streams_cache', {'enabled': False}),
        **({'td_surface_rivers': manifest['td_surface_rivers']} if manifest.get('td_surface_rivers') else {}),
        'generation_trace_sites': standalone_trace_sites, 'generation_trace_only': trace_only,
        'generation_trace_min_y': trace_min_y,
        'heap_min_mib':int(cfg['MinMemAlloc']), 'heap_max_mib':int(cfg['MaxMemAlloc'])}


def _runtime(args, target, cfg, collector, instance_properties, restart, wetland_sites, biome_review, jar):
    receipt_name = 'restart-receipt.json' if restart else 'receipt.json'
    progress_name = 'restart-progress.json' if restart else 'progress.json'
    fastnoise_biome_audit = getattr(args, 'fastnoise_biome_audit', False)
    wetland_spatial_audit = getattr(args, 'wetland_spatial_audit', False)
    wetland_terrain_review = getattr(args, 'wetland_terrain_review', False)
    trace_only = getattr(args, 'generation_trace_only', False)
    runtime = argparse.Namespace(width=854, height=480, timeout=args.timeout,
        libraries=launch.DEFAULT_LIBRARIES, assets=launch.DEFAULT_ASSETS, java=launch.DEFAULT_JAVA,
        collector=collector, heap_min_mib=int(cfg['MinMemAlloc']), heap_max_mib=int(cfg['MaxMemAlloc']), property=[
            *instance_properties,
            'td.inference.metrics=true', 'chunkprofile.world=chunk-profile',
            f'chunkprofile.output={target / receipt_name}', f'chunkprofile.side={args.side}',
            f'chunkprofile.progress={target / progress_name}',
            f'chunkprofile.chunkX={args.chunk_x}', f'chunkprofile.chunkZ={args.chunk_z}',
            'chunkprofile.prefetch=8', f'chunkprofile.settleSeconds={args.settle}',
            f'chunkprofile.streamsSettleSeconds={args.streams_settle_seconds}',
            f'chunkprofile.timeoutSeconds={args.phase_timeout}'])
    if fastnoise_biome_audit:
        runtime.property.append('chunkprofile.fastnoiseBiomeAudit=true')
    if wetland_spatial_audit and not restart:
        runtime.property.append('chunkprofile.wetlandSpatialAudit=true')
    if wetland_terrain_review and not restart:
        runtime.property.extend(('chunkprofile.wetlandTerrainReview=true',
                                 'chunkprofile.wetlandTerrainReviewScale=1'))
    if biome_review is not None:
        if biome_review['capture_tool_fingerprint'] != capture_tool_fingerprint(ROOT):
            raise RuntimeError('Biome review tool changed after plan staging')
        biome_review['diagnostic_jar_sha256'] = launch.sha256(jar)
        runtime.property.extend(('chunkprofile.biomeVisualReview=true',
                                 f'chunkprofile.biomeReviewPlan={biome_review["path"]}',
                                 f'chunkprofile.biomeCaptureToolFingerprint={biome_review["capture_tool_fingerprint"]}',
                                 f'chunkprofile.biomeReviewDiagnosticJarSha256={biome_review["diagnostic_jar_sha256"]}'))
        if (biome_review['data'].get('playerPhotos') and not restart
                and biome_review['data'].get('previewProfile') in (3, 4, 5, 6)):
            runtime.property.extend(('td.weather.trace=true', 'td.realism.horizon.trace=true'))
        runtime.width, runtime.height = 1600, 900
        trace_sites = biome_review['data'].get('terrainTraceSites', [])
        if trace_sites:
            if len(trace_sites) > 8 or any(not isinstance(s, dict) or type(s.get('x')) is not int or type(s.get('z')) is not int for s in trace_sites):
                raise RuntimeError('terrainTraceSites requires at most 8 integer x/z positions')
            runtime.property.append('td.wetland.tracePositions=' + ';'.join(f"{s['x']},{s['z']}" for s in trace_sites))
        generation_trace_sites = biome_review['data'].get('generationTraceSites', [])
        if generation_trace_sites:
            if (len(generation_trace_sites) > 8
                    or any(not isinstance(s, dict) or type(s.get('x')) is not int
                           or type(s.get('z')) is not int for s in generation_trace_sites)):
                raise RuntimeError('generationTraceSites requires at most 8 integer x/z positions')
            # The diagnostic trace records stage-local block writes during normal
            # generation.  It does not query the provider before generation, so
            # it preserves the candidate's cache warm-up order.
            runtime.property.append('td.generation.tracePositions='
                                    + ';'.join(f"{s['x']},{s['z']}" for s in generation_trace_sites))
            runtime.property.append('td.wetland.shapeTracePositions='
                                    + ';'.join(f"{s['x']},{s['z']}" for s in generation_trace_sites))
    standalone_trace_sites = _generation_trace_sites(getattr(args, 'generation_trace_sites', None))
    if trace_only:
        runtime.property.append('chunkprofile.generationTraceOnly=true')
    if standalone_trace_sites and biome_review is not None and biome_review['data'].get('generationTraceSites'):
        raise RuntimeError('--generation-trace-sites conflicts with biome review generationTraceSites')
    if standalone_trace_sites:
        positions = ';'.join(f'{x},{z}' for x, z in standalone_trace_sites)
        runtime.property.extend(('td.generation.tracePositions=' + positions,
                                 'td.wetland.shapeTracePositions=' + positions))
    trace_min_y = getattr(args, 'generation_trace_min_y', None)
    if trace_min_y is not None:
        if not standalone_trace_sites and not (biome_review and biome_review['data'].get('generationTraceSites')):
            raise RuntimeError('--generation-trace-min-y requires generation trace sites')
        runtime.property.append(f'td.generation.traceMinY={trace_min_y}')
    if wetland_sites is not None and not restart:
        runtime.property.append(f'chunkprofile.wetlandSites={wetland_sites}')
    if restart:
        runtime.property.extend(('chunkprofile.verifyRestart=true',
                                 f'chunkprofile.priorReceipt={target / "receipt.json"}'))
    if args.request_telemetry:
        runtime.property.append('td.inference.requestTelemetry=true')
    if args.streams_ground_marine is not None:
        runtime.property.append(f'td.streams.groundMarine={args.streams_ground_marine}')
    if args.streams_batch_sampling is not None:
        runtime.property.append(f'td.streams.batchSampling={args.streams_batch_sampling}')
    if args.streams_ground_marine_audit:
        runtime.property.append('td.streams.groundMarineAudit=true')
    if args.regions:
        if not re.fullmatch(r'-?\d+,-?\d+(;-?\d+,-?\d+)*', args.regions):
            raise RuntimeError('Regions must be a semicolon-separated list of chunk X,Z pairs')
        runtime.property.append(f'chunkprofile.regions={args.regions}')
    return runtime


def _run_client(args, target, restart):
    _require_game(args, allow_preflight=not restart)
    manifest = json.loads((target / 'input-manifest.json').read_text(encoding='utf-8'))
    if not manifest['complete'] or (not restart and (target / 'process.json').exists()):
        raise RuntimeError('Run requires a prepared, unrun fixture')
    trace_only = getattr(args, 'generation_trace_only', False)
    if trace_only and any((target / 'saves/chunk-profile' / kind).exists() for kind in ('region', 'entities', 'poi')):
        raise RuntimeError('Generation-stage evidence requires a fixture with no saved chunks before launch')
    wetland_sites, wetland_baseline = _wetland_inputs(args, manifest, restart)
    biome_review = _biome_review_plan(args, manifest, target, restart)
    if args.streams_settle_seconds and not args.request_telemetry:
        raise RuntimeError('--streams-settle-seconds requires --request-telemetry for the native trace')
    if active_java_workload():
        raise RuntimeError('Java is running; inspect before starting the GPU workload')
    if not restart:
        validation_start = time.monotonic()
        reuse.validate_files(target, manifest)
        save(target / 'fixture-validation.json', {
            'seconds': time.monotonic() - validation_start, 'file_count': len(manifest['files']),
            'bytes': sum(info['bytes'] for info in manifest['files'].values())})
    fastnoise_biome_audit = getattr(args, 'fastnoise_biome_audit', False)
    wetland_spatial_audit = getattr(args, 'wetland_spatial_audit', False)
    wetland_terrain_review = getattr(args, 'wetland_terrain_review', False)
    if wetland_terrain_review and restart:
        raise RuntimeError('--wetland-terrain-review is a fresh-world-only final review')
    if wetland_terrain_review and (manifest.get('seed') != -2049264310295890081
                                   or manifest.get('scale') != 1):
        raise RuntimeError('--wetland-terrain-review requires seed -2049264310295890081 and scale 1')
    expected_mods = manifest.get('expected_active_mod_jars', manifest.get('active_mod_jars')) + (1 if restart else 0)
    if len(list((target / 'mods').glob('*.jar'))) != expected_mods:
        raise RuntimeError('Prepared staged mod set changed')
    streams_ablation = manifest.get('streams_ablation', {'enabled': False, 'removed_artifact': None})
    if streams_ablation.get('enabled'):
        removed = streams_ablation.get('removed_artifact') or streams_ablation.get('disabled_artifact')
        if not isinstance(removed, dict) or removed.get('mod_id') != 'streamsreflowing':
            raise RuntimeError('Streams ablation provenance is incomplete')
        if (target / 'mods' / removed.get('source_filename', '')).exists():
            raise RuntimeError('StreamsReflowing artifact unexpectedly present in ablation clone')
        if any('streamsreflowing' in p.name.lower() for p in (target / 'mods').glob('*.jar')):
            raise RuntimeError('Unexpected active StreamsReflowing JAR')
    # Streams writes newly discovered routing plates while generation runs.  The
    # copied manifest proves the starting cache only; a review restart instead
    # verifies the post-generation cache through restart-input-manifest.json.
    if not restart:
        _verify_staged_streams_cache(target, manifest)
    precision = manifest.get('decoder_precision', {'mode': 'fp32', 'decoder_candidate': None,
                                                   'selection': 'legacy-default'})
    if precision.get('mode') == 'fp16':
        candidate = precision.get('decoder_candidate')
        if not isinstance(candidate, dict) or candidate.get('selected_config') != 'inference.decoder_precision=fp16':
            raise RuntimeError('FP16 decoder provenance is incomplete')
        staged = candidate.get('staged_path')
        if staged != 'terrain-diffusion-models/decoder_model_fp16.onnx':
            raise RuntimeError('FP16 decoder staged path is invalid')
        fp16_decoder_identity(target / staged)
    elif precision.get('mode') != 'fp32' or precision.get('decoder_candidate') is not None:
        raise RuntimeError('Decoder precision manifest is invalid')
    process_name = 'restart-process.json' if restart else 'process.json'
    receipt_name = 'restart-receipt.json' if restart else 'receipt.json'
    progress_name = 'restart-progress.json' if restart else 'progress.json'
    result_name = 'restart-launch-result.json' if restart else 'launch-result.json'
    launcher_name = 'restart-launcher.log' if restart else 'launcher.log'
    gpu_name = 'restart-gpu.csv' if restart else 'gpu.csv'
    resources_name = 'restart-resources.csv' if restart else 'resources.csv'
    if restart:
        if (target / process_name).exists():
            raise RuntimeError('Restart requires no prior restart attempt for this fixture')
        prior = json.loads((target / 'process.json').read_text(encoding='utf-8'))
        prior_result = json.loads((target / 'launch-result.json').read_text(encoding='utf-8'))
        prior_receipt = json.loads((target / 'receipt.json').read_text(encoding='utf-8'))
        if prior_result.get('exit_code') or prior_result.get('timed_out') or prior_receipt.get('status') != 'success':
            raise RuntimeError('Restart requires a prior successful profile run')
        if not (fastnoise_biome_audit or biome_review is not None):
            raise RuntimeError('Restart requires --fastnoise-biome-audit or --biome-review-plan')
        if fastnoise_biome_audit and (not prior.get('fastnoise_biome_audit') or not _audit_passed(prior_receipt)):
            raise RuntimeError('Restart requires a prior successful Fast Noise biome audit')
        if biome_review is not None and (not prior.get('biome_review_plan_sha256')
                                        or prior_receipt.get('biomeVisualReview', {}).get('status') != 'captured'):
            raise RuntimeError('Biome visual review restart requires a prior successful capture')
        if biome_review is not None and (not prior_result.get('passed')
                or prior.get('biome_capture_tool_fingerprint') != biome_review['capture_tool_fingerprint']
                or prior_receipt['biomeVisualReview'].get('captureToolFingerprint') != biome_review['capture_tool_fingerprint']):
            raise RuntimeError('Biome capture tools or provenance changed; use a fresh fixture')
        if wetland_spatial_audit != bool(prior.get('wetland_spatial_audit')):
            raise RuntimeError('Restart wetland spatial audit flag must match the prior run')
        if wetland_spatial_audit and not _wetland_spatial_audit_passed(prior_receipt, target):
            raise RuntimeError('Restart requires a prior successful wetland spatial audit')
        if wetland_sites is not None and wetland_sites != prior.get('wetland_sites'):
            raise RuntimeError('Restart wetland sites must match the prior run')
        if (args.side, args.chunk_x, args.chunk_z, args.regions) != (prior['side'], prior['chunk_x'], prior['chunk_z'], prior['regions']):
            raise RuntimeError('Restart target must match the prior audited run')
        _verify_initial_mods(target, manifest, prior['diagnostic_sha256'])
        diagnostic = next(path for path in (target / 'mods').glob('*.jar')
                          if launch.sha256(path) == prior['diagnostic_sha256'])
        requested = _requested_chunks(prior['regions'], prior['side'], prior['chunk_x'], prior['chunk_z'])
        if not _saved_chunk_headers_present(target / 'saves/chunk-profile', requested):
            raise RuntimeError('Restart requires prior generated chunks in the copied saved-world region files')
        if biome_review is not None and not _saved_chunk_headers_present(target / 'saves/chunk-profile',
                                                                          _biome_plan_chunks(biome_review['data'])):
            raise RuntimeError('Biome visual review restart requires its plan windows from the first saved lifecycle')
        # Minecraft rotates latest.log on launch. Retain the first lifecycle's
        # game logs before starting the independent saved-chunk reload process.
        for name in ('latest.log', 'debug.log'):
            source = target / 'logs' / name
            preserved = target / 'logs' / f'pre-restart-{name}'
            if source.is_file() and not preserved.exists():
                shutil.copy2(source, preserved)
        snapshot_path = target / 'restart-input-manifest.json'
        if not snapshot_path.is_file():
            raise RuntimeError('Restart input snapshot is missing from the successful first run')
        snapshot = json.loads(snapshot_path.read_text(encoding='utf-8'))
        _verify_restart_inputs(target, snapshot)
        jar = diagnostic
    else:
        if not getattr(args, '_checks_passed', False):
            _audit_preflight(target, fastnoise_biome_audit, wetland_spatial_audit or wetland_terrain_review or biome_review is not None)
    _require_game(args)
    cfg, collector, instance_properties = _launch_settings(target / 'source-instance.cfg', args, manifest, restart)
    if not restart:
        jar = build()
        shutil.copy2(jar, target / 'mods' / jar.name)
    runtime = _runtime(args, target, cfg, collector, instance_properties, restart, wetland_sites, biome_review, jar)
    _, native_jars, _ = launch.production_libraries(runtime.libraries)
    # The extractor deliberately requires a new directory. Keep the first
    # lifecycle's native files intact when launching the independent reload.
    natives = target / ('restart-natives' if restart else 'natives')
    launch.extract_natives(native_jars, natives)
    command = launch.make_command(runtime, target, natives)
    settings = _process_settings(args, manifest, restart, launch.sha256(jar), cfg, collector,
                                 instance_properties, wetland_sites, wetland_baseline, biome_review)
    settings['runtime'] = reuse.runtime_evidence(launch, command, target)
    (target / 'logs').mkdir(exist_ok=True)
    with (target / 'logs' / launcher_name).open('w', encoding='utf-8') as log:
        _require_game(args)
        process = subprocess.Popen(command, cwd=target, stdout=log, stderr=subprocess.STDOUT, creationflags=FLAGS)
    save(target / process_name, {'pid': process.pid, 'start_epoch': time.time(), **settings})
    print(f'Launched isolated chunk profile PID {process.pid}', flush=True)
    gpu = None
    gpu_stream = (target / gpu_name).open('w', encoding='utf-8')
    try:
        gpu = subprocess.Popen(['nvidia-smi', '--query-gpu=timestamp,utilization.gpu,utilization.memory,memory.used,power.draw',
            '--format=csv,noheader,nounits', '--loop=1'], stdout=gpu_stream, stderr=subprocess.DEVNULL, creationflags=FLAGS)
    except OSError:
        pass
    started = time.monotonic()
    watched = psutil.Process(process.pid)
    resources = (target / resources_name).open('w', encoding='utf-8')
    resources.write('epoch,elapsed,process_cpu_seconds,rss,available_ram\n')
    last_report = -60
    timed_out = False
    request_file = target / 'dump-threads.request'
    observed_request_mtime = request_file.stat().st_mtime_ns if request_file.exists() else None
    thread_dump_requests = []
    fail_fast = not restart and manifest.get('td_surface_rivers', {}).get('independent_biomes')
    registry_error, log_offset, pending = None, 0, b''
    try:
        while process.poll() is None:
            if fail_fast and not (target / progress_name).exists():
                log_offset, pending, registry_error = _registry_stop(target / 'logs' / launcher_name, log_offset, pending)
                if registry_error and not (target / 'saves/chunk-profile/region').exists():
                    print('Stopping blocked test clone:', registry_error, flush=True)
                    process.terminate()
                    process.wait(timeout=30)
                    break
            elapsed = time.monotonic() - started
            if elapsed > args.timeout:
                timed_out = True
                dump = subprocess.run([str(launch.DEFAULT_JAVA.with_name('jcmd.exe')), str(process.pid), 'Thread.print'],
                    capture_output=True, creationflags=FLAGS, timeout=30)
                (target / 'timeout-threads.txt').write_bytes(dump.stdout + dump.stderr)
                process.terminate()
                process.wait(timeout=30)
                break
            try:
                resources.write(f'{time.time()},{elapsed:.3f},{sum(watched.cpu_times()[:2])},{watched.memory_info().rss},{psutil.virtual_memory().available}\n')
                resources.flush()
            except psutil.NoSuchProcess:
                pass
            try:
                request_mtime = request_file.stat().st_mtime_ns if request_file.exists() else None
                if request_mtime is not None and request_mtime != observed_request_mtime:
                    record = requested_thread_dump(target, process.pid, request_mtime)
                    thread_dump_requests.append(record)
                    with (target / 'logs' / 'thread-dump-requests.log').open('a', encoding='utf-8') as log:
                        log.write(json.dumps(record, ensure_ascii=True) + '\n')
                observed_request_mtime = request_mtime
            except OSError as failure:
                thread_dump_requests.append({'error': failure.__class__.__name__, 'operation': 'request_file_watch'})
            if elapsed-last_report >= 60:
                progress = target / progress_name
                info = json.loads(progress.read_text(encoding='utf-8')) if progress.exists() else {'stage':'client_startup'}
                print(json.dumps({'elapsed_s':round(elapsed), 'progress':info}, ensure_ascii=True), flush=True)
                last_report = elapsed
            time.sleep(1)
    finally:
        resources.close()
        if gpu is not None and gpu.poll() is None:
            gpu.terminate()
            gpu.wait(timeout=10)
        gpu_stream.close()
    receipt = target / receipt_name
    value = json.loads(receipt.read_text(encoding='utf-8')) if receipt.exists() else None
    unchanged = all(launch.sha256(Path(manifest['source_world']) / name) == digest for name,digest in manifest['source_world_metadata_sha256'].items())
    result = {'exit_code':process.returncode, 'timed_out':timed_out, 'receipt':value,
              'source_world_metadata_unchanged':unchanged, 'thread_dump_requests':thread_dump_requests,
              **({'registry_load_error': registry_error} if registry_error else {})}
    print(json.dumps({'exit_code':process.returncode,'timed_out':timed_out,'receipt_status':None if value is None else value.get('status'),
                      'source_world_metadata_unchanged':unchanged}), flush=True)
    passed = not (process.returncode or timed_out or value is None or value.get('status') != 'success'
                   or not unchanged or (fastnoise_biome_audit and not _audit_passed(value))
                   or (wetland_spatial_audit and not restart
                       and not _wetland_spatial_audit_passed(value, target))
                   or (wetland_terrain_review and not restart
                       and not _wetland_terrain_review_passed(value, target))
                   or (biome_review is not None and not _biome_visual_review_captured(value, target, biome_review)))
    if biome_review is not None:
        if (source_fingerprint(ROOT) != biome_review['source_fingerprint']
                or manifest['terrain_diffusion_artifact']['sha256'] != biome_review['artifact_sha256']
                or launch.sha256(target / 'mods' / manifest['terrain_diffusion_artifact']['source_filename']) != biome_review['artifact_sha256']
                or launch.sha256(biome_review['path']) != biome_review['sha256']):
            passed = False
            result['biome_visual_review_provenance'] = {'status': 'failed', 'error': 'sources, selected artifact, or staged plan changed'}
    if manifest.get('td_surface_rivers'):
        try:
            result['td_surface_rivers'] = _td_surface_receipt(target, manifest)
        except (RuntimeError, ValueError, OSError, EOFError) as failure:
            result['td_surface_rivers'] = {'error': str(failure)}
            passed = False
    if wetland_spatial_audit and not restart and not process.returncode and not timed_out and value is not None:
        try:
            result['wetland_analysis'] = _wetland_report(value, target, manifest, wetland_sites, wetland_baseline)
        except (RuntimeError, ValueError, OSError) as failure:
            result['wetland_analysis'] = {'status': 'failed', 'error': str(failure)}
            passed = False
    result['passed'] = passed
    save(target / result_name, result)
    if not restart and passed and (fastnoise_biome_audit or biome_review is not None):
        # Freeze only after the first lifecycle has stopped and its receipt has
        # passed. A user change between the two lifecycles is therefore rejected.
        _freeze_restart_inputs(target)
    if not passed:
        raise RuntimeError('Profile run did not pass; inspect retained logs and receipt')


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('action',choices=['prepare','run','restart'])
    p.add_argument('name')
    p.add_argument('--keep-inputs', action='store_true', help='keep the completed fixture runtime files for an active comparison')
    p.add_argument('--archive-trial', action='store_true',
                   help='archive the measured chunks of a newly completed one-shot pre218 run and remove its private world')
    p.add_argument('--world')
    p.add_argument('--no-shaders', action='store_true', help='disable only Iris shaders in the prepared private clone')
    p.add_argument('--keep-structure-templates', action='store_true',
                   help='retain vanilla structure templates by disabling ModernFix dynamic loading only in this clone')
    p.add_argument('--td-jar', help='built Terrain Diffusion NeoForge JAR to use only in this new clone')
    p.add_argument('--terrain-addon', type=Path, help='add a terrain extension or replace the pinned installed rpg-lane only in a fresh pre218 clone')
    p.add_argument('--update-addon', action='store_true', help='refresh only the add-on of a never-launched pre218 clone')
    p.add_argument('--fresh-streams-3', action='store_true',
                        help='start a new pre218 world with the same seed but no old 2.x river markers')
    p.add_argument('--verify-terrain-columns', action='store_true',
                   help='run both terrain column algorithms during an add-on correctness trial')
    p.add_argument('--decoder-fp16', help='reviewed FP16 decoder .onnx used only in this new clone')
    p.add_argument('--decoder-precision', choices=('fp32',),
                   help='force this decoder precision only in a new clone')
    p.add_argument('--request-telemetry', action='store_true',
                   help='opt in to TD request-shape telemetry for this cloned diagnostic run')
    p.add_argument('--fastnoise-biome-audit', action='store_true',
                   help='require the Fast Noise 1.0.13 biome-palette boundary and generated-chunk audit')
    p.add_argument('--wetland-spatial-audit', action='store_true',
                   help='require a fresh 4x256x256 wetland spatial CSV audit; restart verifies the first receipt')
    p.add_argument('--wetland-terrain-review', action='store_true',
                   help='fresh-only bounded final review of three fixed wetland/ruin sites with native screenshots; does not run the spatial CSV census')
    p.add_argument('--biome-review-plan', type=Path,
                   help='schema-1 generic native biome visual-review plan bound to current sources and selected fixture JAR; supports saved-chunk restart captures')
    p.add_argument('--wetland-sites',
                   help='exactly four block-coordinate sites: x,z;x,z;x,z;x,z')
    p.add_argument('--wetland-seed', type=int,
                   help='seed that supplied manually selected wetland sites; must match prepared world')
    p.add_argument('--wetland-baseline', type=Path,
                   help='successful fixture directory to inherit wetland sites and check comparison inputs')
    p.add_argument('--without-streams', action='store_true',
                   help='prepare a clone-only StreamsReflowing removal ablation; source instance is unchanged')
    p.add_argument('--td-surface-rivers', action='store_true',
                   help='prepare a fresh clone with infinite TD rivers; requires --without-streams and --td-jar')
    p.add_argument('--realism-preview', action='store_true',
                   help='prepare a fresh natural overworld on the installed NeoForge 21.1.268 runtime')
    p.add_argument('--independent-companion', type=Path, help='verified standalone structure family JAR')
    p.add_argument('--independent-biomes', action='store_true',
                   help='use the standalone TD pack in a fresh clone without Terralith or its surface pack')
    p.add_argument('--preview-profile', type=int, choices=PREVIEW_PROFILES,
                   help='select profile 1, 3 (compatibility default), 4, 5 or 6 (standalone default) for --realism-preview')
    p.add_argument('--habitat-revision', type=int, choices=(0, 1, 2), default=0,
                   help='opt in to habitat changes in a fresh independent profile 6 preview')
    p.add_argument('--copy-streams-cache', action='store_true',
                   help='copy and hash-verify source world Streams cache into this fresh clone; incompatible with --without-streams')
    p.add_argument('--generation-trace-min-y', type=int, help='bottom Y of the 21-block generation trace window (default 54)')
    p.add_argument('--generation-trace-sites',
                   help='fixture-only normal-generation trace: 1..8 x,z pairs separated by semicolons')
    p.add_argument('--generation-trace-only', action='store_true',
                   help='measure noise and surface stages at every trace site in a fresh world, without benchmarking phase timings')
    p.add_argument('--streams-ground-marine', choices=('true', 'false'),
                   help='clone-launch-only td.streams.groundMarine setting')
    p.add_argument('--streams-batch-sampling', choices=('true', 'false'),
                   help='clone-launch-only td.streams.batchSampling setting')
    p.add_argument('--streams-ground-marine-audit', action='store_true',
                   help='require zero mismatches from the opt-in Streams ground/marine audit; changes workload')
    p.add_argument('--streams-settle-seconds', type=int, default=0,
                   help='require observed TD and native Streams quiescence for this long; requires --request-telemetry')
    p.add_argument('--phase-timeout', type=int, default=900,
                   help='per-phase diagnostic timeout in seconds (30 through 1800; default 900)')
    p.add_argument('--regions', help='ordered chunk origin pairs, e.g. -15,-64;1024,1024')
    p.add_argument('--side',type=int,choices=range(1,17),default=8)
    p.add_argument('--chunk-x',type=int,default=1024)
    p.add_argument('--chunk-z',type=int,default=1024)
    p.add_argument('--settle',type=int,choices=range(0,301),default=45)
    p.add_argument('--timeout',type=int,default=1500)
    for flag, help_text in (('force', 'measure again in a fresh fixture without overwriting retained results'),
                            ('offline-only', 'only validate inputs, prior evidence and offline checks'),
                            ('plan', 'inspect inputs and matching evidence without executing or writing')):
        p.add_argument('--' + flag, action='store_true', help=help_text,
                       default=os.getenv('MC_TEST_' + flag.upper().replace('-', '_')) == '1')
    args=p.parse_args()
    if args.habitat_revision and (not args.independent_biomes or args.preview_profile not in (None, 6)):
        p.error('--habitat-revision requires --independent-biomes and profile 6')
    if bool(args.independent_companion) != args.independent_biomes:
        p.error('--independent-biomes and --independent-companion are used together')
    if args.independent_biomes and (not args.realism_preview or args.preview_profile not in (3, 4, 5, 6, None)):
        p.error('--independent-biomes requires --realism-preview with profile 3, 4, 5 or 6')
    if args.preview_profile is not None and not args.realism_preview:
        p.error('--preview-profile requires --realism-preview')
    if args.realism_preview and (args.action != 'prepare' or not args.td_surface_rivers or not args.world):
        p.error('--realism-preview requires prepare, --world and --td-surface-rivers')
    if args.archive_trial and (args.keep_inputs or args.action == 'restart' or
            (args.action == 'prepare' and not (args.offline_only or args.plan))):
        p.error('--archive-trial is for one-shot runs, not restarts or retained input copies')
    if args.terrain_addon and args.action != 'prepare':
        p.error('--terrain-addon belongs to prepare')
    if args.fresh_streams_3 and args.action != 'prepare':
        p.error('--fresh-streams-3 belongs to prepare')
    if args.td_surface_rivers and (args.action != 'prepare' or not args.without_streams or not args.td_jar
            or args.fresh_streams_3 or args.copy_streams_cache or args.terrain_addon or args.update_addon):
        p.error('--td-surface-rivers requires prepare, --without-streams and a compatible --td-jar without other river or mod changes')
    if args.verify_terrain_columns and args.action != 'run' and not (
            args.action == 'prepare' and (args.offline_only or args.plan)):
        p.error('--verify-terrain-columns belongs to run')
    if args.action != 'prepare' and any((args.world, args.no_shaders, args.td_jar,
                                         args.decoder_fp16, args.decoder_precision, args.without_streams)):
        p.error('world, shaders, TD, decoder and Streams removal options belong to prepare')
    if args.timeout <= 0:
        p.error('--timeout must be positive')
    if args.action == 'prepare' and args.keep_inputs:
        p.error('--keep-inputs belongs to run or restart')
    if args.generation_trace_only and (args.action != 'run' or not args.generation_trace_sites):
        p.error('--generation-trace-only requires run with --generation-trace-sites')
    if args.action != 'run' and args.generation_trace_sites is not None:
        p.error('--generation-trace-sites is only valid with run')
    if args.generation_trace_min_y is not None and (args.action != 'run' or not -2032 <= args.generation_trace_min_y <= 2011):
        p.error('--generation-trace-min-y requires run and a 21-block window within -2032..2031')
    if args.update_addon and args.action != 'prepare':
        p.error('--update-addon is only valid with prepare')
    if args.action != 'prepare' and args.copy_streams_cache:
        p.error('--copy-streams-cache is only valid with prepare')
    if args.action != 'prepare' and args.keep_structure_templates:
        p.error('--keep-structure-templates is only valid with prepare')
    if not 0 <= args.streams_settle_seconds <= 900:
        p.error('--streams-settle-seconds must be from 0 through 900')
    if not 30 <= args.phase_timeout <= 1800:
        p.error('--phase-timeout must be from 30 through 1800')
    if not args.plan:
        WORK.mkdir(parents=True,exist_ok=True)
    with nullcontext() if args.plan else exclusive_lock(ROOT):
        previous_neo = launch.NEO
        try:
            preview = args.realism_preview
            if args.action != 'prepare':
                prepared = WORK / launch.safe_name(args.name) / 'input-manifest.json'
                if prepared.is_file():
                    manifest = reuse.read(prepared)
                    preview = manifest.get('td_surface_rivers', {}).get('biome_profile') in PREVIEW_PROFILES
                    if preview and manifest['versions']['net.neoforged'] != PREVIEW_NEO:
                        raise RuntimeError('Unexpected preview launcher version')
            if preview:
                launch.NEO = PREVIEW_NEO
            if args.action == 'prepare':
                prepare(args)
            else:
                run(args, restart=args.action == 'restart')
        finally:
            launch.NEO = previous_neo


if __name__=='__main__':
    main()
