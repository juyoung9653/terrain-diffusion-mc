"""Create an independent, seed-driven snapshot. No saved world or replay input is read."""
from __future__ import annotations

from collections import Counter
from contextlib import nullcontext
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import secrets
import time

import numpy as np

from tools.build_evidence import source_fingerprint
from tools.realism.atlas.voxels import Palette, encode
from tools.realism.preview.blocks import require
from tools.realism.sim.biome_colors import colors
from tools.realism.sim.native.run import _origin
from tools.realism.sim.scenes import heights, pack
from tools.realism.sim.viewer import decode

ROOT = Path(__file__).resolve().parents[3]
# Vegetation from an adjacent chunk can extend into the requested square.
PLANT_MARGIN = 16


def parse_seed(value: str) -> int:
    """Keep all 64 bits when moving between a text input and Java's signed long."""
    if not isinstance(value, str):
        raise ValueError('시드를 십진수 문자열로 입력하세요.')
    value = value.strip()
    if value.lower() == 'random':
        return secrets.randbits(64) - (1 << 63)
    if not re.fullmatch(r'[+-]?[0-9]{1,20}', value):
        raise ValueError('시드는 정수 또는 random으로 입력하세요.')
    seed = int(value)
    if not -(1 << 63) <= seed < 1 << 64:
        raise ValueError('시드 범위는 -9223372036854775808부터 18446744073709551615까지입니다.')
    return seed if seed < 1 << 63 else seed - (1 << 64)


@dataclass(frozen=True)
class Request:
    seed: int
    x: int = 0
    z: int = 0
    size: int = 64
    rivers: bool = False
    density: float = 1.

    def __post_init__(self):
        _origin(self.seed, self.x, self.z, self.size)
        require(type(self.rivers) is bool, '강과 호수 계산 여부를 선택하세요.')
        require(type(self.density) in (int, float) and 0 <= self.density <= 2, '나무 밀도는 0~2배로 지정하세요.')

    @property
    def dirname(self):
        return f'{self.seed}_{self.x}_{self.z}_{self.size}_{"rivers" if self.rivers else "fast"}_{self.density_label}x'

    @property
    def density_label(self):
        return str(float(self.density)).removesuffix('.0')


def digest(value):
    data = json.dumps(value, ensure_ascii=False, allow_nan=False, sort_keys=True, separators=(',', ':'))
    return hashlib.sha256(data.encode()).hexdigest()


def frame_digest(frame, palette):
    """Different comparison partners can add palette entries and extra air above the panel."""
    used = np.zeros(len(palette), dtype=bool)
    used[frame] = True
    ordered = sorted((palette[i], i) for i in np.flatnonzero(used) if i != 0)
    require(ordered, '기본 화면의 블록이 없습니다.')
    mapping = np.zeros(len(palette), dtype=np.uint16)
    for code, (_, i) in enumerate(ordered, 1):
        mapping[i] = code
    limit = np.flatnonzero(frame.any(axis=1))[-1] + 1
    result = hashlib.sha256(digest([b for b, _ in ordered]).encode())
    # Stream the canonical Y-Z-X bytes without a second copy of the entire volume.
    for start in range(0, limit, 16):
        slab = frame[start:min(start + 16, limit)]
        result.update(mapping[slab].astype('<u2', copy=False))
    return result.hexdigest()


def _visible(field, geology, size, margin):
    """Drop neighbour inputs only after trees, ground cover and cave counts were evaluated."""
    side = size + 2 * margin
    require(field['size'] == side and geology['blocks'].shape[1:] == (side, side),
            '주변 청크를 포함한 지형과 지층의 범위가 다릅니다.')

    def crop(values):
        require(len(values) == side * side, '주변 청크의 지표 자료가 빠졌습니다.')
        return [v for z in range(margin, margin + size)
                for v in values[z * side + margin:z * side + margin + size]]

    visible = {key: crop(field[key]) for key in (
        'biomeIds', 'terrainBiomeIds', 'original', 'meters', 'ground', 'water', 'waterKind', 'bed')}
    visible.update(seed=field['seed'], size=size, x0=field['x0'] + margin, z0=field['z0'] + margin,
                   biomeNames=field['biomeNames'], metrics=dict(field['metrics'], plantMargin=margin,
                       waterKinds=dict(Counter(visible['waterKind']))))
    inside = slice(margin, margin + size)
    layer = dict(geology, blocks=geology['blocks'][:, inside, inside],
                 ground=crop(geology['ground']), snow=crop(geology['snow']))
    del layer['surface']
    return visible, layer


def same_window(previous, request):
    return (previous.get('mode') == 'seed' and previous.get('schema') == 1
            and previous.get('profile') == 6 and previous.get('scale') == 1
            and all(previous['settings'][name] == getattr(request, name) for name in ('x', 'z', 'size')))


def snapshot(request, field, geology, forest, previous=None):
    """Assemble a model surface, predicted final blocks, and tree-density variants on the same grid."""
    from tools.realism.sim.forest.fresh import display_biomes

    n = request.size
    x0, z0 = field['x0'], field['z0']
    require((field['seed'], field['size'], field['metrics']['rivers']) == (request.seed, n, request.rivers)
            and (x0, z0) == tuple((c-n//2)//16*16 for c in (request.x, request.z)),
            '새 시드 지형의 위치 또는 설정이 다릅니다.')
    idx = (request.z-z0)*n + request.x-x0
    ground, raw = geology['ground'], field['original']
    require(len(ground) == len(raw) == len(geology['snow']) == len(field['water']) == n*n,
            '지표의 크기가 다릅니다.')
    biomes, names = display_biomes(field)
    low, blocks = geology['low'], geology['blocks']
    require(low == -64 and blocks.ndim == 3 and blocks.shape[1:] == (n, n)
            and blocks.dtype == np.uint16 and int(blocks.max()) < len(geology['palette'])
            and geology['palette'][0] == 'minecraft:air', '지하 블록 범위를 확인하세요.')
    palette = Palette()
    ids = np.asarray([palette.code(k) for k in geology['palette']], dtype=np.uint16)
    base = ids[blocks].reshape(-1, n*n)
    # Trim empty headroom but keep air over the highest tree, including all selectable densities.
    plants = {f'{request.density_label}배': forest['plants'], **forest['variants']}
    top = max((y for rows in plants.values() for _, y, _ in rows), default=low)
    high = max(max(raw), max(y+bool(layers) for y, layers in zip(ground, geology['snow'])),
               low + int(np.flatnonzero(base.any(axis=1))[-1]), top)
    bottom = min(min(raw), min(ground))
    old_frame = None
    if previous is not None:
        require(same_window(previous, request), '이전 새 시드 결과의 좌표와 크기를 맞춰 주세요.')
        old = previous['scenes']['seed']
        require((old['x0'], old['z0'], old['size'], old['y0'], old['biomeNames']) == (x0, z0, n, low, names),
                '이전 시드의 블록 범위 또는 바이옴 목록이 다릅니다.')
        old_ids = np.asarray([palette.code(*b) for b in previous['blocks']], dtype=np.uint16)
        require(old_ids[0] == 0, '이전 시드의 공기 번호가 다릅니다.')
        old_frame = decode(old, 1, old_ids)
        require(digest([previous['columns'], old['biomeIds']]) == previous['terrainSha256']
                and frame_digest(old_frame, palette.blocks) == previous['blocksSha256'],
                '이전 결과의 지형 또는 블록이 변경되었습니다.')
        # Avoid carrying the old comparison partner's empty headroom forward.
        high = max(high, low + int(np.flatnonzero(old_frame.any(axis=1))[-1]))
        bottom = min(bottom, min(previous['columns']['ground']))
    require(low <= bottom <= high < low+464, '높이가 지원 범위를 벗어났습니다.')

    def fit(a):
        depth = high - low + 1
        return a[:depth] if len(a) >= depth else np.pad(a, ((0, depth-len(a)), (0, 0)))

    base = fit(base)
    if old_frame is not None:
        old_frame = fit(old_frame)
    for i, layers in enumerate(geology['snow']):
        if layers:
            require(1 <= layers <= 8, '눈 두께가 잘못되었습니다.')
            base[ground[i]+1-low, i] = palette.code('minecraft:snow', str(layers))
    # Encode one density at a time. Keeping all full-size frames alive grows
    # particularly expensive when comparing high mountains to a deep ocean.
    terrain = heights(raw, None, low, high, palette)
    scene = None
    for label, rows in plants.items():
        frame = base.copy()
        for i, y, block in rows:
            require(0 <= i < n*n and ground[i] < y <= high, '예측 식물 위치가 잘못되었습니다.')
            frame[y-low, i] = palette.code(block)
        if scene is None:
            scene = pack(names[biomes[idx]], x0, z0, n, low, [terrain, frame], ['지면 높이', '나무 ' + label],
                         '', focus=(request.x, ground[idx], request.z))
            del terrain
            scene['floors'] = [raw[idx], ground[idx]]
            blocks_hash = frame_digest(frame, palette.blocks)
            if old_frame is not None:
                scene['changed'] = int(np.count_nonzero(frame != old_frame))
        else:
            scene['data'].append(encode(frame))
            scene['labels'].append('나무 ' + label)
            scene['floors'].append(ground[idx])
        del frame
    if old_frame is not None:
        scene['data'].append(encode(old_frame))
        scene['labels'].append('이전 실험')
        scene['floors'].append(old['floors'][1])
    scene.update(group='seed', biomeIds=biomes, biomeNames=names,
                 surfaceLow=max(low, bottom-7), underground=int(geology['cut']),
                 biomeColors=colors(field['biomeNames']))
    settings = dict(x=request.x, z=request.z, size=n, rivers=request.rivers, density=request.density)
    columns = dict(ground=ground, original=raw, water=field['water'], waterKind=field['waterKind'],
                   meters=field['meters'], riverGround=field['ground'], bed=field['bed'])
    data = dict(schema=1, mode='seed', seed=str(request.seed), settings=settings, profile=6, scale=1,
                scenes={'seed': scene}, blocks=palette.blocks, columns=columns, notes=[],
                metrics=dict(terrain=field['metrics'], geology=geology['metrics'], forest=forest['metrics']))
    data['terrainSha256'] = digest([columns, biomes])
    data['blocksSha256'] = blocks_hash
    if previous is not None:
        data['previous'] = dict(seed=previous['seed'], settings=previous['settings'],
                                blocksSha256=previous['blocksSha256'], source=previous['source'])
        scene.update(priorBiomes=old['biomeIds'], priorColors=old.get('biomeColors'))
    return data


def generate(request: Request, *, models=None, previous=None, progress=print, session=None):
    from tools.realism.sim.native.run import WarmSession
    from tools.realism.sim.geology.fresh import generate as geology
    from tools.realism.sim.forest.fresh import generate as forest

    start = time.perf_counter()
    if previous is not None:
        require(same_window(previous, request), '이전 새 시드 결과의 좌표와 크기를 맞춰 주세요.')
    source = source_fingerprint(ROOT)
    with (WarmSession(models) if session is None else nullcontext(session)) as worker:
        field = worker.generate(request.seed, request.x, request.z, request.size, rivers=request.rivers,
                                models=models, progress=progress, margin=PLANT_MARGIN)
        progress('지표와 지층, 동굴을 계산하는 중입니다.')
        t = time.perf_counter()
        ground = geology(field, stage=worker.stage, margin=PLANT_MARGIN)
        ground['metrics']['seconds'] = round(time.perf_counter()-t, 3)
        progress('기후와 흙에 맞춰 식물을 배치하는 중입니다.')
        t = time.perf_counter()
        plants = forest({**field, 'ground': ground['ground']}, ground['surface'], request.density,
                        stage=worker.stage, margin=PLANT_MARGIN)
        plants['metrics']['seconds'] = round(time.perf_counter()-t, 3)
    progress('3D 블록을 준비하는 중입니다.')
    field, ground = _visible(field, ground, request.size, PLANT_MARGIN)
    data = snapshot(request, field, ground, plants, previous)
    require(source_fingerprint(ROOT) == source, '계산 도중 모드 코드가 바뀌었습니다.')
    data.update(source=source, seconds=round(time.perf_counter()-start, 3))
    return data
