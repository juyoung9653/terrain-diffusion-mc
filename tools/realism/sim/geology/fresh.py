"""Build an unsaved profile-6 block volume from a model window. No saved-world fallback."""
from __future__ import annotations

import io
import math
from contextlib import nullcontext
from pathlib import Path
import struct
import subprocess
import tempfile

import numpy as np

from tools.realism.atlas.voxels import nearest
from tools.realism.sim.geology.run import PIPELINE, SOURCES, java_bin, sha256

HERE = Path(__file__).resolve().parent
ECOLOGY = PIPELINE.parent / "world/ecology"
SOURCE_FILES = (*SOURCES, HERE / "SeedBlocks.java", HERE / "SeedSurface.java", HERE / "PlacementRandom.java",
                HERE / "SedimentDisks.java",
                *(PIPELINE / f"{name}.java" for name in
                  ("EcologyClassifier", "WetlandEcology", "ShoreClassifier", "TerralithBiomeClassifier", "FastNoiseLite")),
                *(ECOLOGY / f"{name}.java" for name in
                  ("FeatureEcologyMath", "CliffProfile", "Hillslope", "SlopeDeposits", "GlacialSurface",
                   "CoastalSubstrate", "CanopyPolicy", "StandClimate")))
CLIMATE = ("treeCover", "temperature", "moisture", "slope", "wetness", "marineInfluence", "snowRetention")
TRACE = ("erosion", "sediment", "coarse", "slide", "glacier", "upstreamX", "upstreamZ")
KINDS = {"dry", "wetland", "lake", "lake_bank", "river", "bank", "ocean"}
LOW = -64
CELL = struct.Struct(">6h15fid?")


def _surface_biomes(field, pad, *, above=False):
    """Use the biome at the solid cap for soils and at the first water block for disks."""
    n = field["size"]
    x0, z0 = field["x0"], field["z0"]
    idx = np.flatnonzero([w is not None for w in field["water"]]) if above else np.arange(n*n)
    if not len(idx):
        return idx
    y = np.asarray(field["ground"])[idx] + 1 if above else field["ground"]
    qx, _, qz = 4 * nearest(int(field["seed"]), x0 + idx % n, y, z0 + idx // n)
    u, v = qx - x0, qz - z0
    # The winning quart can be across the edge of this window. Read the
    # actual neighbour even for the outer chunk used by vegetation.
    if "haloBiomeIds" in field:
        width = n + 2*pad
        if len(field["haloBiomeIds"]) != width*width:
            raise ValueError("주변 바이옴의 크기가 맞지 않습니다.")
        owners = np.asarray(field["haloBiomeIds"]).reshape(width, width)
        if (not np.array_equal(owners[pad:pad+n, pad:pad+n].ravel(), field["biomeIds"])
                or min(u.min(), v.min()) < -pad or max(u.max(), v.max()) >= n + pad):
            raise ValueError("주변 바이옴과 계산할 지형 범위가 맞지 않습니다.")
        return owners[v + pad, u + pad]
    # Older snapshots only exported climate labels within the window.
    sample = np.where((u >= 0) & (v >= 0) & (u < n) & (v < n), u + n*v, idx)
    return np.asarray(field["biomeIds"])[sample]


def _pack(field):
    n = field["size"]
    if type(n) is not int or n < 1 or field.get("scale", 1) != 1 or field.get("naturalProfile", 6) != 6:
        raise ValueError("새 지층 계산에는 배율 1과 설정 6의 지형이 필요합니다.")
    area = n*n
    climate = [field["climate"][k] for k in CLIMATE]
    trace = [field["trace"][k] for k in TRACE]
    planes = [field[k] for k in ("original", "ground", "water", "waterKind", "seal", "meters",
                                 "biomeIds", "terrainBiomeIds", "groundwaterDepth", "lakeDelta",
                                 "bedPatch", "bed", "sediment")]
    if any(len(p) != area for p in (*planes, *climate, *trace)):
        raise ValueError("지층과 물길의 입력 범위가 다릅니다.")
    heights = field.get("haloMeters", field["meters"])
    shores = field.get("haloTerrainBiomeIds", field["terrainBiomeIds"])
    width = math.isqrt(len(heights))
    pad = (width-n)//2
    if len(shores) != len(heights) or width**2 != len(heights) or pad < 0 or n + 2*pad != width:
        raise ValueError("주변 지형과 해안 자료의 크기가 맞지 않습니다.")
    stream = io.BytesIO()
    tile_size = field.get("metrics", {}).get("terrainTileSize", 256)
    if type(tile_size) is not int or not 1 <= tile_size <= 4096:
        raise ValueError("기준 지형의 크기가 잘못됐습니다.")
    stream.write(struct.pack(">q5i", int(field["seed"]), field["x0"], field["z0"], n, pad, tile_size))
    for plane, key in ((heights, "meters"), (shores, "terrainBiomeIds")):
        grid = np.asarray(plane).reshape(width, width)
        if (not np.array_equal(grid[pad:pad+n, pad:pad+n].ravel(), field[key])
                or not np.array_equal(grid, grid.astype(">i2"))):
            raise ValueError(f"주변 자료의 중앙과 입력이 다르거나 값이 잘못됐습니다. ({key})")
        stream.write(grid.astype(">i2").tobytes())
    # The wetland table precedes channel carving. Older exports only retain
    # visible pools, so never infer a missing wetland from a river's water Y.
    levels = field.get("haloWetlandWaterLevels")
    if levels is None:
        levels = [0] * (width*width)
        for i, kind in enumerate(field["waterKind"]):
            if kind == "wetland" and field["water"][i] is not None:
                levels[(i//n + pad)*width + i%n + pad] = field["water"][i] + 1
    if len(levels) != width*width or not all(0 <= level <= 400 for level in levels):
        raise ValueError("습지 수위와 기준 지형의 범위가 다릅니다.")
    stream.write(np.asarray(levels, dtype=">i2").tobytes())
    owners = _surface_biomes(field, pad)
    # Only the three wetland biomes in the independent palette omit the
    # vanilla sand and gravel disks. All of them still have the clay pass.
    wetland = iter(np.isin(_surface_biomes(field, pad, above=True), (20, 21, 22)))
    for i in range(area):
        old, y, water = field["original"][i], field["ground"][i], field["water"][i]
        kind, seal = field["waterKind"][i], field["seal"][i]
        if (kind not in KINDS or not -58 <= old <= 399 or not -58 <= y <= 399
                or (water is None) != (kind in {"dry", "bank", "lake_bank"})
                or (water is not None and not y < water <= 399)
                or (kind == "dry" and y != old)
                or (kind in {"wetland", "ocean"} and y != old and (y < old or seal is None))):
            raise ValueError(f"지면과 수면 또는 물길 종류를 확인하세요. (열 {i})")
        values = [p[i] for p in (*climate, *trace)] + [field["groundwaterDepth"][i]]
        patch = field["bedPatch"][i]
        if not all(map(math.isfinite, [*values, patch])):
            raise ValueError(f"기후나 지층 입력이 잘못됐습니다. (열 {i})")
        stream.write(CELL.pack(old, y, LOW-1 if water is None else water,
                               min(old, y) if seal is None else max(LOW, min(seal, y)),
                               owners[i], field["biomeIds"][i], *values, field["lakeDelta"][i], patch,
                               water is not None and bool(next(wetland))))
        for s in (kind, field["sediment"][i] or "", (field["bed"][i] or "").removeprefix("minecraft:")):
            encoded = s.encode("ascii")
            stream.write(struct.pack(">H", len(encoded)) + encoded)
    return stream.getvalue()


def _generate(payload, *, classes=None):
    java = java_bin()
    folder = tempfile.TemporaryDirectory(prefix="td-seed-geology-") if classes is None else nullcontext(classes)
    with folder as work:
        if classes is None:
            subprocess.run([java / "javac", "-source", "21", "-target", "21", "-proc:none",
                            "-encoding", "UTF-8", "-d", work, *SOURCE_FILES], check=True)
        return subprocess.run([java / "java", "-cp", work,
                               "com.github.xandergos.terraindiffusionmc.world.ecology.SeedBlocks"],
                              input=payload, stdout=subprocess.PIPE, check=True).stdout


def _decode(field, data, *, margin=0):
    n = field["size"]
    area = n*n
    top = np.frombuffer(data, dtype=[("y", ">i2"), ("snow", "u1")], count=area)
    ground = top["y"].astype(np.int32)
    snow = top["snow"]
    end = data.index(b"\n", 3*area)
    names = data[3*area:end].decode("ascii").split()
    palette = [name if ":" in name else f"minecraft:{name}" for name in names]
    blocks = np.frombuffer(data, dtype=np.uint8, offset=end+1).reshape(-1, area)
    if (not names or names[0] != "air" or int(blocks.max()) >= len(names)
            or ground.min() < LOW or ground.max() >= LOW + len(blocks) or snow.max() > 8):
        raise ValueError("지층 블록이나 높이 범위가 잘못됐습니다.")
    surface = [palette[k] for k in blocks[ground-LOW, np.arange(area)]]
    if any(name in {"minecraft:air", "minecraft:water", "minecraft:snow"} for name in surface):
        raise ValueError("지면 위치에 고체 블록이 없습니다.")
    # Measure the displayed region only. The buffer used by neighbouring
    # features must not select the cave camera or inflate snow counts.
    visible = np.s_[margin:n-margin, margin:n-margin]
    heights = ground.reshape(n, n)[visible]
    volume = blocks.reshape(-1, n, n)
    water = names.index("water") if "water" in names else -1
    holes, pools = [], []
    for row, plane in enumerate(volume):
        plane = plane[visible]
        buried = heights > LOW + row
        holes.append(int(np.count_nonzero(buried & (plane == 0))))
        pools.append(int(np.count_nonzero(buried & (plane == water))))
    count = np.add(holes, pools)
    cut = LOW + int(count.argmax()) if count.max() else max(LOW, min(-32, int(heights.min())-1))
    metrics = dict(caveAir=sum(holes), caveWater=sum(pools), cutCells=int(count[cut-LOW]),
                   snowColumns=int(np.count_nonzero(snow.reshape(n, n)[visible])),
                   sourceSha256={p.name: sha256(p) for p in SOURCE_FILES})
    return dict(surface=surface, ground=ground.tolist(), snow=snow.tolist(), palette=palette,
                low=LOW, cut=cut, blocks=volume.astype(np.uint16), metrics=metrics)


def generate(field: dict, *, classes: Path | None = None, stage=None, margin: int = 0) -> dict:
    """Return the full (Y,Z,X) buffer. Only the cave cut and statistics exclude margin."""
    if type(margin) is not int or margin not in (0, 16) or field["size"] <= 2 * margin:
        raise ValueError("주변 범위를 제외한 지층의 크기를 확인하세요.")
    payload = _pack(field)
    data = stage("BLOCKS", payload) if stage else _generate(payload, classes=classes)
    return _decode(field, data, margin=margin)
