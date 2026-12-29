"""Extract matching saved FULL chunks from two closed independent probes.

Dense arrays use x + size*z. Sparse arrays contain column, absolute Y, palette index
triples. snowBlocks adds a fourth value for the layer count. Water touching the
bed uses one surface entry. Detached waterBlocks retain each occupied voxel.
cliffBlocks adds a fourth value for a bottom slab and includes air gaps.
No inference, game startup or world writes.
"""
import argparse
import gzip
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.build_evidence import read_validation, sha256, source_fingerprint
from tools.chunk_profile.independent import validate_preset, verify_habitat
from tools.ecology.compare_saved_vegetation import is_ground_plant
from tools.realism.compare.profiles import BIOME, GEN
from tools.realism.evidence.scan import WET, terrain
from tools.realism.preview.block_view import check_pair, cliff_layers
from tools.realism.preview.blocks import (INVISIBLE, SavedWorld, nbt_fields, read_chunk,
                                          require, tops)
from tools.river_planner.surface.realism_receipt import PROBE_PRESET as PRESET, probe_preset, validate

DEFAULT_PAIR = (5, 6)
SITES = {'peaks': [-4757, -1982], 'coast': [-6824, 11720],
         'winter': [-7448, -2680], 'basin': [1624, 168]}
WATER_SITES = {'lake': [1558, 104, -148], 'river': [1956, 75, 0]}
ICE = {'minecraft:ice', 'minecraft:frosted_ice'}
PLANTS = {'minecraft:' + key for key in (
    'azalea', 'flowering_azalea', 'moss_carpet', 'vine', 'lily_pad', 'cactus',
    'pink_petals', 'bamboo', 'bamboo_sapling', 'mangrove_propagule', 'spore_blossom',
    'kelp', 'kelp_plant', 'seagrass', 'tall_seagrass', 'cocoa')}


def _check_sites(data):
    expected = {((x >> 4) + dx, (z >> 4) + dz) for x, z in SITES.values()
                for dx in (-1, 0, 1) for dz in (-1, 0, 1)}
    require(data['geologyPoints'] == list(SITES.values())
            and expected <= {tuple(p) for p in data['geologySites']},
            '네 지점 모두 중심과 주변 3×3청크의 조사 기록이 필요합니다.')


def _check_mods(run, manifest):
    folder = run / 'mods'
    require(folder.is_dir(), '시험 월드의 mods 폴더가 없습니다.')
    # --with-mod is optional. Even a run with no additional mods has this directory.
    actual = {p.name: sha256(p) for p in folder.glob('*.jar')}
    expected = {key[5:]: value for key, value in manifest['sha256'].items() if key.startswith('mods/')}
    # A later survey can archive the server inputs before the player opens
    # this comparison. Verify the stored bytes without restoring a runnable copy.
    if expected.keys() - actual.keys() and (run / 'archived-model-inputs.json').exists():
        from tools.probe_storage import GUARD, RUNTIME_ARCHIVE_SCHEMA
        from tools.runtime_inputs import confirm, object_path
        archive = json.loads((run / GUARD).read_bytes())
        require(archive.get('schema') == RUNTIME_ARCHIVE_SCHEMA and archive.get('kind') == 'probe-input-archive'
                and archive.get('fixture') == run.relative_to(ROOT).as_posix(), '다른 시험 월드의 보관 기록입니다.')
        for row in archive['runtime_inputs']:
            path = row['path']
            if not path.startswith('mods/') or not path.endswith('.jar'):
                continue
            name = path[5:]
            require(name not in actual and expected.get(name) == row['sha256'], '보관한 모드 목록이 다릅니다.')
            confirm(object_path(ROOT, row), row)
            actual[name] = row['sha256']
    require(expected.keys() == set(manifest['mods']) and actual == expected,
            '시험 당시의 모드와 현재 파일이 다릅니다.')


def _probe(run, profile, fingerprint, revision=0):
    world = run / 'world'
    manifest = json.loads((run / 'input-manifest.json').read_bytes())
    recorded = manifest.pop('habitatRevision', 0)
    require(type(recorded) is int and recorded == revision
            and manifest.pop('naturalProfile') == profile and manifest['generateStructures'] is True
            and manifest['cacheMode'] == 'fresh river cache; fresh chunks',
            f'설정 {profile}의 새 월드 기록이 필요합니다.')
    preset = probe_preset(run, profile, manifest['scale'])
    validate_preset(preset, profile, revision)
    require(manifest['sha256'].pop(PRESET) == sha256(run / PRESET), '월드 설정 파일이 바뀌었습니다.')
    biome = preset['dimensions']['minecraft:overworld']['generator']['biome_source']
    del biome['biome_profile']
    biome.pop('habitat_revision', None)
    _check_mods(run, manifest)
    phases, evidence = [], {}
    for prefix, phase in (('fresh-', 'fresh'), ('', 'restart')):
        check = read_validation(run / (prefix + 'validation-evidence.json'), fingerprint, ROOT)
        stamp = check['result']
        log = (run / (prefix + 'launcher-output.txt')).read_text(encoding='utf-8', errors='replace')
        require('All chunks are saved' in log and 'AccessDeniedException' not in log,
                f'{phase} 저장 완료 기록을 확인할 수 없습니다.')
        receipt = world / ('surface-' + phase + '.json')
        require(receipt.resolve() == (run / stamp['receipt']).resolve(), '검사한 월드 경로가 다릅니다.')
        data = json.loads(receipt.read_bytes())
        validate(data)
        _check_sites(data)
        actual = data.get('habitatRevision', 0)
        require(data['success'] is True and data['phase'] == phase and data['naturalProfile'] == profile
                and type(actual) is int and actual == revision
                and data['seed'] == manifest['seed'] and data['scale'] == manifest['scale']
                and data['structures'] and data['independentPalette'], '시드 또는 월드 설정이 다릅니다.')
        command = [part for part in stamp['command'] if not part.startswith('-PtdSurfaceDir=')]
        if revision or 'habitatRevision' in data:
            require(stamp.get('diagnosticInputsSha256') and f'-PtdSurfaceAudit={phase}' in command
                    and [Path(arg.split('=', 1)[1]).resolve() for arg in stamp['command']
                         if arg.startswith('-PtdSurfaceDir=')] == [run], '진단 파일이나 서버 실행 기록이 다릅니다.')
        phases.append((command, data['order'], data['tileSize'], data['independentPalette'],
                       data.get('biomeSource'), stamp.get('diagnosticInputsSha256')))
        evidence[phase] = check['sha256']
    # The server holds an exclusive lock while writing. Recheck this and the hashes after extraction.
    (world / 'session.lock').read_bytes()
    level = nbt_fields(gzip.decompress((world / 'level.dat').read_bytes()))
    settings = nbt_fields(gzip.decompress((world / 'data/terrain_diffusion_world_settings.dat').read_bytes()))
    verify_habitat(level, profile, revision)
    require(level[GEN + ('seed',)][-1] == manifest['seed'] and settings['data', 'scale'][-1] == manifest['scale']
            and level[GEN + ('dimensions', 'minecraft:overworld', 'type')][-1]
            == preset['dimensions']['minecraft:overworld']['type']
            and level[BIOME + ('biome_profile',)][-1] == profile
            and not level.get(BIOME + ('ecology_showcase',), ('',))[-1]
            and level[BIOME + ('natural_biomes',)][-1] == 1
            and not level.get(BIOME + ('terralith',), (0,))[-1], '저장된 월드 설정이 다릅니다.')
    loaded = {v[-1]: level[k[:-1] + ('ModVersion',)][-1] for k, v in level.items()
              if k[:2] == ('fml', 'LoadingModList') and k[-1] == 'ModId'}
    require({'minecraft', 'terrain_diffusion_mc', 'neoforge'} <= loaded.keys(), '실제 모드 버전이 없습니다.')
    saved = {k: v[-1] for k, v in level.items() if k[:2] in
             (GEN, ('Data', 'Version'), ('Data', 'DataPacks'))
             and k not in (BIOME + ('biome_profile',), BIOME + ('habitat_revision',))}
    evidence.update(run=run.name, levelSha256=sha256(world / 'level.dat'),
                    manifestSha256=stamp['inputManifestSha256'], riverVersion=data['version'])
    return (manifest, preset, phases, loaded, saved, settings), evidence


def _square(readers, x, z):
    """Expand both saves together. A missing or incomplete ring contributes no blocks."""
    cx, cz = x // 16, z // 16
    chunks = [{}, {}]
    for radius in range(5):
        ring = [{}, {}]
        for dz in range(-radius, radius + 1):
            for dx in range(-radius, radius + 1):
                if max(abs(dx), abs(dz)) != radius:
                    continue
                col, row = cx + dx, cz + dz
                for reader, group in zip(readers, ring, strict=True):
                    try:
                        group[col, row] = read_chunk(reader, col, row)
                    except ValueError:
                        # Only a genuinely missing or unfinished chunk ends coverage.
                        # A malformed FULL chunk or a coordinate mismatch is an error.
                        reader._chunk(col, row)
                        if (col, row) in reader.missing_chunks or (col, row) in reader.non_full_chunks:
                            return radius - 1, chunks
                        raise
        for group, added in zip(chunks, ring, strict=True):
            group.update(added)
    return radius, chunks


def _kind(name):
    if name.endswith('_leaves'):
        return 'leaves'
    if name.endswith(('_log', '_wood')) or name == 'minecraft:mangrove_roots':
        return 'logs'
    if name in PLANTS or is_ground_plant(name) or name.endswith('_sapling'):
        return 'plants'
    return None


def _water_bed(chunk, col, y, name, result, index, palette):
    # A saved fluid can overhang air, leaves or plants. A gap ends that run,
    # but only a terrain block can be the ground for this column.
    run = []
    while True:
        if name in WET or name in ICE:
            run.append((y, name if name in ICE else 'minecraft:water'))
        elif terrain(name):
            if run:
                top, cap = run[0]
                result['water'].extend((index, top, palette.setdefault(cap, len(palette))))
            return y, name
        elif run:
            for height, block in run:
                result['waterBlocks'].extend((index, height, palette.setdefault(block, len(palette))))
            run.clear()
        y -= 1
        require(y >= chunk.min_y, '저장 범위에서 물 아래의 바닥을 찾을 수 없습니다.')
        name = chunk.block(col & 15, y, col >> 4)


def _extract(chunks, x0, z0, size, palette):
    result = {key: [0] * size**2 for key in
              ('ground', 'material', 'top', 'visible', 'groundSnow', 'snow', 'half', 'canopy', 'trunk')}
    result.update(leaves=[], logs=[], plants=[], water=[], waterBlocks=[], snowBlocks=[])
    for (cx, cz), chunk in sorted(chunks.items()):
        columns = tops(chunk)
        require(len(columns) == 256, f'지표를 찾을 수 없는 청크 {cx}, {cz}')
        start = cx * 16 - x0 + size * (cz * 16 - z0)
        indices = [start + (c & 15) + (c >> 4) * size for c in range(256)]
        for col, (y, name) in columns.items():
            index = indices[col]
            if name in WET or name in ICE:
                y, name = _water_bed(chunk, col, y, name, result, index, palette)
            result['ground'][index] = result['top'][index] = y
            result['material'][index] = result['visible'][index] = palette.setdefault(name, len(palette))
            section = chunk.sections[y >> 4]
            result['half'][index] = section.half[section.block_values[(y & 15) * 256 + col]]
        bottom = min(result['ground'][i] for i in indices)
        for sy, section in sorted(chunk.sections.items()):
            base = sy * 16
            if base + 15 <= bottom or all(n in INVISIBLE for n in section.blocks):
                continue
            kinds = [_kind(n) for n in section.blocks]
            values = section.block_values
            for col, index in enumerate(indices):
                ground = result['ground'][index]
                for dy in range(max(0, ground + 1 - base), 16):
                    slot = values[dy * 256 + col]
                    name = section.blocks[slot]
                    if name in INVISIBLE:
                        continue
                    y = base + dy
                    material = palette.setdefault(name, len(palette))
                    result['top'][index], result['visible'][index] = y, material
                    snow = result['snow'][index] = section.snow[slot]
                    if snow:
                        result['snowBlocks'].extend((index, y, material, snow))
                        if y == ground + 1:
                            result['groundSnow'][index] = snow
                    kind = kinds[slot]
                    if kind:
                        result[kind].extend((index, y, material))
                        if kind != 'plants':
                            result['canopy' if kind == 'leaves' else 'trunk'][index] = 1
    # Wait for all neighbouring heights, including those across chunk seams.
    # Do not extrapolate a material below the lowest in-bounds neighbour.
    cliff = result['cliffBlocks'] = []
    for i, y in cliff_layers(result['ground'], result['half'], size):
        x, z = x0 + i % size, z0 + i // size
        section = chunks[x >> 4, z >> 4].sections.get(y >> 4)
        if section is None:
            name, half = 'minecraft:air', 0
        else:
            slot = section.block_values[(y & 15) * 256 + (z & 15) * 16 + (x & 15)]
            name, half = section.blocks[slot], section.half[slot]
        cliff.extend((i, y, palette.setdefault(name, len(palette)), half))
    return result


def collect(before: Path, after: Path) -> dict:
    runs = [Path(before).resolve(), Path(after).resolve()]
    fingerprint = source_fingerprint(ROOT)
    manifests = [json.loads((run / 'input-manifest.json').read_bytes()) for run in runs]
    profiles = [m['naturalProfile'] for m in manifests]
    revisions = [m.get('habitatRevision', 0) for m in manifests]
    check_pair(profiles, revisions)
    checks = [_probe(run, profiles[i], fingerprint, revisions[i]) for i, run in enumerate(runs)]
    require(checks[0][0] == checks[1][0], '두 월드의 모드·버전·모델·설정·생성 순서가 다릅니다.')
    manifest = checks[0][0][0]
    readers = [SavedWorld(run / 'world') for run in runs]
    palette, sites = {}, {}
    locations = SITES.copy()
    if profiles[1] == 6:
        # Only offer close-ups explicitly sampled in both runs at both phases.
        for key, point in WATER_SITES.items():
            if all(any(row['xyz'] == point for row in
                       json.loads((run / 'world' / f'surface-{phase}.json').read_bytes()).get('witnessFinal', []))
                   for run in runs for phase in ('fresh', 'restart')):
                locations[key] = [point[0], point[2]]
    for key, (x, z) in locations.items():
        radius, chunks = _square(readers, x, z)
        require(radius >= 1, f'{key}의 공통 생성 범위가 3×3청크보다 작습니다.')
        size = (2 * radius + 1) * 16
        x0, z0 = (x // 16 - radius) * 16, (z // 16 - radius) * 16
        old, new = (_extract(group, x0, z0, size, palette) for group in chunks)
        sites[key] = dict(x=x, z=z, x0=x0, z0=z0, size=size, old=old, new=new)
    inputs = {}
    for i, run in enumerate(runs):
        require(readers[i].stable() and _probe(run, profiles[i], fingerprint, revisions[i]) == checks[i],
                f'추출하는 동안 월드가 바뀌었습니다. {run.name}')
        inputs['old' if i == 0 else 'new'] = dict(checks[i][1], regions=readers[i].hashes)
    return dict(schema=1, profiles=profiles, seed=str(manifest['seed']), scale=manifest['scale'],
                **({'habitatRevisions': revisions} if profiles == [6, 6] else {}),
                size=min(site['size'] for site in sites.values()), sites=sites, palette=list(palette),
                inputs=inputs, sourceFingerprint=fingerprint, mods=manifest['mods'],
                loadedVersions=checks[0][0][3])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    result = collect(args.before, args.after)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open('x', encoding='utf-8') as out:
        json.dump(result, out, separators=(',', ':'))
    for key, site in result['sites'].items():
        print(key, site['size'], [len(site[k]['plants']) // 3 for k in ('old', 'new')])
