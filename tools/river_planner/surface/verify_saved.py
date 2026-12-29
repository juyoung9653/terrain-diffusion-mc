"""Read completed infinite surface fixtures. Never opens Minecraft or writes into a fixture."""
from __future__ import annotations

import argparse
from collections import deque
import gzip
import hashlib
import json
import math
from pathlib import Path
import struct
import sys
import zlib
from collections import Counter
from functools import lru_cache

if __package__:
    from .realism_receipt import validate, REALISM_KEYS, MINERALS
else:
    from realism_receipt import validate, REALISM_KEYS, MINERALS

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from geology.render_saved import AIR, Chunk, array_values
from chunk_profile.compare_rpg import packed_values, structures


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fingerprint(value):
    return digest(json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode())


def receipt(run, phase, manifest_hash):
    evidence = run / ('fresh-validation-evidence.json' if phase == 'fresh' else 'validation-evidence.json')
    proof = json.loads(evidence.read_bytes())
    name = f'world/surface-{phase}.json'
    require(proof['success'] is True and proof['processExit'] == 0 and proof['probeStatus'] == 'success'
            and proof['receipt'].replace('\\', '/') == name and proof['inputManifestSha256'] == manifest_hash,
            f'{run} {phase} 실행 결과나 입력 목록을 확인할 수 없습니다.')
    raw = (run / name).read_bytes()
    require(proof['receiptSha256'] == digest(raw), f'{run} {phase} 실행 뒤 보고서가 달라졌습니다.')
    data = json.loads(raw)
    require(data['success'] is True and data['phase'] == phase and data['tickingTicks'] >= 100
            and data['projection'] > 0 and data['initialCount'] == len(data['samples']) > 0,
            f'{run} {phase} 물살 검사가 완료되지 않았습니다.')
    if data.get('version') == 3:
        data.setdefault('samplePoints', [])
    return data, proof


def chunk(world, cx, cz, *, full=True):
    # Seek only the measured chunks, including those at negative coordinates.
    region = world / 'region' / f'r.{cx >> 5}.{cz >> 5}.mca'
    with region.open('rb') as f:
        f.seek(4 * ((cz & 31) * 32 + (cx & 31)))
        offset, count = divmod(struct.unpack('>I', f.read(4))[0], 256)
        require(offset >= 2 and count, f'저장된 청크가 없습니다. {cx}, {cz}')
        f.seek(offset * 4096)
        length, codec = struct.unpack('>IB', f.read(5))
        require(1 <= length <= 4096 * count - 4, f'잘못된 청크 길이 {cx}, {cz}')
        payload = f.read(length - 1)
    if codec & 128:
        payload = (region.parent / f'c.{cx}.{cz}.mcc').read_bytes()
        codec &= 127
    require(codec in (1, 2, 3), f'지원하지 않는 청크 압축 형식 {codec}')
    raw = gzip.decompress(payload) if codec == 1 else zlib.decompress(payload) if codec == 2 else payload
    result = Chunk(raw)
    require(tuple(result.fields[k,][3] for k in ('xPos', 'zPos')) == (cx, cz), '청크 좌표 불일치')
    require(not full or result.status == 'minecraft:full', f'생성이 덜 끝난 청크 {cx}, {cz}')
    return result


def read_sites(world, data, downstream=()):
    samples = {(s['x'], s['z']): s for s in data['samples']}
    sites = {tuple(pair) for pair in data['sites']}
    require(len(samples) == len(data['samples']) and len(sites) == len(data['sites'])
            and {(x >> 4, z >> 4) for x, z in samples} == sites, '보고서 검사 좌표 중복 또는 누락')
    wet, saved, raised = {}, [], {}
    ice_count = 0
    for cx, cz in sorted(sites):
        c = chunk(world, cx, cz)
        field = c.fields.get(('terrain_diffusion_surface_currents',))
        require(field and field[0] == 12, f'물살 표식 배열 없음 {cx}, {cz}')
        entries = array_values(c.raw, field)
        require(0 < len(entries) <= 256, f'잘못된 표식 개수 {cx}, {cz}')
        for value in entries:
            reserved, index, dz, dx, water, bed = struct.unpack('>BBbbhh', value.to_bytes(8, 'big'))
            x, z = 16 * cx + (index & 15), 16 * cz + (index >> 4)
            pos = x, z
            require(not reserved and bed < water and 0 < dx*dx + dz*dz <= 127**2
                    and pos in samples and pos not in wet, f'잘못된 물살 표식 {pos}')
            s = samples[pos]
            require((s['bed'], s['water']) == (bed, water), f'강바닥 또는 수면 높이 불일치 {pos}')
            material = c.state(x, bed, z)
            require(material == s['material'] and material not in ('minecraft:water', 'minecraft:air',
                    'minecraft:cave_air', 'minecraft:void_air'), f'강바닥 재질 불일치 {pos}')
            ice = c.state(x, water, z) == 'minecraft:ice'
            require(ice == s['ice'], f'얼음 불일치 {pos}')
            top = water - int(ice)
            for y in range(bed + 1, top + 1):
                require(c.state(x, y, z) == 'minecraft:water', f'물 블록 미확인 {x}, {y}, {z}')
            # The probe reports zero if the sole water block froze. The stored vector remains intact.
            expected = (dx / 127, dz / 127) if top > bed else (0, 0)
            require((s['vx'], s['vz']) == expected, f'보고서와 저장된 물살 불일치 {pos}')
            wet[pos] = bed + 1, top
            # Keep marker-based evidence unchanged. A tick can add water above
            # the current marker, but ice or a gap ends this liquid column.
            if downstream and not ice:
                surface = top
                while c.state(x, surface + 1, z) == 'minecraft:water':
                    surface += 1
                if surface > top:
                    raised[pos] = bed + 1, surface
            ice_count += int(ice)
            saved.append((x, z, bed, water, material, ice, dx, dz))
    require(samples.keys() == wet.keys(), '보고서에만 있는 물살 좌표가 있습니다.')
    result = dict(chunks=len(sites), markedColumns=len(saved), iceCaps=ice_count,
                  liquidBlocks=sum(b-a+1 for a, b in wet.values()),
                  frozenThrough=sum(a > b for a, b in wet.values()),
                  savedColumnsSha256=fingerprint(sorted(saved)))
    if downstream:
        observed = wet | raised
        paths = []
        for x, z, end_x, end_z in downstream:
            start, finish = (x, z), (end_x, end_z)
            require(start != finish, '하류 검사에는 서로 다른 두 지점이 필요합니다.')
            steps = route(observed, start, finish, downstream=True)
            paths.append(dict(start=start, end=finish, liquidTop=[observed[start][1], observed[finish][1]],
                              horizontalSteps=steps))
        result.update(savedDownstreamPaths=paths, extraSurfaceColumns=len(raised),
                      extraSurfaceSha256=fingerprint(sorted(raised.items())))
    return wet, result


def route(wet, start, finish, *, downstream=False):
    # Each column's liquid is contiguous. Shared Y at adjacent X/Z is exactly a face connection.
    # Do not take a shortcut through unmeasured terrain or count diagonals/ice as connected.
    require(all(p in wet and wet[p][0] <= wet[p][1] for p in (start, finish)),
            f'경로 양 끝에 검사한 물이 필요합니다. {start} → {finish}')
    pair = {(x >> 4, z >> 4) for x, z in (start, finish)}
    queue, seen = deque([(start, 0)]), {start}
    while queue:
        pos, steps = queue.popleft()
        if pos == finish:
            return steps
        x, z = pos
        bottom, top = wet[pos]
        for p in ((x-1, z), (x+1, z), (x, z-1), (x, z+1)):
            if p in seen or p not in wet or (not downstream and (p[0] >> 4, p[1] >> 4) not in pair):
                continue
            low, high = wet[p]
            if downstream and high > top:
                continue
            if max(bottom, low) <= min(top, high):
                seen.add(p)
                queue.append((p, steps+1))
    if downstream:
        raise ValueError(f'검사한 물 블록만으로 수면이 높아지지 않는 하류 경로를 찾지 못했습니다. {start} → {finish}')
    raise ValueError(f'검사한 두 청크 안에서 액체 상태의 물이 이어지지 않습니다. {start} → {finish}')


def boundaries(data, wet):
    size = data['tileSize']
    sites = {tuple(p) for p in data['sites']}
    samples = {(s['x'], s['z']): s for s in data['samples']}
    covered, checked = set(), []
    for crossing in data['crossings']:
        a = crossing['x'], crossing['z']
        b = crossing['nextX'], crossing['nextZ']
        pair = {(x >> 4, z >> 4) for x, z in (a, b)}
        if not pair <= sites:
            continue
        require(len({(x // size, z // size) for x, z in (a, b)}) == 2 and
                max(abs(a[0]-b[0]), abs(a[1]-b[1])) == 1, f'경계 좌표 오류 {a}, {b}')
        require(a in samples and b in samples and samples[a]['water'] == crossing['water']
                and samples[b]['water'] == crossing['nextWater']
                and 0 <= crossing['water']-crossing['nextWater'] <= 1, f'경계 수면 불일치 {a}, {b}')
        checked.append(dict(start=a, end=b, water=[crossing['water'], crossing['nextWater']],
                            horizontalSteps=route(wet, a, b)))
        covered.update(pair)
    for x, z in data.get('samplePoints', []):
        require((x, z) in samples and (x, z) in wet, f'요청한 강 좌표에 물이 없습니다. {x}, {z}')
        covered.add((x >> 4, z >> 4))
    require(checked and covered == sites, '검사 청크 양쪽을 잇는 경계 자료가 부족합니다.')
    return checked


def village(world, info):
    owner = chunk(world, *info['owner'], full=False)
    starts = structures(owner.raw, owner.fields)['starts']
    matches = [s for s in starts.values() if s['id'] == info['id'] and s['origin'] == info['owner']]
    require(len(matches) == 1 and len(matches[0]['pieces']) == info['pieces'], '저장된 마을의 시작점 또는 조각 수 불일치')
    ground = chunk(world, *info['supportChunk'])
    require(info['roundTrip'] and info['locate'] and info['foundationColumns'] >= info['support'] > 0,
            '마을 탐색 또는 지지대 검사 자료 누락')
    # Early probe builds recorded only a count. Do not claim a saved-block
    # measurement for those worlds.
    positions = info.get('supportSites', [])
    if 'supportSites' in info:
        require(len(positions) == len({(x, z) for x, _, z, _ in positions}) == info['support'],
                '마을 지지대 좌표가 빠지거나 중복되었습니다.')
        for x, y, z, block in positions:
            require([x >> 4, z >> 4] == info['supportChunk'] and ground.state(x, y, z) == block,
                    f'저장된 마을 지지대 불일치 {x}, {y}, {z}')
    return dict(id=info['id'], owner=info['owner'], pieces=info['pieces'],
                savedPiecesSha256=fingerprint(matches[0]), supportChunk=info['supportChunk'],
                reportedSupport=info['support'], savedSupport=len(positions))


STABLE = ('seed', 'scale', 'naturalProfile', 'version', 'structures', 'tileSize', 'plan', 'curves', 'samplePoints',
          'sharedCurves', 'crossings', 'sites', 'chunk', 'plannedWetColumns', 'samples', 'checkedCenters', 'village')


def same(left, right, keys, where):
    for key in keys:
        require(left[key] == right[key], f'{where} 불일치 {key}')


def realism_keys(data):
    keys = [key for key in REALISM_KEYS if key in data]
    if data['version'] in (11, 12):
        keys.append('surfaceCensus')
    return keys


def count_surface(c, row, counts):
    """Match RealismAudit.finish using the heightmap from this saved chunk."""
    minimum = c.fields['yPos',][3] * 16
    height = len(c.sections) * 16
    require(height and minimum == row['minY']
            and sorted(c.sections) == list(range(minimum // 16, (minimum + height) // 16)),
            f"지표 검사 청크의 높이 범위 불일치 {row['cx']}, {row['cz']}")
    heights = packed_values(c.raw, c.fields['Heightmaps', 'MOTION_BLOCKING_NO_LEAVES'], height+1, 256, 1)
    for index, value in enumerate(heights):
        x, z = row['cx']*16 + index % 16, row['cz']*16 + index // 16
        # The saved height is the first free Y relative to the dimension floor.
        ground = minimum + value - 1
        for y in range(max(minimum, ground-4), min(minimum+height, ground+4)):
            material = c.state(x, y, z)
            if material not in AIR:
                counts[material] += 1


def read_realism(world, data):
    """Recount saved blocks. Water source levels and plant survival are live-game evidence."""
    summary = validate(data)
    surface = Counter()

    @lru_cache(maxsize=16)
    def loaded(cx, cz):
        return chunk(world, cx, cz)

    for row in data['geology']:
        cx, cz = row['cx'], row['cz']
        c = loaded(cx, cz)
        target = set(row['ores']) | set(MINERALS)
        found, witnesses = Counter(), {}
        for y in range(row['minY'], row['maxY']+1):
            for z in range(16*cz, 16*cz+16):
                for x in range(16*cx, 16*cx+16):
                    material = c.state(x, y, z)
                    if material in target or material.endswith('_ore'):
                        found[material] += 1
                        if material not in witnesses:
                            witnesses[material] = [x, y, z]
        require(found == Counter(row['ores'] | row['minerals']) and witnesses == row['witnesses'],
                f'저장한 지하 광물 수 또는 표본 위치 불일치 {cx}, {cz}')
        if data['version'] in (11, 12):
            count_surface(c, row, surface)
    if data['version'] in (11, 12):
        require(dict(surface) == data['surfaceCensus']['blocks'], '저장한 지표 블록 수 불일치')
        summary['savedSurface'] = dict(columns=len(data['geology'])*256, blocks=dict(surface))
    if data['lakeFound']:
        lake = data['lakeFinal']
        for wet in lake['water']:
            x, z = wet['x'], wet['z']
            c = loaded(x >> 4, z >> 4)
            require([c.state(x, y, z) for y in range(wet['bed']-2, wet['water']+1)] == wet['column'],
                    f'저장한 호수 바닥 또는 물기둥 불일치 {x}, {z}')
        for bank in lake['banks']:
            x, z = bank['x'], bank['z']
            c = loaded(x >> 4, z >> 4)
            require([c.state(x, bank['low']+i, z) for i in range(len(bank['materials']))] == bank['materials'],
                    f'저장한 호수 둑 불일치 {x}, {z}')
            x, z = bank['outerX'], bank['outerZ']
            require(loaded(x >> 4, z >> 4).state(x, summary['waterY'], z) == bank['outerBlock'],
                    f'저장한 호수 둑 바깥 블록 불일치 {x}, {z}')
    return summary


def terrain(run, data):
    """Compare the native heights and runoff, including cells away from the four probe chunks."""
    folder = run / 'world/data/terrain_diffusion_surface_rivers'
    header = struct.Struct('>iiq10i')
    marker = gzip.decompress((folder / 'infinite.bin.gz').read_bytes())
    magic, version, seed, scale, profile, resolution, natural, side, step, core, halo, x, z = header.unpack(marker)
    require((magic, version, seed, scale, natural, side, step, core, halo, x, z) ==
            (0x54445349, data['version'], data['seed'], data['scale'], data['naturalProfile'], 256, 32, 512, 1024, 0, 0)
            and profile in (1, 2) and resolution > 0, '저장한 강 설정이 시험 월드와 다릅니다.')
    hashes = {}
    for path in folder.glob('*/*/input.bin.gz'):
        raw = gzip.decompress(path.read_bytes())
        require(len(raw) == header.size + side*side*2 + (side//step)**2*4 and
                raw[:header.size-8] == marker[:-8], f'지형 크기나 설정 불일치 {path}')
        tx, tz = struct.unpack_from('>ii', raw, header.size-8)
        require(path.parent == folder / f'{tx//32}_{tz//32}' / f'{tx}_{tz}' and (tx, tz) not in hashes,
                f'지형 좌표 불일치 {path}')
        hashes[tx, tz] = digest(raw)
    # Additional structure starts can finish after the 100-tick snapshot. Every
    # sampled core must be present even if the outer speculative requests differ.
    required = {(tile['x']*2+i, tile['z']*2+j) for tile in data['order'] for i in range(2) for j in range(2)}
    require(required and required <= hashes.keys() and len(hashes) >= data['metrics']['tilesGenerated'],
            '검사한 구역의 원본 지형 파일이 빠졌습니다.')
    return hashes


def compare_terrain(left, right):
    common = sorted(left.keys() & right.keys())
    changed = [p for p in common if left[p] != right[p]]
    require(common and not changed, f'공통 지형 {len(common)}곳 중 {len(changed)}곳의 높이 또는 유량이 다릅니다. {changed[:3]}')
    return dict(sharedTiles=len(common), heightSamples=len(common)*256*256, runoffSamples=len(common)*64,
                firstOnly=len(left)-len(common), secondOnly=len(right)-len(common),
                sharedSha256=fingerprint([(p, left[p]) for p in common]))


def longest_reach(data):
    """Lower bound on a single stream, using only whole curves inside the requested window."""
    size = data['tileSize']
    area = {(a['x'], a['z']) for a in data['order']}
    links = {}
    for segment, curve in zip(data['plan'], data['curves'], strict=True):
        require(len(curve) >= 2 and all(
            (p['x'], p['z'], p['water']) == (segment['x'+i], segment['z'+i], segment['water'+i])
            for i, p in (('1', curve[0]), ('2', curve[-1]))), '선분과 굽이의 양 끝이 일치하지 않습니다.')
        if any((int(p['x']//size), int(p['z']//size)) not in area for p in curve):
            continue
        source = segment['source']
        require(source not in links and all(a['water'] >= b['water'] - 1e-8 for a, b in zip(curve, curve[1:])),
                '두 갈래로 갈라지는 하류 또는 거꾸로 오르는 수면입니다.')
        length = math.fsum(math.hypot(b['x']-a['x'], b['z']-a['z']) for a, b in zip(curve, curve[1:]))
        ends = [tuple(p[f] for f in ('x', 'water', 'z')) for p in (curve[0], curve[-1])]
        links[source] = segment['target'], length, *ends
    # A confluence shares a tail. Never add two upstream branches together.
    tails = {}
    for source in links:
        visiting = {}
        node = source
        while node in links and node not in tails:
            require(node not in visiting, '물길이 순환합니다.')
            visiting[node] = links[node]
            node = links[node][0]
        for key, (down, length, start, end) in reversed(visiting.items()):
            if down in tails:
                require(end == links[down][2], '합류점의 위치나 수면 높이가 다릅니다.')
                distance, end, count = tails[down]
            else:
                distance, count = 0, 0
            tails[key] = length+distance, end, count+1
    if not tails:
        return None
    upstream = max(tails, key=lambda k: tails[k][0])
    distance, end, count = tails[upstream]
    return dict(horizontalBlocks=round(distance, 2), segments=count, fromXYZ=links[upstream][2], toXYZ=end)


def audit(run, downstream=()):
    manifest = (run / 'input-manifest.json').read_bytes()
    inputs = json.loads(manifest)
    fresh, first = receipt(run, 'fresh', digest(manifest))
    restart, last = receipt(run, 'restart', digest(manifest))
    same(first, last, ('sourceFingerprint', 'diagnosticInputsSha256'), '재접속 소스')
    require(restart.get('version') in range(3, 13) and restart['structures'] and restart['sharedCurves'] > 0
            and restart['plannedWetColumns'] == len(restart['samples']) and restart['metrics']['tilesLoaded'] > 0,
            '이 검사는 구조물을 켠 무한 하천의 새 월드 및 재접속 성공 자료가 필요합니다.')
    same(restart, inputs, ('seed', 'scale', 'naturalProfile'), '월드 입력')
    require(fresh.get('habitatRevision', 0) == restart.get('habitatRevision', 0) == inputs.get('habitatRevision', 0),
            '재시작 전후 시험 설정이 다릅니다.')
    same(restart, fresh, STABLE, '재접속 보고서')
    require(fresh['order'] == restart['order'][::-1], '재접속의 계획 조회 순서가 반대가 아닙니다.')
    wet, result = read_sites(run / 'world', restart, downstream)
    if restart['version'] >= 10 or restart['naturalProfile'] >= 3:
        validate(fresh)
        same(restart, fresh, realism_keys(restart), '재접속 호수와 지하 및 지표')
        result['realism'] = read_realism(run / 'world', restart)
    result.update(fixture=run.name, seed=restart['seed'], scale=restart['scale'],
                  riverVersion=restart['version'], naturalProfile=restart['naturalProfile'],
                  habitatRevision=restart.get('habitatRevision', 0),
                  freshOrder=fresh['order'], plannedCrossings=len(restart['crossings']),
                  samplePoints=restart.get('samplePoints', []),
                  longestCompletePlannedReach=longest_reach(restart),
                  savedCrossings=boundaries(restart, wet), village=village(run / 'world', restart['village']),
                  receiptSha256=last['receiptSha256'], freshReceiptSha256=first['receiptSha256'])
    tiles = terrain(run, fresh)
    result['terrainTiles'] = len(tiles)
    return result, fresh, first, tiles


def verify(run, other, downstream=()):
    result, data, proof, tiles = audit(run, downstream)
    output = dict(fixture=result)
    if other:
        require(run != other, '서로 다른 새 월드 시험 폴더를 지정하세요.')
        result2, data2, proof2, tiles2 = audit(other, downstream)
        same(proof, proof2, ('inputManifestSha256', 'sourceFingerprint', 'diagnosticInputsSha256'), '시험 조건')
        require(data['order'] != data2['order'] and data['order'] == data2['order'][::-1],
                '서로 반대 순서로 시작한 시험이 필요합니다.')
        output['terrain'] = compare_terrain(tiles, tiles2)
        same(data, data2, STABLE, '다른 생성 순서의 보고서')
        require(data.get('habitatRevision', 0) == data2.get('habitatRevision', 0), '서로 다른 시험 설정입니다.')
        if data['version'] >= 10:
            same(data, data2, realism_keys(data), '다른 생성 순서의 호수와 지하 및 지표')
        same(result, result2, ('savedColumnsSha256', 'savedCrossings', 'village'), '다른 생성 순서의 저장 자료')
        if downstream:
            same(result, result2, ('savedDownstreamPaths', 'extraSurfaceColumns', 'extraSurfaceSha256'),
                 '다른 생성 순서의 실제 하류 수면')
        output.update(comparison=result2, oppositePlanOrderMatched=True)
    output['success'] = True
    return output


def main():
    parser = argparse.ArgumentParser(description='완료된 무한 하천 시험의 보고서와 저장 청크를 대조합니다.')
    parser.add_argument('fixture', type=Path, help='world 폴더가 있는 완료된 시험 폴더')
    parser.add_argument('--compare', type=Path, help='반대 순서로 시작한 별도 완료 시험 폴더')
    parser.add_argument('--downstream', type=int, nargs=4, metavar=('X', 'Z', 'END_X', 'END_Z'),
                        action='append', default=[], help='검사 청크의 물 블록을 따라 하류까지 이어지는지 확인')
    parser.add_argument('--output', type=Path, help='시험 폴더 밖에 새로 만들 JSON 파일')
    args = parser.parse_args()
    run = args.fixture.resolve()
    other = args.compare.resolve() if args.compare else None
    try:
        output = verify(run, other, args.downstream)
    except (OSError, ValueError, KeyError, TypeError, IndexError, struct.error, zlib.error, EOFError) as error:
        output = dict(success=False, error=str(error))
    text = json.dumps(output, indent=2, ensure_ascii=False)
    if args.output:
        target = args.output.resolve()
        if any(target.is_relative_to(d) for d in (run, other) if d):
            parser.error('결과 파일은 시험 폴더 밖에 저장하세요.')
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('x', encoding='utf-8') as f:
            f.write(text + '\n')
    print(text)
    return 0 if output['success'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
