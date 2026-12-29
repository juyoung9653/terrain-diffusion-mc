"""Export a standalone 3D atlas from one or more validated pairs of server fixtures.

python -X utf8 -B tools/realism/atlas/make.py --pair RUN5 RUN6 [--pair RUN5 RUN6] --output atlas.html
Python needs NumPy. The exported HTML requires no external resources.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import sys

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.build_evidence import source_fingerprint
from tools.realism.atlas.evidence import check_pair, read_run, stable
from tools.realism.atlas.voxels import FIRST_CAVE, IDS, NAMES, Palette, Survey, encode, nearest
from tools.realism.preview.blocks import require


def parse_focus(values):
    """One saved profile 6 floor per biome. Keep seed precision even for 64-bit worlds."""
    requested = {}
    for name, seed, x, y, z in values:
        code = IDS.get(name)
        require(code, f'--focus 바이옴 전체 이름을 확인하세요. {name}')
        require(code not in requested, f'--focus는 바이옴별 한 곳만 지정하세요. {name}')
        try:
            requested[code] = tuple(map(int, (seed, x, y, z)))
        except ValueError as exc:
            raise ValueError(f'--focus 시드와 좌표는 정수로 지정하세요. {name}') from exc
    return requested


def candidates(surveys, pos, common, focus=None):
    """Pair surfaces by XZ and caves by XYZ. A solid wall cannot claim a cave observation."""
    cx, cz = pos
    a, b = (s.samples[pos] for s in surveys)
    # In each sample, positions are sorted, with all surface columns before the openings.
    columns = np.flatnonzero((a.surface >= 0) & (b.surface >= 0))
    holes = np.union1d(a.openings, b.openings)
    surface = np.arange(len(columns) + len(holes)) < len(columns)
    flat = np.r_[columns, holes]
    x, z = flat % 16, flat // 16 % 16
    labels, floors, headroom, materials = [], [], [], []
    for world, data in zip(surveys, (a, b), strict=True):
        existing = np.isin(holes, data.openings, assume_unique=True)
        present = np.r_[np.ones(len(columns), dtype=bool), existing]
        points = np.flatnonzero(data.surface >= 0)
        index = np.r_[np.searchsorted(points, columns),
                      len(points) + np.searchsorted(data.openings, holes[existing])]
        room = np.zeros(len(flat), dtype=int)
        bed = np.zeros(len(flat), dtype=np.uint16)
        room[present] = data.headroom[index]
        bed[present] = data.material[index]
        headroom.append(room)
        materials.append(bed)
        floor = world.low + np.r_[data.surface.ravel()[columns], holes // 256]
        # Ocean observations use the actual seabed. For caves the sampled block is
        # the first air or water block above the floor, never a solid biome cell.
        cells = nearest(world.seed, cx*16 + x, floor + (~surface), cz*16 + z)
        biome = world.labels(cx, cz, cells)
        labels.append(np.where(present & ((biome < FIRST_CAVE) == surface), biome, 0))
        floors.append(floor)

    def spot(i):
        return dict(x=int(cx*16 + x[i]), z=int(cz*16 + z[i]), cave=not bool(surface[i]),
                    floors=[int(row[i]) for row in floors], biomes=[int(row[i]) for row in labels])

    if focus is not None:
        code, px, py, pz = focus
        # Use the same block and biome samples as automatic selection. If the
        # opening exists only on side 5, the rock on side 6 cannot qualify.
        indices = np.flatnonzero((x == px % 16) & (z == pz % 16) & (surface == (code < FIRST_CAVE)))
        if code < FIRST_CAVE:
            require(indices.size, '두 설정 모두에서 지면을 확인할 수 없습니다.')
            actual_y = floors[1][indices[0]]
            require(actual_y == py, f'설정 6의 실제 바닥 높이는 Y{actual_y}입니다.')
        else:
            indices = indices[floors[1][indices] == py]
            require(indices.size and headroom[1][indices[0]], '설정 6에 열린 동굴 바닥이 없습니다.')
        i = indices[0]
        actual = labels[1][i]
        require(actual == code, f'설정 6에서 확인한 바이옴은 {NAMES[actual][0] or "미관측"}입니다.')
        yield code, 0, spot(i)
        return

    same = labels[0] == labels[1]
    changed = (materials[0] != materials[1]) | (floors[0] != floors[1])
    neighbours = sum((cx + i, cz + j) in common for i in (-1, 0, 1) for j in (-1, 0, 1))
    # A chunk's tick coverage is the same for all of its candidate points.
    # Choose its local winner before comparing coverage across chunks.
    quality = (14 * neighbours + 22 * changed + 18 * np.minimum(*headroom)
               - abs(x - 7.5) - abs(z - 7.5))
    for code in np.union1d(*labels):
        if not code:
            continue
        indices = np.flatnonzero((labels[0] == code) | (labels[1] == code))
        heights = floors[1][indices] - surveys[1].low
        nearby = np.bincount(heights)[heights].clip(max=30)
        rank = (10000 * same[indices] + 1000 * (labels[1][indices] == code)
                + quality[indices] + min(60, len(indices)) + nearby)
        i = indices[rank.argmax()]
        yield int(code), float(rank.max()), spot(i)


def bounds(common, x, z):
    """Shift or shrink the window near an edge, never fill missing chunks with air."""
    cx, cz = x // 16, z // 16
    for size in (29, 23, 16):
        origins = [(x - size // 2, z - size // 2)]
        origins.extend((left, top) for left in (16*cx, 16*cx + 16 - size)
                       for top in (16*cz, 16*cz + 16 - size))
        for left, top in origins:
            if all((i, j) in common for i in range(left // 16, (left + size - 1) // 16 + 1)
                   for j in range(top // 16, (top + size - 1) // 16 + 1)):
                return left, top, size
    raise ValueError('기준점이 완성 청크에 없습니다.')


def scene(surveys, common, pair, code, spot):
    x0, z0, size = bounds(common, spot['x'], spot['z'])
    center = max(spot['floors'])
    cave = spot['cave']
    world = surveys[0]
    low = max(world.low, min(spot['floors']) - (5 if cave else 7))
    top = center + (13 if cave else 26)
    if NAMES[code][0].endswith('ocean'):
        top = max(center + 6, 65)
    high = min(world.low + world.height - 1, top)
    volumes = [s.volume(x0, z0, size, low, high) for s in surveys]
    bed, above = [], []
    for v, volume in enumerate(volumes):
        column = volume[:, spot['z'] - z0, spot['x'] - x0]
        base = spot['floors'][v] - low
        require(base + 1 < len(column), '기준점 위쪽 블록이 저장 범위를 벗어났습니다.')
        bed.append(int(column[base]))
        above.append(int(column[base + 1]))
        if cave and spot['biomes'][v] and not spot.get('detail'):
            require(world.palette.solid[bed[-1]] and world.palette.open[above[-1]],
                    '동굴 기준점의 바닥 또는 열린 공간이 없습니다.')
    # Keep the complete volume above the selected layer for the height slider.
    cut = min(high, center+2) if cave else high
    if spot.get('detail') == 'layer':
        cut = center
    return dict(**spot, x0=x0, z0=z0, size=size, y0=low, y1=high, cut=cut,
                pair=pair, bed=bed, above=above, data=[encode(v) for v in volumes],
                differences=int(np.count_nonzero(volumes[0] != volumes[1])))


def select_focus(surveys, common, runs, requested, errors, selected):
    for code, (seed, x, y, z) in requested.items():
        if surveys[1].seed != seed:
            continue
        pos = x // 16, z // 16
        try:
            require(pos in common, f'청크 {pos}가 두 설정에 모두 완성된 상태로 저장되지 않았습니다.')
            _, _, spot = next(candidates(surveys, pos, common, (code, x, y, z)))
        except ValueError as exc:
            errors[code].append(f'{runs[1].path.name}  {exc}')
            continue
        # All automatic scores for requested biomes are excluded. Across matching
        # pairs prefer a measured chunk, then the first eligible pair supplied.
        measured = all(pos in run.ticked for run in runs)
        selected[code] = int(measured), dict(**spot, focused=True, bothTicked=measured)


def priority(code, biomes, measured, score):
    """Prefer a shared biome, then a profile 6 observation, then both runs' tick coverage."""
    before, after = biomes
    return before == after == code, after == code, measured, score


def add_details(details, surveys, common, runs, pair, chosen):
    """Anchors are exact XYZ samples. A water block or solid rock need not be a floor."""
    for index, (name, seed, x, y, z, mode) in enumerate(details, len(NAMES)):
        pos = x // 16, z // 16
        if surveys[0].seed != seed or pos not in common:
            continue
        require(surveys[0].low <= y < surveys[0].low + surveys[0].height - 1, f'기준 높이 오류 {name}')
        measured = all(pos in run.ticked for run in runs)
        cells = nearest(seed, *(np.array([v]) for v in (x,y,z)))
        labels = [int(world.labels(*pos, cells)[0]) for world in surveys]
        point = dict(x=x, z=z, floors=[y, y], biomes=labels, detail=mode,
                     cave=mode == 'cave', bothTicked=measured)
        rank = (measured, bounds(common, x, z)[2])
        if index not in chosen or rank > chosen[index][0]:
            chosen[index] = rank, scene(surveys, common, pair, 0, point)


def process(runs, pair, palette, best, requested, errors, details=(), chosen=None):
    check_pair(*runs)
    require(set(runs[0].row['independentPalette']) == set(IDS) - {''}, '44종 바이옴 목록이 다릅니다.')
    surveys = [Survey(run, palette) for run in runs]
    common = set.intersection(*(set(s.samples) for s in surveys))
    require(common, '겹치는 완성 청크가 없습니다.')
    selected = {}
    for pos in sorted(common):
        measured = all(pos in run.ticked for run in runs)
        for code, score, spot in candidates(surveys, pos, common):
            if code in requested:
                continue
            rank = priority(code, spot['biomes'], measured, score)
            if code not in selected or rank > selected[code][0]:
                selected[code] = rank, dict(**spot, bothTicked=measured)
    select_focus(surveys, common, runs, requested, errors, selected)
    if details:
        add_details(details, surveys, common, runs, pair, chosen)
    for code, (score, spot) in selected.items():
        if code not in best or score > best[code][0]:
            best[code] = score, scene(surveys, common, pair, code, spot)
    for run, survey in zip(runs, surveys, strict=True):
        stable(run, survey.reader)
        survey.read.cache_clear()
    info = runs[0].info
    print(f"시드 {info['seed']}  ·  공통 완성 청크 {len(common)}개  ·  누적 {len(best)}/44", flush=True)
    return dict(seed=info['seed'], scale=info['scale'], chunks=len(common),
                extraMods=len(info.get('mods', [])),
                runs=[run.path.name for run in runs],
                evidence=[run.info['restart']['validationSha256'] for run in runs])


def render(data):
    payload = json.dumps(data, separators=(',', ':'), ensure_ascii=False).replace('<', '\\u003c')
    template = (HERE / 'index.html').read_text(encoding='utf-8')
    template = template.replace('/*STYLE*/', (HERE / 'atlas.css').read_text(encoding='utf-8'))
    template = template.replace('/*SCRIPT*/', (HERE / 'atlas.js').read_text(encoding='utf-8'))
    return template.replace('/*DATA*/', payload)


def build(pairs, output, focus=(), *, habitat=False, details=(), habitat_trial=1):
    require(type(habitat_trial) is int and habitat_trial in (1, 2) and (habitat or habitat_trial == 1),
            "시험값 2는 --habitat와 함께 사용하세요.")
    requested = parse_focus(focus)
    errors = {code: [] for code in requested}
    output = output.resolve()
    require(output.suffix.lower() == '.html', '결과 파일 확장자는 .html이어야 합니다.')
    require(all(not output.is_relative_to(run.resolve()) for pair in pairs for run in pair),
            '결과 파일은 서버 폴더 밖에 저장하세요.')
    require(output != HERE / 'index.html', '결과 파일이 화면 서식을 덮어씁니다.')
    source = source_fingerprint(ROOT)
    palette = Palette()
    best, inputs, chosen = {}, [], {}
    for name, seed, x, y, z, mode in details:
        require(name and isinstance(name, str) and all(type(v) is int for v in (seed, x, y, z))
                and mode in ('cave', 'bed', 'surface', 'water', 'layer'), '기준점 이름, 시드, 좌표, 보기 종류를 확인하세요.')
    for i, pair in enumerate(pairs):
        if habitat:
            runs = [read_run(path.resolve(), 6, source, revision)
                    for path, revision in zip(pair, (habitat_trial - 1, habitat_trial), strict=True)]
            require(runs[0].info['fresh']['diagnosticInputsSha256'] == runs[1].info['fresh']['diagnosticInputsSha256'],
                    '두 월드의 진단 코드 또는 조사 계획이 다릅니다.')
        else:
            runs = [read_run(path.resolve(), profile, source) for path, profile in zip(pair, (5, 6), strict=True)]
        inputs.append(process(runs, i, palette, best, requested, errors, details, chosen))
    for code, (seed, x, y, z) in requested.items():
        reason = ' / '.join(errors[code]) or '해당 시드의 비교 쌍이 없습니다.'
        require(code in best, f'--focus {NAMES[code][0]} {seed} {x} {y} {z}  {reason}')
        shot = best[code][1]
        status = '양쪽 100틱' if shot['bothTicked'] else '공통 완성 청크'
        print(f"{NAMES[code][1]}  {x} {y} {z}  ·  {status}  ·  {inputs[shot['pair']]['runs'][1]}")
    require(best, '비교 가능한 저장 지점이 없습니다.')
    scenes = {k: value[1] for k, value in sorted(best.items())}
    names = list(NAMES)
    for index, (name, *_) in enumerate(details, len(NAMES)):
        require(index in chosen, f'양쪽에 완성된 청크가 없는 기준점입니다. {name}')
        names.append((f'point:{index-len(NAMES)+1}', name, 3))
        scenes[index] = chosen[index][1]
    html = render(dict(names=names, blocks=palette.blocks, scenes=scenes, pairs=inputs, source=source,
                       habitat=habitat, habitatTrial=habitat_trial if habitat else None, initial=min(chosen, default=next(iter(requested), None))))
    require(source_fingerprint(ROOT) == source, '검사 중 생성 코드가 변경됐습니다.')
    output.write_text(html, encoding='utf-8')
    print(f'{output}  ·  {len(best)}/44종  ·  추가 지점 {len(chosen)}곳  ·  {output.stat().st_size:,}바이트')


def main():
    parser = argparse.ArgumentParser(description='독립형 두 월드의 저장 블록을 같은 시점에서 비교합니다.')
    parser.add_argument('--pair', type=Path, nargs=2, action='append', required=True, metavar=('BEFORE', 'AFTER'))
    parser.add_argument('--habitat', action='store_true', help='설정 6에서 이웃한 생태 시험값을 비교합니다.')
    parser.add_argument('--habitat-trial', type=int, choices=(1, 2), default=1,
                        help='1은 기존과 시험 1, 2는 시험 1과 시험 2를 비교합니다.')
    parser.add_argument('--details', type=Path, help='이름, 시드, X, Y, Z, 보기 종류를 담은 JSON 목록. '
                        'layer는 물을 켠 채 지정한 Y까지만 보여 줍니다. 높이를 올리면 위쪽도 보입니다.')
    parser.add_argument('--focus', nargs=5, action='append', default=[], metavar=('BIOME', 'SEED', 'X', 'Y', 'Z'),
                        help='설정 6의 실제 바이옴 전체 이름과 시드, 바닥 좌표를 지정합니다. '
                             'Y는 물을 뺀 지표면 또는 열린 동굴 바닥입니다. 다른 바이옴은 반복 지정할 수 있습니다. '
                             '예시  --focus terrain-diffusion-mc:ecology/mangrove_swamp 8984794872968810960 10151 61 -628')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        details = json.loads(args.details.read_bytes()) if args.details else ()
        build(args.pair, args.output, args.focus, habitat=args.habitat, details=details, habitat_trial=args.habitat_trial)
    except ValueError as exc:
        parser.error(str(exc))


if __name__ == '__main__':
    main()
