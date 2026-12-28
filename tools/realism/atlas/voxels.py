"""Pair saved ground columns and open cave floors. Axis order inside arrays is Y, Z, X."""
from __future__ import annotations

import base64
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
import hashlib
import struct

import numpy as np

from tools.realism.biome_census import chunks
from tools.realism.evidence.scan import AIR, WET, terrain
from tools.realism.preview.blocks import SavedWorld, read_chunk, require

TD = 'terrain-diffusion-mc:'
MP = 'minecraft:'
LAND = dict(temperate_forest='온대 숲', temperate_woodland='온대 성긴 숲', temperate_grassland='온대 초원',
            temperate_rainforest='온대 우림', montane_forest='산지 숲', boreal_forest='북방 숲',
            boreal_woodland='북방 성긴 숲', snowy_boreal_forest='눈 덮인 북방 숲',
            snowy_boreal_woodland='눈 덮인 북방 성긴 숲', cold_grassland='한랭 초원', steppe='스텝',
            snowy_tundra='눈 덮인 툰드라', alpine_tundra='고산 툰드라', glacial_highlands='빙하 고원',
            tropical_forest='열대 숲', tropical_woodland='열대 성긴 숲', dry_woodland='건조한 성긴 숲',
            dry_grassland='건조 초원', desert='사막', freshwater_swamp='민물 늪', mangrove_swamp='맹그로브 늪',
            reed_marsh='갈대 습지', riparian_forest='강변 숲')
SEA = dict(beach='해변', snowy_beach='눈 덮인 해변', stony_shore='돌 해안', warm_ocean='따뜻한 바다',
           lukewarm_ocean='미지근한 바다', ocean='바다', cold_ocean='차가운 바다', frozen_ocean='얼어붙은 바다',
           deep_lukewarm_ocean='깊고 미지근한 바다', deep_ocean='깊은 바다', deep_cold_ocean='깊고 차가운 바다',
           deep_frozen_ocean='깊고 얼어붙은 바다')
CAVE = dict(stone_gallery='암반 동굴', ice='얼음 동굴', evaporite='증발암 동굴', sulfur='유황 동굴',
            fungal='버섯 동굴', aquifer='지하수 동굴')
VANILLA_CAVES = dict(lush_caves='무성한 동굴', dripstone_caves='점적석 동굴', deep_dark='깊은 어둠')
NAMES = [('', '미관측', -1)]
for ns, group, kind in [(TD + 'ecology/', LAND, 0), (MP, SEA, 1), (TD + 'cave/', CAVE, 2), (MP, VANILLA_CAVES, 2)]:
    NAMES.extend((ns + k, v, kind) for k, v in group.items())
IDS = {k: i for i, (k, _, _) in enumerate(NAMES)}
assert len(IDS) == 45
FIRST_CAVE = 1 + len(LAND) + len(SEA)

# Solid cave minerals and sculk can themselves be the chamber floor.
CAVE_FLOOR = {'minecraft:sculk', 'minecraft:amethyst_block', 'minecraft:budding_amethyst'}
OPEN = AIR | {'minecraft:water', 'minecraft:bubble_column'}


class Palette:
    """Assign one 16-bit block identifier across all pairs in this export."""

    def __init__(self):
        self.blocks = []
        self.codes = {}
        self.solid = np.zeros(65536, dtype=bool)
        self.open = np.zeros(65536, dtype=bool)
        self.tree = np.zeros(65536, dtype=bool)
        self.code('minecraft:air')

    def code(self, name, shape=''):
        key = (name, shape)
        if key not in self.codes:
            index = len(self.blocks)
            require(index < len(self.solid), '블록 종류가 너무 많습니다.')
            self.blocks.append(key)
            self.codes[key] = index
            self.solid[index] = (terrain(name) and name not in WET and name != 'minecraft:lava') or name in CAVE_FLOOR
            self.open[index] = name in OPEN
            self.tree[index] = name.endswith(('_leaves', '_wood', '_log'))
        return self.codes[key]

    def decode(self, chunk, low, height):
        """Use the same palette, snow and slab information as the paired profile viewer."""
        blocks = np.empty((height, 16, 16), dtype=np.uint16)
        biomes = np.empty((height // 4, 4, 4), dtype=np.uint16)
        for offset in range(0, height, 16):
            section = chunk.sections.get((low + offset) // 16)
            require(section is not None, '저장한 청크의 높이 구간이 비어 있습니다.')
            shapes = [str(n) if n else 'bottom' if slab else ''
                      for n, slab in zip(section.snow, section.half, strict=True)]
            keys = [self.code(k, shape) for k, shape in zip(section.blocks, shapes, strict=True)]
            blocks[offset:offset + 16] = np.asarray(keys, dtype=np.uint16)[section.block_values].reshape(16, 16, 16)
            q = offset // 4
            codes = np.array([IDS[k] for k in section.biomes], dtype=np.uint16)
            biomes[q:q + 4] = codes[section.biome_values].reshape(4, 4, 4)
        return blocks, biomes


@dataclass
class Sample:
    quart: np.ndarray
    surface: np.ndarray
    openings: np.ndarray
    material: np.ndarray
    headroom: np.ndarray


def sample(blocks, quart, palette):
    """Keep the surface and each solid-to-open transition below a roof, even under water."""
    floor = palette.solid[blocks]
    surface = len(blocks) - 1 - np.argmax(floor[::-1], axis=0)
    surface[~floor.any(axis=0)] = -1
    free = palette.open[blocks]
    underground = np.arange(1, len(blocks))[:, None, None] < surface
    openings = np.flatnonzero(floor[:-1] & free[1:] & underground)
    z, x = np.nonzero(surface >= 0)
    y = surface[z, x]
    cy, cz, cx = np.unravel_index(openings, blocks.shape)
    index = np.r_[y, cy][:, None] + np.arange(1, 10)
    above = blocks[index.clip(max=len(blocks) - 1), np.r_[z, cz][:, None], np.r_[x, cx][:, None]]
    # Prefer an unoccluded surface or a spacious cave. Do not count rock as air.
    headroom = np.logical_and.accumulate(palette.open[above], axis=1).sum(axis=1)
    headroom[:len(y)] = ~palette.tree[above[:len(y)]].any(axis=1)
    material = blocks[np.r_[y, cy], np.r_[z, cz], np.r_[x, cx]]
    return Sample(quart, surface, openings, material, headroom)


class Survey:
    """Retain short lists of positions. Decode full volumes only for selected scenes."""

    def __init__(self, run, palette):
        self.reader = SavedWorld(run.path / 'world')
        self.palette = palette
        self.low = run.info['minY']
        self.height = run.info['height']
        self.seed = int(run.info['seed'])
        self.samples = {}
        self.read = lru_cache(maxsize=12)(self._read)
        expected = {(r['cx'], r['cz']): r['quartBiomes'] for r in run.row.get('surveyMeasurements', [])}
        require('surveyMeasurements' not in run.row or expected.keys() == run.ticked,
                '100틱 조사 지점이 누락됐습니다.')
        for pos, chunk in chunks(self.reader):
            if chunk is None:
                continue
            blocks, quart = palette.decode(chunk, self.low, self.height)
            if pos in expected:
                counts = Counter(NAMES[k][0] for k in quart.ravel())
                require(counts == expected[pos], f'재시작 뒤 저장된 바이옴이 다릅니다. {pos}')
            self.samples[pos] = sample(blocks, quart, palette)
        require(run.ticked <= self.samples.keys(), '측정한 청크 중 완전히 저장되지 않은 곳이 있습니다.')

    def _read(self, cx, cz):
        chunk = read_chunk(self.reader, cx, cz)
        return self.palette.decode(chunk, self.low, self.height)[0]

    def labels(self, cx, cz, cells):
        """Map selected quart coordinates to the saved cells, never extending a missing chunk."""
        grid = np.zeros((self.height // 4, 12, 12), dtype=np.uint16)
        for i in range(3):
            for j in range(3):
                neighbour = self.samples.get((cx + i - 1, cz + j - 1))
                if neighbour is not None:
                    grid[:, 4*j:4*j+4, 4*i:4*i+4] = neighbour.quart
        x, y, z = cells
        # LevelChunk clamps the vertical quart at the dimension limits.
        return grid[(y - self.low // 4).clip(0, len(grid) - 1), z - 4*cz + 4, x - 4*cx + 4]

    def volume(self, x0, z0, width, low, high):
        """Clip to complete chunks. No guessed cells or extra lighting sections."""
        result = np.empty((high - low + 1, width, width), np.uint16)
        for cx in range(x0 // 16, (x0 + width - 1) // 16 + 1):
            for cz in range(z0 // 16, (z0 + width - 1) // 16 + 1):
                left, right = max(cx*16, x0), min(cx*16 + 16, x0 + width)
                top, bottom = max(cz*16, z0), min(cz*16 + 16, z0 + width)
                blocks = self.read(cx, cz)
                result[:, top-z0:bottom-z0, left-x0:right-x0] = blocks[
                    low-self.low:high-self.low+1, top-cz*16:bottom-cz*16, left-cx*16:right-cx*16]
        return result


def nearest(seed, x, y, z):
    """Java 1.21.1 BiomeManager selects the closest of eight jittered 4×4×4 cells."""
    zoom = int.from_bytes(hashlib.sha256(struct.pack('<q', seed)).digest()[:8], 'little')
    xyz = np.stack([x, y, z]).astype(np.int64) - 2
    base = xyz // 4
    best = np.full(len(x), np.inf)
    selected = np.empty_like(base)

    def step(a, b):
        # uint64 wraparound reproduces the game's signed long arithmetic.
        return a * (a * np.uint64(6364136223846793005) + np.uint64(1442695040888963407)) + b

    for i in range(8):
        cell = base + np.array([i >> 2, (i >> 1) & 1, i & 1])[:, None]
        state = np.full(len(x), zoom, np.uint64)
        for axis in (0, 1, 2) * 2:
            state = step(state, cell[axis].astype(np.uint64))
        terms = []
        for axis in range(3):
            jitter = (((state >> 24) % 1024).astype(float) / 1024 - .5) * .9
            terms.append((xyz[axis] * .25 - cell[axis] + jitter) ** 2)
            state = step(state, np.uint64(zoom))
        distance = terms[2] + terms[1] + terms[0]
        better = distance < best
        selected[:, better] = cell[:, better]
        best = np.minimum(best, distance)
    return selected


def encode(volume):
    """Consecutive palette IDs, ordered by Y, then Z, then X. Split long runs at 65535."""
    flat = volume.ravel()
    starts = np.r_[0, np.flatnonzero(flat[1:] != flat[:-1]) + 1]
    if len(flat) > 65535:
        starts = np.union1d(starts, np.arange(0, len(flat), 65535))
    runs = np.diff(np.r_[starts, len(flat)])
    pairs = np.stack((flat[starts], runs), axis=-1).astype('<u2')
    return base64.b64encode(pairs.tobytes()).decode('ascii')
