"""Identify the two Terralith inputs and switch only the fresh diagnostic copy."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import struct
import tomllib
import zipfile

SOURCE = ('Data', 'WorldGenSettings', 'dimensions', 'minecraft:overworld', 'generator', 'biome_source')
PACKS = ('Data', 'DataPacks')
PACK = 'mod/terrain_diffusion_mc:compat/td_independent'
OLD_PACK = 'mod/terrain_diffusion_mc:compat/td_realism'
ZIP = 'config/td-rpg-worldgen/terrain-diffusion-terralith-1.21.1.zip'
OLD_ZIP = 'file/' + Path(ZIP).name
PRESET = 'data/terrain-diffusion-mc/worldgen/world_preset/terrain_diffusion.json'
EXPECTED = dict(type='terrain-diffusion-mc:terrain_diffusion', natural_biomes=True, biome_profile=3, terralith=False)


def validate_preset(doc, profile, habitat_revision):
    generator = doc['dimensions']['minecraft:overworld']['generator']
    biome = generator['biome_source']
    expected = dict(EXPECTED, biome_profile=profile)
    if habitat_revision:
        expected['habitat_revision'] = habitat_revision
    if (generator['settings'] != EXPECTED['type'] or generator['type'] != 'minecraft:noise'
            or profile not in (3, 4, 5, 6) or type(habitat_revision) is not int
            or habitat_revision not in ((0, 1, 2) if profile == 6 else (0,))
            or type(biome.get('habitat_revision', 0)) is not int or biome != expected
            or biome['natural_biomes'] is not True or biome['terralith'] is not False):
        raise ValueError(f'Missing independent TD profile {profile} preset')


def exclusions(source, candidate):
    with zipfile.ZipFile(candidate) as archive:
        # Clones use the requested level.dat revision, including with earlier builds.
        preset = json.loads(archive.read('compat/td_independent/' + PRESET))
        biome = preset['dimensions']['minecraft:overworld']['generator']['biome_source']
        validate_preset(preset, 6, biome.get('habitat_revision', 0))
    jars = [p for p in (source / 'mods').glob('*.jar') if p.name.lower().startswith('terralith_')]
    if len(jars) != 1:
        raise ValueError('Expected one installed Terralith for the independent comparison')
    jar, pack = jars[0], source / ZIP
    with zipfile.ZipFile(jar) as archive:
        meta = tomllib.loads(archive.read('META-INF/neoforge.mods.toml').decode('utf-8'))
        if [m.get('modId') for m in meta['mods']] != ['terralith']:
            raise ValueError('Terralith filename did not match its declared mod ID')
    with zipfile.ZipFile(pack) as archive:
        biome = json.loads(archive.read(PRESET))['dimensions']['minecraft:overworld']['generator']['biome_source']
        if biome.get('terralith') is not True:
            raise ValueError('Unrecognized compatibility pack')
    def identity(path):
        data = path.read_bytes()
        return dict(sha256=hashlib.sha256(data).hexdigest(), bytes=len(data))
    return {'jar': 'mods/' + jar.name, 'removed': {'mods/' + jar.name: identity(jar), ZIP: identity(pack)}}


def read_packs(raw, fields, key):
    # Work with raw modified UTF-8 strings. Preserve every unrelated entry byte-for-byte.
    kind, pos, end, _ = fields[PACKS + (key,)]
    if kind != 9 or raw[pos] != 8:
        raise ValueError('Expected a list of enabled/disabled data pack IDs')
    count, = struct.unpack_from('>I', raw, pos + 1)
    pos += 5
    result = []
    for _ in range(count):
        size, = struct.unpack_from('>H', raw, pos)
        pos += 2
        result.append(raw[pos:pos + size])
        pos += size
        if pos > end:
            raise ValueError('Truncated data pack ID')
    if pos != end:
        raise ValueError('Invalid data pack list')
    return result


def level_edits(raw, fields):
    kind, start, end, old = fields[SOURCE + ('terralith',)]
    if kind != 1 or old != 1:
        raise ValueError('Independent comparison needs a Terralith source world')
    edits = [(start, end, bytes([0]))]
    for key in ('Enabled', 'Disabled'):
        items = read_packs(raw, fields, key)
        if key == 'Enabled' and items.count(OLD_ZIP.encode()) != 1:
            raise ValueError('Expected the installed TD Terralith pack in the source world')
        items = [i for i in items if i not in (OLD_PACK.encode(), OLD_ZIP.encode(), PACK.encode())]
        if key == 'Enabled':
            items.append(PACK.encode())
        _, start, end, _ = fields[PACKS + (key,)]
        edits.append((start, end, struct.pack('>BI', 8, len(items)) +
                      b''.join(struct.pack('>H', len(i)) + i for i in items)))
    return edits


def verify_habitat(fields, profile, revision):
    """The optional field is an integer in the saved Overworld biome source."""
    tag = fields.get(SOURCE + ('habitat_revision',))
    if (type(revision) is not int or revision not in ((0, 1, 2) if profile == 6 else (0,))
            or (tag is not None and tag[0] != 3) or (tag[-1] if tag is not None else 0) != revision
            or (revision and fields.get(SOURCE + ('ecology_showcase',), ('',))[-1] != '')):
        raise ValueError('Wrong saved biome source for this habitat_revision, profile or showcase')


def verify_level(raw, fields, profile=3, habitat_revision=0):
    verify_habitat(fields, profile, habitat_revision)
    enabled = read_packs(raw, fields, 'Enabled')
    disabled = read_packs(raw, fields, 'Disabled')
    if (enabled.count(PACK.encode()) != 1 or PACK.encode() in disabled
            or any(b'terralith' in i.lower() or i == OLD_PACK.encode() for i in enabled)
            or fields.get(SOURCE + ('type',), (None,))[-1] != EXPECTED['type']
            or fields.get(SOURCE + ('biome_profile',), (None,))[-1] != profile or profile not in (3, 4, 5, 6)
            or fields.get(SOURCE + ('natural_biomes',), (None,))[-1] != 1
            or fields.get(SOURCE + ('terralith',), (0,))[-1] != 0):
        raise ValueError('Independent pack or saved biome source did not survive the launch')
    result = dict(enabled_pack=PACK, terralith=False, natural_biomes=True, biome_profile=profile)
    if habitat_revision:
        result['habitat_revision'] = habitat_revision
    return result


def verify_exclusions(target, manifest):
    setup = manifest['td_surface_rivers']
    info = setup['independent_biomes']
    jar, removed = info['jar'], info['removed']
    if (setup.get('biome_profile') not in (3, 4, 5, 6) or Path(jar).parent != Path('mods')
            or not Path(jar).name.lower().startswith('terralith_') or not jar.lower().endswith('.jar')
            or set(removed) != {jar, ZIP} or manifest['source_files'].get(jar) != removed[jar]
            or any(k in manifest['files'] or os.path.lexists(target / k) for k in removed)
            or any(p.name.lower().startswith('terralith_') for p in (target / 'mods').glob('*.jar'))):
        raise ValueError('Unexpected Terralith exclusion or staged copy')
    return jar
