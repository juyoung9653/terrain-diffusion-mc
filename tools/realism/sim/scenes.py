"""Convert calculated heights and sparse block samples to shared atlas volumes (Y, Z, X)."""
from __future__ import annotations

from functools import lru_cache

import numpy as np

from tools.realism.atlas.voxels import NAMES, Palette, encode, nearest
from tools.realism.preview import relief
from tools.realism.preview.blocks import SavedWorld, read_chunk, require

WATER = {'lake': ('작은 호수', 1558, -148), 'river': ('강 끝', 1956, 0),
         'bend': ('강줄기', 2560, 216), 'forest': ('숲 가장자리', 1615, 190)}
TERRAIN = {'peaks': '설산', 'coast': '해안 절벽', 'winter': '겨울 숲 비탈', 'basin': '분지'}
GROUPS = {'water': '강과 호수', 'terrain': '지형', 'geology': '지층과 동굴', 'forest': '숲과 바이옴'}


def terrain(size, erosion):
    result = relief.replay(profile=6, settings=(erosion, *relief.DEFAULT[1:]))
    sites = {}
    for key, row in result['sites'].items():
        require(row['covered'] == relief.WIDTH ** 2, '지형 실험의 주변 입력이 부족합니다.')
        pad = (relief.WIDTH - size) // 2

        def crop(field):
            data = np.asarray(row[field]).reshape(relief.WIDTH, relief.WIDTH)
            return data[pad:pad+size, pad:pad+size].ravel().tolist()

        sites[key] = dict(x=row['x0'] + pad, z=row['z0'] + pad,
                          original=crop('rawY'), ground=crop('groundY'), title=TERRAIN[key])
    return dict(sites=sites, checks=[], metrics=result['seconds'], inputs=result['surveys'])


def heights(ground, water, low, high, palette):
    """Schematic fill below calculated floors. This is not a lithology prediction."""
    h = np.array(ground)
    layers = np.arange(low, high + 1)[:, None]
    # A 512-block window can hold over 120 million cells. Keep this a 16-bit volume.
    volume = np.where(layers <= h, np.uint16(palette.code('sim:ground')), np.uint16(0))
    volume[layers == h] = palette.code('sim:surface')
    if water is not None:
        top = np.array([v if v is not None else low - 1 for v in water])
        volume[(layers > h) & (layers <= top)] = palette.code('sim:water')
    return volume


def sparse(rows, n, low, high, palette):
    volume = np.zeros((high - low + 1, n*n), dtype=np.uint16)
    for index, y, name in rows:
        if not (0 <= index < n*n and low <= y <= high):
            raise ValueError('표시 범위 밖의 블록입니다.')
        if name not in ('minecraft:air', 'minecraft:cave_air', 'minecraft:void_air'):
            volume[y-low, index] = palette.code(name, '8' if name == 'minecraft:snow' else '')
    return volume


def pack(title, x, z, n, low, frames, labels, description, *, focus=None, cut=None, cave=False):
    """All sides use the same crop, even if the selected block disappears."""
    require(len(frames) == len(labels) >= 2, '비교 화면 이름을 확인하세요.')
    high = low + frames[0].shape[0] - 1
    require(all(f.shape == (high-low+1, n*n) for f in frames), '양쪽 비교 범위가 다릅니다.')
    cx, cz = (focus[0], focus[2]) if focus else (x+n//2, z+n//2)
    require(x <= cx < x+n and z <= cz < z+n, '기준점이 화면 범위를 벗어났습니다.')
    i = (cz-z)*n + cx-x
    floors = []
    for f in frames:
        ys = np.flatnonzero(f[:, i])
        floors.append(int(ys[-1])+low if len(ys) else None)
    y = focus[1] if focus else next((v for v in floors if v is not None), low)
    return dict(title=title, size=n, x0=x, z0=z, y0=low, y1=high, x=cx, z=cz,
                floors=[y if v is None or focus else v for v in floors],
                cut=high if cut is None else min(max(cut, low), high), cave=cave,
                data=[encode(f) for f in frames], labels=labels, description=description)


class Scenes:
    def __init__(self, reference):
        self.reference = reference
        self.reader = SavedWorld(reference.path / 'world')
        self.palette = Palette()
        self.chunk = lru_cache(maxsize=40)(lambda x, z: read_chunk(self.reader, x, z))
        self.output = {}
        self.notes = []

    def saved(self, x, z, n, low, high):
        """Only read complete sections in the visible interval. Keep their actual palette."""
        result = np.zeros((high-low+1, n, n), dtype=np.uint16)
        for cx in range(x//16, (x+n-1)//16+1):
            for cz in range(z//16, (z+n-1)//16+1):
                tile = self.chunk(cx, cz)
                left, right = max(x, 16*cx), min(x+n, 16*cx+16)
                top, bottom = max(z, 16*cz), min(z+n, 16*cz+16)
                for sy in range(low//16, high//16+1):
                    section = tile.sections[sy]
                    ids = [self.palette.code(name, str(snow) if snow else 'bottom' if slab else '')
                           for name, snow, slab in zip(section.blocks, section.snow, section.half, strict=True)]
                    start, end = max(low, sy*16), min(high+1, sy*16+16)
                    cells = np.asarray(ids, dtype=np.uint16)[section.block_values].reshape(16, 16, 16)
                    result[start-low:end-low, top-z:bottom-z, left-x:right-x] = cells[
                        start-sy*16:end-sy*16, top-cz*16:bottom-cz*16, left-cx*16:right-cx*16]
        return result.reshape(high-low+1, n*n)

    def landscape(self, group, key, row, n, centers, erosion):
        water = row.get('water')
        ground, raw = row['ground'], row['original']
        require(len(raw) == len(ground) == n*n, '고도 자료 크기를 확인하세요.')
        low = min(min(raw), min(ground)) - 3
        high = max(max(raw), max(ground))
        if group == 'water':
            require(len(water) == n*n, '수면 자료 크기를 확인하세요.')
            high = max(high, max((v for v in water if v is not None), default=low)) + 12
            x, z = (c-n//2 for c in centers[key])
            title = WATER[key][0] if key in WATER else '지정 좌표'
            labels = ['물길 전', '물길 계산']
            description = ('물을 끄면 예측한 강바닥 재료가 보입니다. 단단한 받침을 가정했습니다. '
                           '호수와 재료 미분류 구간은 지면 색을 씁니다. 마른 둑 보정과 식생은 제외했습니다.')
        else:
            x, z, title = row['x'], row['z'], row['title']
            labels = ['보정 전', '보정 후']
            description = (f'설정 3 시험에서 산맥을 만든 직후의 입력에 설정 6 지형 보정을 적용했습니다. '
                           f'침식 배율 {erosion:g}배입니다. 강·바다·습지와 식생을 넣기 전의 높이입니다.')
        frames = [heights(raw, None, low, high, self.palette),
                  heights(ground, water, low, high, self.palette)]
        if group == 'water':
            for i, name in enumerate(row.get('bed', [])):
                if name:
                    frames[1][ground[i]-low, i] = self.palette.code(name)
            try:
                recorded = self.saved(x, z, n, low, high)
            except ValueError as exc:
                if not str(exc).startswith(('Missing region', 'Bad allocation', 'Expected FULL')):
                    raise
                self.notes.append(f'{title}의 완성 청크가 부족해 저장 블록 보기는 생략했습니다.')
            else:
                frames.append(recorded)
                labels.append('저장 블록')
                description += ' 저장 블록은 같은 범위의 실제 시험 월드입니다.'
        focus = None
        if group == 'water':
            i = n//2 * n + n//2
            focus = (centers[key][0], water[i] if water[i] is not None else ground[i], centers[key][1])
        return pack(title, x, z, n, low, frames, labels, description, focus=focus)

    def blocks(self, group, row, density):
        n = row['size']
        frames = [row['before'], row['after'], *row.get('variants', {}).values()]
        labels = ['저장 블록', f'{density:g}배 예측' if group == 'forest' else '규칙 예측',
                  *row.get('variants', {})]
        low = min(y for frame in frames for _, y, _ in frame)
        high = max(y for frame in frames for _, y, _ in frame)
        volumes = [sparse(frame, n, low, high, self.palette) for frame in frames]
        scene = pack(row['title'], row['x'], row['z'], n, low, volumes, labels, row['description'],
                     focus=row.get('focus'), cave=row.get('cave', False), cut=row.get('cut'))
        return scene

    def biomes(self, scene, row):
        # Compare column-scale climate candidates to the game's nearest saved
        # biome cells. 0 is an unclassified ocean/shore, not an observed biome.
        n = row['size']
        predicted = row['biomeIds']
        require(len(predicted) == len(row['surface']) == n*n, '바이옴 배열 크기가 다릅니다.')
        columns = np.arange(n*n)
        cells = nearest(int(self.reference.info['seed']), row['x'] + columns % n,
                        np.array(row['surface']), row['z'] + columns // n)
        codes = [''] + ['terrain-diffusion-mc:ecology/' + k for k in row['biomeNames']]
        labels = {k: v for k, v, _ in NAMES}
        observed, total, changed = [], 0, 0
        for guess, (qx, qy, qz) in zip(predicted, cells.T.tolist(), strict=True):
            key = self.chunk(qx//4, qz//4).biome(qx%4*4, qy*4, qz%4*4)
            require(key, '표본의 바이옴 기록이 없습니다.')
            if key not in codes:
                codes.append(key)
            observed.append(codes.index(key))
            if guess:
                total += 1
                changed += codes[guess] != key
        scene.update(biomeIds=predicted, observed=observed,
                     biomeNames=['미분류'] + [labels.get(k, k) for k in codes[1:]])
        return dict(name=row['title']+' · 육지 바이옴', kind='prediction', total=total, different=changed)

    def add(self, group, result, args, centers):
        for key, row in result['sites'].items():
            if group in ('water', 'terrain'):
                scene = self.landscape(group, key, row, args.size, centers, args.erosion)
            else:
                scene = self.blocks(group, row, args.density)
                if 'biomeIds' in row:
                    result['checks'].append(self.biomes(scene, row))
            scene.update(group=group, kind=row.get('kind', 'height'))
            self.output[key if key.startswith(group+'_') else group+'_'+key] = scene
