"""Predict plants for a new profile-6 window using its computed climate and final soil."""
from __future__ import annotations

import io
import math
from pathlib import Path
import struct
import tempfile

import numpy as np

from tools.realism.atlas.voxels import LAND, SEA, nearest
from tools.realism.sim.forest.run import _coverage, _plants, _result, _simulate, forest, require, sources

# ShoreClassifier uses negative local IDs, independent of the ecology palette.
SHORES = {-1: SEA["beach"], -2: SEA["snowy_beach"], -3: SEA["stony_shore"], -4: "자갈 해변",
          -10: SEA["frozen_ocean"], -11: SEA["cold_ocean"], -12: SEA["ocean"],
          -13: SEA["lukewarm_ocean"], -14: SEA["warm_ocean"], -15: SEA["deep_frozen_ocean"],
          -16: SEA["deep_cold_ocean"], -17: SEA["deep_ocean"], -18: SEA["deep_lukewarm_ocean"]}
CLIMATE = ("treeCover", "temperature", "moisture", "slope", "wetness", "marineInfluence")
COLUMN = struct.Struct(">hhBBBB????9f")
WETLAND_SOIL = {"minecraft:" + k for k in ("grass_block", "dirt", "mud", "podzol", "coarse_dirt")}


def display_biomes(field: dict) -> tuple[list[int], list[str]]:
    """Combine the model's land, shore and ocean IDs without reclassifying river or lake beds."""
    land = field["biomeNames"]
    names = ["기타", *(LAND[k] for k in land), *SHORES.values()]
    coast = {key: i for i, key in enumerate(SHORES, len(land) + 1)}
    area = field["size"] ** 2
    require(len(field["biomeIds"]) == len(field["terrainBiomeIds"]) == area,
            "새 지형의 바이옴 수가 범위와 다릅니다.")
    ids = []
    for biome, terrain in zip(field["biomeIds"], field["terrainBiomeIds"]):
        require(0 <= biome <= len(land) and (terrain == 0 or terrain in coast), "알 수 없는 바이옴 번호입니다.")
        ids.append(coast[terrain] if terrain else biome)
    return ids, names


def _support(block, water, terrain, biome):
    # Flooded roots use a separate pass. The main sapling filter only sees dry ground.
    if water is not None or terrain or not biome:
        return 0
    if block in ("minecraft:sand", "minecraft:red_sand"):
        return 3
    if block == "minecraft:mud":
        return 2
    return int(block in forest.SOIL)


def _owners(field, top):
    """Use the game's jittered biome at plant height. Climate still comes from the actual column."""
    n, x, z = field["size"], field["x0"], field["z0"]
    i = np.arange(n*n)
    halo = "haloBiomeIds" in field
    if halo:
        width = math.isqrt(len(field["haloBiomeIds"]))
        pad = (width - n)//2
        require(width*width == len(field["haloBiomeIds"]) == len(field.get("haloTerrainBiomeIds", []))
                and pad >= 0 and n+2*pad == width, "주변 바이옴 자료의 크기가 맞지 않습니다.")
        land = np.asarray(field["haloBiomeIds"]).reshape(width, width)
        shores = np.asarray(field["haloTerrainBiomeIds"]).reshape(width, width)
        centre = np.s_[pad:pad+n, pad:pad+n]
        require(np.array_equal(land[centre].ravel(), field["biomeIds"])
                and np.array_equal(shores[centre].ravel(), field["terrainBiomeIds"]),
                "주변 바이옴 자료와 계산할 지형이 다릅니다.")
        ids = np.where(shores == 0, land, 0)
    else:
        ids = np.where(np.asarray(field["terrainBiomeIds"]) == 0, field["biomeIds"], 0)

    def sample(index, y):
        qx, _, qz = nearest(int(field["seed"]), x + index % n, y, z + index // n) * 4
        u, v = qx - x, qz - z
        if halo:
            require(min(u.min(), v.min()) >= -pad and max(u.max(), v.max()) < n+pad,
                    "식물 주변의 바이옴 자료가 부족합니다.")
            return ids[v+pad, u+pad]
        # Older captures do not record the biome outside the surface window.
        return ids[np.where((u >= 0) & (u < n) & (v >= 0) & (v < n), u + n*v, index)]

    air = sample(i, top+1)
    roots = air.copy()
    bed = np.asarray(field["ground"])
    submerged = i[(top > bed) & (top <= bed + 2)]
    if len(submerged):
        roots[submerged] = sample(submerged, bed[submerged]+1)
    return air, roots


def _write(stream, field, surface):
    seed = field["seed"]
    require(type(seed) in (int, str) and -(1 << 63) <= int(seed) < 1 << 63,
            "시드는 부호가 있는 64비트 정수여야 합니다.")
    x0, z0, n = field["x0"], field["z0"], field["size"]
    require(n > 0 and not (x0 % 16 or z0 % 16 or n % 16), "식물 계산 범위는 청크 경계에 맞춰야 합니다.")
    area = n*n
    weather = [field["climate"][k] for k in CLIMATE]
    slide = field.get("trace", {}).get("slide", [0.] * area)
    retention = field["climate"].get("snowRetention", [0.] * area)
    speed, kinds = field.get("flowSpeed", [-1.] * area), field.get("waterKind", ["dry"] * area)
    require(all(len(a) == area for a in [surface, field["ground"], field["water"], field["meters"],
            field["biomeIds"], field["terrainBiomeIds"], slide, retention, speed, kinds, *weather]),
            "숲 계산에 필요한 칸 수가 다릅니다.")
    height = field.get("haloMeters", field["meters"])
    stride = math.isqrt(len(height))
    pad = (stride - n)//2
    require(stride >= n and stride**2 == len(height) and n + 2*pad == stride,
            "주변 지형 높이의 범위가 맞지 않습니다.")
    stream.write(struct.pack(">qiii", int(seed), x0, z0, n))
    forest.tree_dimensions(stream)
    stream.write(struct.pack(f">i{len(height)}h", stride, *height))
    levels = field.get("haloWetlandWaterLevels", [0] * len(height))
    require(len(levels) == len(height), "주변 지형과 습지 수위의 범위가 다릅니다.")
    stream.write(struct.pack(f">{len(levels)}h", *levels))
    top = np.array([y if w is None else max(y, w) for y, w in zip(field["ground"], field["water"])])
    air, roots = _owners(field, top)
    for i, block in enumerate(surface):
        biome = field["biomeIds"][i]
        require(0 <= biome <= len(field["biomeNames"]), "바이옴 번호가 잘못되었습니다.")
        index = (i//n + pad)*stride + i%n + pad
        require(height[index] == field["meters"][i], "중앙과 주변의 지형 높이가 다릅니다.")
        y, water = field["ground"][i], field["water"][i]
        support = _support(block, water, field["terrainBiomeIds"][i], biome)
        values = [plane[i] for plane in weather] + [slide[i], speed[i], retention[i]]
        require(all(math.isfinite(v) for v in values), "숲 계산에 사용한 기후나 산사태 값이 잘못되었습니다.")
        stream.write(COLUMN.pack(top[i], top[i] - y, biome, support, air[i], roots[i], block in WETLAND_SOIL,
                                 kinds[i] == "river", block in ("minecraft:grass_block", "minecraft:dirt",
                                 "minecraft:coarse_dirt"), block in ("minecraft:grass_block", "minecraft:mycelium"),
                                 *values))
    return field["ground"]


def generate(field: dict, surface: list[str], density: float = 1., *, classes: Path | None = None,
             stage=None, margin: int = 0) -> dict:
    """Grow the entire window and keep only its centre, including overhanging branches."""
    n = field["size"]
    require(type(margin) is int and 0 <= margin*2 < n, "식물 계산의 바깥 범위가 잘못되었습니다.")
    require(0 <= density <= 2, "나무 밀도는 0~2배로 지정하세요.")
    density = float(density)
    densities = list(dict.fromkeys((density, .5, 1., 1.5)))
    if stage:
        stream = io.BytesIO()
        top = _write(stream, field, surface)
        output = stage("FOREST", stream.getvalue(), densities).decode("utf-8")
        rows, rules_hash = _result(output, sources(fresh=True))
    else:
        with tempfile.TemporaryDirectory(prefix="td-fresh-forest-") as work:
            source = Path(work) / "forest.bin"
            with source.open("wb") as stream:
                top = _write(stream, field, surface)
            rows, rules_hash = _simulate(Path(work), source, densities, fresh=True, classes=classes)
    require(next(rows).split() == list(field["biomeNames"]), "모델과 숲 계산의 바이옴 순서가 다릅니다.")
    frames = {d: _plants(rows, "fresh", top, n=n, margin=margin) for d in densities}
    require(next(rows, None) is None, "예상하지 않은 숲 결과가 남았습니다.")
    coverage = {str(d): {label: len(cols) for label, cols in _coverage(p).items()}
                for d, p in frames.items()}
    return dict(plants=frames[density], variants={f"{d:g}배": p for d, p in frames.items() if d != density},
                metrics=dict(density=density, coverage=coverage, rulesSha256=rules_hash))
