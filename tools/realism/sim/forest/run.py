"""Replay vegetation in two forest windows of a closed profile-6 save."""
from __future__ import annotations

import gzip
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile

from tools.realism.evidence.lake_extent import HEADER, Heights, digest, require
from tools.realism.preview import forest
from tools.realism.preview.profile_blocks import INVISIBLE, SITES, SavedWorld, _extract, read_chunk
from tools.realism.terrain.run import java_bin
from tools.river_planner.surface.verify_saved import receipt

TITLES = {"winter": "겨울 숲", "basin": "분지 숲"}
JAVA = Path(__file__).with_name("ForestReplay.java")


class ForestHeights(Heights):
    """Same tile layout and validation as Heights, with a profile 6 river marker."""

    def __init__(self, world, data):
        self.folder = world / "data/terrain_diffusion_surface_rivers"
        marker = (self.folder / "infinite.bin.gz").read_bytes()
        self.marker_hash = digest(marker)
        self.header = HEADER.unpack(gzip.decompress(marker))
        underground = self.header[4]
        require(self.header == (0x54445349, data["version"], data["seed"], 1, underground,
                                30, 6, 256, 32, 512, 1024, 0, 0) and underground in (1, 2),
                "저장된 높이의 시드 또는 지형 설정이 다릅니다.")
        self.tiles, self.hashes = {}, {}


def _climate(stream, manifest):
    plan = json.loads((forest.CLIMATE / "plan.json").read_bytes())
    capture = json.loads((forest.CLIMATE / "run.json").read_bytes())
    coarse = plan["coarse"][0]
    key = coarse["name"] + "-3.f32"
    raw = (forest.CLIMATE / key).read_bytes()
    require(int(plan["seed"]) == manifest["seed"] and digest(raw) == capture["results"][key]
            and len(raw) == 16 * coarse["size"] ** 2 and capture["models"]
            and all(manifest["sha256"].get("terrain-diffusion-models/" + k) == v
                    for k, v in capture["models"].items()), "기후 자료의 시드 또는 모델이 다릅니다.")
    stream.write(struct.pack(">qiii", manifest["seed"], coarse["x"], coarse["z"], coarse["size"]))
    stream.write(raw)
    forest.tree_dimensions(stream)
    return digest(raw)


def _window(stream, reader, tiles, name, n):
    x, z = SITES[name]
    x0, z0 = (x - n // 2) // 16 * 16, (z - n // 2) // 16 * 16
    chunks = {(cx, cz): read_chunk(reader, cx, cz)
              for cz in range(z0 // 16, (z0 + n) // 16)
              for cx in range(x0 // 16, (x0 + n) // 16)}
    palette = {}
    data = _extract(chunks, x0, z0, n, palette)
    blocks = list(palette)
    ground = data["ground"]
    top = ground.copy()
    base = [[i, y, blocks[data["material"][i]]] for i, y in enumerate(ground)]
    for i, y, b, _ in zip(*[iter(data["cliffBlocks"])] * 4, strict=True):
        if blocks[b] not in INVISIBLE:
            base.append([i, y, blocks[b]])
    for key in ("water", "waterBlocks"):
        for i, y, b in zip(*[iter(data[key])] * 3, strict=True):
            top[i] = max(top[i], y)
            base.append([i, y, blocks[b]])
    saved = [[i, y, blocks[b]] for key in ("logs", "leaves", "plants")
             for i, y, b in zip(*[iter(data[key])] * 3, strict=True)]
    soil = bytes(int(top[i] == y and not data["half"][i] and blocks[data["material"][i]] in forest.SOIL)
                 for i, y in enumerate(ground))
    stream.write(struct.pack(">4i", x0, z0, n, forest.PAD))
    forest.heights(stream, tiles, x0 - forest.PAD, z0 - forest.PAD, n + 2 * forest.PAD)
    stream.write(struct.pack(f">{n*n}h", *top))
    stream.write(soil)
    stream.write(bytes([1]) * (n*n))
    return dict(title=TITLES[name], x=x0, z=z0, size=n, kind="prediction", surface=ground,
                focus=[x, top[(z-z0)*n + x-x0] + 3, z], before=base + saved), base, saved, top


def sources(*, fresh=False):
    ecology = forest.COMMON / "world/ecology"
    files = [*forest.rules_files(), ecology / "ForestFloor.java", ecology / "PlantHabitat.java",
             ecology / "Understory.java", JAVA]
    if fresh:
        files.append(JAVA.parents[1] / "geology/PlacementRandom.java")
        files.append(JAVA.with_name("TreePlacement.java"))
        files.append(JAVA.with_name("FreshForest.java"))
    return files


def _result(output, files):
    # Avoid retaining a second copy of every plant row while parsing a large window.
    def lines():
        start = 0
        while start < len(output):
            end = output.find("\n", start)
            if end < 0:
                yield output[start:]
                return
            yield output[start:end].rstrip("\r")
            start = end + 1

    return lines(), digest(b"".join(f.read_bytes() for f in files))


def _simulate(tmp, source, densities, *, fresh=False, classes=None):
    files = sources(fresh=fresh)
    jdk = java_bin()
    if classes is None:
        # Avoid concurrent --release jobs opening and closing the JDK's ct.sym archive.
        subprocess.run([jdk / "javac", "-source", "21", "-target", "21", "-proc:none",
                        "-encoding", "UTF-8", "-cp", tmp, "-d", tmp, *files], check=True)
        classes = tmp
    cp = os.pathsep.join([str(classes), str(forest.ROOT / "common/src/main/resources")])
    output = subprocess.check_output([jdk / "java", "-ea", "-Xmx512m", "-cp", cp,
        "com.github.xandergos.terraindiffusionmc.world.ecology." + files[-1].stem,
        source, *map(str, densities)], encoding="utf-8")
    return _result(output, files)


def _coverage(rows):
    columns = {"줄기": set(), "나뭇잎": set(), "작은 식물": set()}
    for i, _, block in rows:
        key = "줄기" if block.endswith(("_log", "_wood", "mangrove_roots")) else (
            "나뭇잎" if block.endswith("_leaves") else "작은 식물")
        columns[key].add(i)
    return columns


def _plants(rows, name, top, *, n=None, margin=0):
    stats = json.loads(next(rows))
    require(stats["site"] == name and stats["phase"] == "after", "다른 숲의 예측 결과입니다.")
    plants, seen = [], set()
    for line in rows:
        if line == "end":
            return plants
        index, height, block = line.split()
        i, y = int(index), int(height)
        require(0 <= i < len(top) and y > top[i], "예측한 식물 위치가 지면이나 범위를 벗어났습니다.")
        if margin:
            z, x = divmod(i, n)
            if not (margin <= x < n-margin and margin <= z < n-margin):
                continue
            i = (z-margin)*(n-2*margin) + x-margin
        key = y*len(top)+i
        require(key not in seen, "예측한 식물 위치가 겹칩니다.")
        seen.add(key)
        plants.append([i, y, sys.intern("minecraft:" + block)])
    raise ValueError("식물 예측 결과가 중간에 끊겼습니다.")


def run(run_dir: Path, size: int, density: float = 1.0) -> dict:
    require(size in (32, 48, 64), "숲 크기는 32, 48, 64 중 하나여야 합니다.")
    require(0 <= density <= 2, "나무 밀도는 0~2배로 지정하세요.")
    density = float(density)
    densities = list(dict.fromkeys((density, 0.5, 1.0, 1.5)))
    raw = (run_dir / "input-manifest.json").read_bytes()
    manifest = json.loads(raw)
    data, _ = receipt(run_dir, "restart", digest(raw))
    require(data["seed"] == manifest["seed"] and data["scale"] == manifest["scale"] == 1
            and data["naturalProfile"] == manifest["naturalProfile"] == 6, "설정 6의 독립 월드가 필요합니다.")
    world = run_dir / "world"
    (world / "session.lock").read_bytes()
    reader, tiles = SavedWorld(world), ForestHeights(world, data)
    with tempfile.TemporaryDirectory(prefix="td-forest-replay-") as work:
        source = Path(work) / "forest.bin"
        with source.open("wb") as stream:
            climate_hash = _climate(stream, manifest)
            windows = {k: _window(stream, reader, tiles, k, size) for k in TITLES}
        require(reader.stable() and tiles.stable(), "숲을 읽는 동안 월드가 바뀌었습니다.")
        rows, rules_hash = _simulate(Path(work), source, densities)
    names = next(rows).split()
    sites, checks, coverage = {}, [], {}
    for name, (site, base, saved, top) in windows.items():
        ids = list(map(int, next(rows).split()))
        require(len(ids) == size**2 and all(0 <= i <= len(names) for i in ids), "바이옴 번호가 잘못되었습니다.")
        predicted = {d: _plants(rows, name, top) for d in densities}
        site.update(biomeIds=ids, biomeNames=names, after=base + predicted[density],
                    variants={f"{d:g}배": base + p for d, p in predicted.items() if d != density},
                    description="설정 6의 지면과 물, 같은 모델·시드의 설정 3 광역 기후로 나무·풀·꽃을 예측했습니다. "
                                "나무 모양과 그늘은 근사값이며 산사태·구조물·다른 모드의 식물은 재현하지 않습니다.")
        sites["forest_" + name] = site
        before, after = _coverage(saved), _coverage(predicted[density])
        for key in before:
            checks.append(dict(name=f"{site['title']} · {key} 유무", kind="prediction", total=size**2,
                               different=len(before[key] ^ after[key])))
        frames = {"saved": saved, **{str(d): p for d, p in predicted.items()}}
        coverage[name] = {k: {label: len(cols) for label, cols in _coverage(p).items()}
                          for k, p in frames.items()}
    require(next(rows, None) is None, "예상하지 않은 숲 결과가 남았습니다.")
    return dict(sites=sites, checks=checks, metrics=dict(density=density, coverage=coverage,
                climateSha256=climate_hash, rulesSha256=rules_hash, heightTiles=len(tiles.hashes)))
