"""Check a closed seed-0 flow.json or ice.json pair, revisions 0 then 1.

python -X utf8 -B tools/realism/evidence/habitat_water.py BASE TRIAL -o water.json

Only the four surveyed chunks have phase samples. The 5x5 iceberg windows
describe saved paths within their boundaries, including untimed neighbours.
"""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import struct
import sys

import numpy as np

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.realism.atlas.evidence import check_pair, read_run, stable
from tools.realism.biome_census import SavedWorld, nbt_fields, read_chunk, require, source_fingerprint, tops

PLANS = {name: json.loads((ROOT / f'tools/realism/fixtures/habitat/{name}.json').read_bytes())
         for name in ('flow', 'ice')}
SOURCE = 'Block{minecraft:water}[level=0]'
ICE = 'Block{minecraft:ice}'
SEA = 62
# Fixed, ticked caps with matching pre-cover evidence. Do not compare surrounding ore veins.
SHORE = {
    'flow': {(166549, 60, 79376): ('gravel', 'ANDESITE'),
             (166560, 60, 79376): ('gravel', 'ANDESITE'),
             (166547, 61, 79388): ('gravel', 'STONE'),
             (166568, 62, 79398): ('gravel', 'SAND'),
             (166573, 61, 79388): ('gravel', 'KEEP')},
    'ice': {(166580, 59, 79361): ('gravel', 'ANDESITE'),
            (166494, 61, 79294): ('sand', 'GRAVEL')},
}


def shore_samples(first, reader, mode, revision):
    """Match the fresh mineral writer to the restarted save, including the water above it."""
    expected = SHORE[mode]
    seen = {}
    for event in first['habitatTrace']:
        pos = x, y, z = event['x'], event['y'], event['z']
        if (pos not in expected or event['stage'] != 'soil.compare'
                or not event['detail'].startswith('shelf ')):
            continue
        fields = dict(pair.split('=', 1) for pair in event['detail'].split()[1:])
        before, choice = expected[pos]
        cap = 'minecraft:' + (before if choice == 'KEEP' else choice.lower())
        require(pos not in seen and fields.get('depth') == str(SEA-y)
                and fields.get('before') == 'minecraft:' + before and fields.get('chosen') == choice
                and fields.get('after') == cap, f'연안 재료 처리 기록이 다릅니다. {pos} {fields}')
        seen[pos] = fields
        column = [cap] + ['minecraft:water'] * (SEA-y) + ['minecraft:air']
        if revision:
            if y == SEA:
                column[-1] = 'minecraft:snow'
            else:
                column[-2] = 'minecraft:ice'
        for h, block in enumerate(column, y):
            state = reader.state(x, h, z)
            require(state and state[0] == block and
                    (block != 'minecraft:water' or reader.fluid_level(x, h, z) == '0'),
                    f'저장한 연안 바닥 또는 덮개가 다릅니다. {x}, {h}, {z}')
    require(seen.keys() == expected.keys(), f'연안 재료 처리 기록이 빠졌습니다. {expected.keys()-seen.keys()}')
    return {str(pos): fields for pos, fields in seen.items()}


def markers(raw):
    """Read the exact packed velocities, heights and local column IDs from the chunk."""
    field = nbt_fields(raw).get(('terrain_diffusion_surface_currents',))
    require(field and field[0] == 12, '저장한 물살 배열이 없습니다.')
    _, start, end, _ = field
    size, = struct.unpack_from('>i', raw, start)
    require(0 < size <= 256 and end - start == 4 + 8 * size, '물살 배열 길이가 다릅니다.')
    rows = {}
    for index, vz, vx, y, bed in struct.iter_unpack('>Hbbhh', raw[start+4:end]):
        require(index < 256 and index not in rows and (vx or vz) and SEA-2 <= bed < y == SEA,
                f'물살 열 번호 또는 깊이가 잘못됐습니다. {index}')
        rows[index] = (bed, y, vx, vz)
    return rows


def saved_flow(reader, sites, revision):
    columns = {}
    depths = Counter()
    for cx, cz in sorted(sites):
        chunk = read_chunk(reader, cx, cz)
        entries = markers(next(iter(chunk.sections.values())).raw)
        columns[cx, cz] = entries
        for i, (bed, y, _, _) in entries.items():
            x, z = 16*cx+i%16, 16*cz+i//16
            depths[y-bed] += 1
            for h in range(bed+1, y+1):
                require(chunk.block(i%16, h, i//16) == 'minecraft:water' and reader.fluid_level(x, h, z) == '0',
                        f'물살 구간의 수원이 바뀌었습니다. {x}, {h}, {z}')
    require(depths == {1: 338, 2: 96}, f'434열 물살의 수심이 다릅니다. {depths}')
    still = Counter()
    for x, y, z in PLANS['flow']['watch']:
        tagged = x % 16 + 16*(z % 16) in columns[x >> 4, z >> 4]
        require(tagged == ([x, z] in PLANS['flow']['sites']), f'물살 대조 지점이 다릅니다. {x}, {z}')
        if not tagged:
            block = reader.state(x, y, z)
            require(block and (block[0] == 'minecraft:ice' if revision else
                    block[0] == 'minecraft:water' and reader.fluid_level(x, y, z) == '0'),
                    f'물살 옆 수원 대조가 다릅니다. {x}, {y}, {z}')
            still[block[0]] += 1
    require(sum(still.values()) == 2, '물살 옆 대조 수원이 두 곳 필요합니다.')
    return columns, depths, still


def current_samples(rows, columns):
    counts = Counter()
    expected = {(phase, cx, cz) for phase in ('initial', 'tick100') for cx, cz in columns}
    for row in rows:
        phase, cx, cz = key = row['phase'], row['cx'], row['cz']
        require(key in expected, f'중복 또는 잘못된 물살 측정입니다. {key}')
        expected.remove(key)
        ids = sorted(columns[cx, cz])
        require(row['moving'] == row['water'] == ids and row['ice'] == [],
                f'물살 번호, 물 또는 얼음이 다릅니다. {key}')
        counts[phase] += len(ids)
    require(not expected, f'물살 측정이 빠졌습니다. {expected}')
    return counts


def samples(row, mode, revision):
    plan = PLANS[mode]
    trace = row['habitatTrace']
    require(row['habitatWatch'] == plan['watch'] and row['habitatDropped'] == 0
            and all(r['seq'] == i for i, r in enumerate(trace, 1)), '감시 위치가 다르거나 기록이 빠졌습니다.')
    expected = {(stage, x, y, z) for stage in ('sample.initial', 'sample.tick100') for x, y, z in plan['watch']}
    for event in trace:
        if not event['stage'].startswith('sample.'):
            continue
        key = event['stage'], event['x'], event['y'], event['z']
        require(key in expected, f'중복 또는 잘못된 감시 지점입니다. {key}')
        expected.remove(key)
        blocks, separator, _ = event['detail'].partition('] topY=')
        cells = blocks.removeprefix('y-2..y+3=[').split(', ')
        require(blocks.startswith('y-2..y+3=[') and separator and len(cells) == 6, f'감시 범위가 다릅니다. {key}')
        _, x, y, z = key
        if mode == 'ice' and [x, y, z] in plan['watch'][:2]:
            ok = cells[2] == 'Block{minecraft:sand}' and cells[3] == (
                'Block{minecraft:snow}[layers=1]' if revision else 'Block{minecraft:air}')
        else:
            frozen = revision and (mode == 'ice' or [x, z] not in plan['sites'])
            ok = cells[2] == (ICE if frozen else SOURCE) and (mode != 'ice' or cells[1] == SOURCE)
        require(ok, f'감시 지점의 블록이 다릅니다. {key} {cells[1:4]}')
    require(not expected, f'감시 지점이 빠졌습니다. {expected}')


def reachable(mask, starts, axes=(0, 1, 2)):
    active = starts & mask
    while True:
        old = active.copy()
        for axis in axes:
            # Share faces only. Never wrap an outside edge back into the saved window.
            dst, src = np.moveaxis(active, axis, 0), np.moveaxis(old, axis, 0)
            dst[1:] |= src[:-1]
            dst[:-1] |= src[1:]
        active &= mask
        if np.array_equal(old, active):
            return active


def paths(blocks):
    """Water directly under a sea-reaching iceberg, with exits to unobstructed Y61 water."""
    ice = blocks >= 2
    exposed = ice.copy()
    exposed[:SEA] = False
    mass = reachable(ice, exposed)
    require(not mass[0].any() and not mass[-1].any(), '빙산이 검사 높이 밖까지 이어집니다.')
    wet = blocks[:SEA] == 1
    under = mass[1:SEA+1] & wet
    gate = wet.copy()
    gate[:-1] = False
    gate[-1] &= ~mass.any(axis=0)
    same_level = np.logical_and.accumulate(wet[::-1], axis=0)[::-1] & gate[-1]
    return Counter(under=int(under.sum()), exits=int((under & reachable(wet, gate)).sum()),
                   lateral=int((under & reachable(wet, same_level, (1, 2))).sum()))


def ice_window(reader, center, revision):
    cx, cz = center
    beach = {}
    blocks = np.zeros((112, 80, 80), np.uint8)
    for dz in range(5):
        for dx in range(5):
            chunk = read_chunk(reader, cx-2+dx, cz-2+dz)
            for sy, sec in chunk.sections.items():
                palette = np.asarray([{'minecraft:water': 1, 'minecraft:packed_ice': 2,
                                       'minecraft:blue_ice': 3}.get(k, 0) for k in sec.blocks], np.uint8)
                if not 0 <= sy < 7:
                    require(not (palette >= 2).any(), '검사 높이 밖에 빙산 얼음이 있습니다.')
                elif palette.any():
                    blocks[16*sy:16*sy+16, 16*dz:16*dz+16, 16*dx:16*dx+16] = (
                        palette[np.asarray(sec.block_values)].reshape(16, 16, 16))
            if dx == dz == 2:
                for i, (y, block) in tops(chunk).items():
                    x, z = i % 16, i // 16
                    if block in ('minecraft:sand', 'minecraft:gravel') and chunk.biome(x, y, z) == 'minecraft:snowy_beach':
                        beach[i] = y, block
                        require(chunk.block(x, y+1, z) == ('minecraft:snow' if revision else 'minecraft:air'),
                                f'눈 해변의 덮개가 다릅니다. {center} {i}')
    return blocks, beach


def ice_pair(readers, sites):
    stats, supports = Counter(), Counter()
    for revision, reader in enumerate(readers):
        for x, y, z in PLANS['ice']['watch'][2:]:
            surface, below = reader.state(x, y, z), reader.state(x, y-1, z)
            require(surface and below and surface[0] == ('minecraft:ice' if revision else 'minecraft:water')
                    and below[0] == 'minecraft:water', f'대조 수면과 그 아래 물이 다릅니다. {x}, {y}, {z}')
    for center in sorted(sites):
        base, beach = ice_window(readers[0], center, 0)
        trial, after = ice_window(readers[1], center, 1)
        require(beach == after, f'눈 해변의 모래나 자갈이 바뀌었습니다. {center}')
        supports.update(block for _, block in beach.values())
        # Identical wet voxels below sea level and ice masses imply identical paths, cell by cell.
        require(np.array_equal(base[:SEA], trial[:SEA])
                and np.array_equal(np.maximum(base[SEA:], 1), np.maximum(trial[SEA:], 1)),
                f'빙산이나 수면 아래 물길이 바뀌었습니다. {center}')
        stats.update(paths(base))
    require(supports == {'minecraft:sand': 242, 'minecraft:gravel': 6} and stats['exits'] > 0,
            '지정된 해변 또는 빙산 밑의 물길을 확인할 수 없습니다.')
    return dict(snowSupports=supports, savedPaths=stats)


def analyze(paths):
    fingerprint = source_fingerprint(ROOT)
    runs = [read_run(path.resolve(), 6, fingerprint, revision) for revision, path in enumerate(paths)]
    check_pair(*runs)
    before, after = runs
    require(before.info['seed'] == '0' and before.info['scale'] == 1 and
            before.info['fresh']['diagnosticInputsSha256'] == after.info['fresh']['diagnosticInputsSha256'],
            '시드 0, 배율 1, 같은 진단 도구가 필요합니다.')
    mode = next((k for k, p in PLANS.items() if p['watch'] == before.row.get('habitatWatch')), None)
    require(mode, 'flow.json 또는 ice.json 감시 지점이 필요합니다.')
    sites = {(x >> 4, z >> 4) for x, z in PLANS[mode]['sites']}
    require(before.ticked == after.ticked == sites, '직접 검사한 청크가 다릅니다.')
    readers = [SavedWorld(run.path / 'world', read_fluid_levels=True) for run in runs]
    report = dict(mode=mode, source=fingerprint, runs=[])
    reference = None
    for revision, (run, reader) in enumerate(zip(runs, readers, strict=True)):
        # stable() verifies all region files, including unvisited partial chunks.
        for path in (reader.world / 'region').glob('r.*.*.mca'):
            reader._region(*map(int, path.name.split('.')[1:3]))
        record = dict(run.info, revision=revision, regions=reader.hashes, phases={})
        if mode == 'flow':
            columns, depths, still = saved_flow(reader, sites, revision)
            if reference is None:
                reference = columns
            require(reference == columns, '기준과 물살 위치, 깊이 또는 방향이 다릅니다.')
            record.update(depths=depths, sourceBlocks=sum(d*n for d, n in depths.items()), still=still)
        first = json.loads((run.path / 'world/surface-fresh.json').read_bytes())
        if run.launches[0].soil_choices:
            record['shore'] = shore_samples(first, reader, mode, revision)
        for row in (first, run.row):
            samples(row, mode, revision)
            counts = current_samples(row['habitatCurrents'], reference) if mode == 'flow' else {}
            record['phases'][row['phase']] = dict(watchedPerSample=len(row['habitatWatch']), movingWater=counts)
        report['runs'].append(record)
    require(report['runs'][0].get('shore') == report['runs'][1].get('shore'),
            '두 월드의 고정 연안 재료 입력이나 처리 결과가 다릅니다.')
    if mode == 'ice':
        report.update(ice_pair(readers, sites))
    for run, reader in zip(runs, readers, strict=True):
        stable(run, reader)
    require(source_fingerprint(ROOT) == fingerprint, '검사 중 모드 소스가 바뀌었습니다.')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('trial', type=Path)
    parser.add_argument('-o', '--output', type=Path, required=True)
    args = parser.parse_args()
    paths = args.baseline, args.trial
    require(all(not args.output.resolve().is_relative_to(p.resolve()) for p in paths), '서버 시험 폴더 밖에 저장하세요.')
    report = analyze(paths)
    with args.output.open('x', encoding='utf8') as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
    print(args.output, report['mode'], '물살 434열 확인' if report['mode'] == 'flow' else report['savedPaths'])


if __name__ == '__main__':
    main()
