"""Compare saved FULL chunks with the current standalone Java geology rules.

The upper band keeps the first four blocks, ores and non-hosts from the save.
The two lower bands show the isolated TD model on an uncarved substrate. These
are predictions, not reconstructions of the full generator or release checks.
"""
from __future__ import annotations

from dataclasses import dataclass
import io
import json
from pathlib import Path
import struct
import subprocess
import tempfile

from tools.build_evidence import read_validation, sha256
from tools.realism.compare.profiles import world_path
from tools.realism.preview.blocks import AIR, SavedWorld, read_chunk, tops
from tools.realism.terrain.run import PIPELINE, java_bin

GEOLOGY = PIPELINE.parent / "world/geology"
SOURCES = (PIPELINE / "RealisticTerrain.java", PIPELINE / "RegionalStrata.java",
           GEOLOGY / "RockColumn.java", GEOLOGY / "GeologyModel.java",
           Path(__file__).with_name("GeologyReplay.java"))
HOSTS = {"minecraft:" + n for n in ("stone", "andesite", "granite", "tuff")}
WATER = "minecraft:water"


@dataclass(frozen=True)
class Band:
    key: str
    title: str
    x: int
    z: int
    cut: int | None
    height: int


# Hold the camera and vertical limits constant when experimenting with the rules.
BANDS = (Band("strata", "겨울 산의 지층", -7448, -2680, None, 25),
         Band("cave", "마른 동굴 통로", 1600, 176, 22, 12),
         Band("aquifer", "동굴의 지하수", 1640, 156, -31, 12))


def _fixture(run_dir):
    # Validate the historical result against its own receipt. A changed production
    # source is intentional here and is compiled separately for the prediction.
    evidence = run_dir / "validation-evidence.json"
    fingerprint = json.loads(evidence.read_bytes())["sourceFingerprint"]
    stamp = read_validation(evidence, fingerprint)["result"]
    manifest = json.loads((run_dir / "input-manifest.json").read_bytes())
    receipt = json.loads((run_dir / stamp["receipt"]).read_bytes())
    if (receipt["phase"] != "restart" or receipt["success"] is not True
            or not receipt["independentPalette"]
            or any(manifest[k] != receipt[k] for k in ("seed", "scale", "naturalProfile"))
            or manifest["scale"] != 1 or manifest["naturalProfile"] < 5
            or {row["minY"] for row in receipt["geology"]} != {-64}
            or any(m.lower().startswith(("create-", "excavatedvariants-")) for m in manifest["mods"])):
        raise ValueError("이 지층 비교는 기본 암석을 쓰는 독립 바이옴 설정 5 이상, 배율 1, 최저 Y -64에서 지원합니다.")
    config = "terrain-diffusion-models/world_pipeline_config.json"
    if sha256(run_dir / config) != manifest["sha256"][config]:
        raise ValueError("저장 당시와 지형 해상도 설정이 다릅니다.")
    resolution = json.loads((run_dir / config).read_bytes())["native_resolution"]
    world = world_path(run_dir / "world", manifest["naturalProfile"], manifest["seed"])
    return SavedWorld(world), receipt, resolution


def _columns(reader, band, size, cache):
    for i in range(size * size):
        x, z = band.x - size // 2 + i % size, band.z - size // 2 + i // size
        key = x // 16, z // 16
        if key not in cache:
            chunk = read_chunk(reader, *key)
            surface = tops(chunk)
            if chunk.min_y != -64 or len(surface) != 256:
                raise ValueError(f"지표 또는 지하 범위가 불완전한 청크 {key}")
            cache[key] = chunk, surface
        chunk, surface = cache[key]
        ground = surface[(x & 15) + 16 * (z & 15)][0]
        top = ground if band.cut is None else band.cut
        if any(sy not in chunk.sections for sy in range((top - band.height + 1) // 16, top // 16 + 1)):
            raise ValueError(f"저장된 지층이 없는 청크 {key}")
        yield ground, top, [chunk.block(x & 15, top - dy, z & 15) for dy in range(band.height)]


def _predict(data):
    java = java_bin()
    with tempfile.TemporaryDirectory(prefix="td-geology-sim-") as classes:
        # The local JDK 21 can fail while closing ct.sym with concurrent --release jobs.
        subprocess.run([java / "javac", "-source", "21", "-target", "21", "-encoding", "UTF-8",
                        "-d", classes, *SOURCES], check=True)
        output = subprocess.run([java / "java", "-cp", classes,
                                 "com.github.xandergos.terraindiffusionmc.world.geology.GeologyReplay"],
                                input=data, stdout=subprocess.PIPE, check=True)
    return io.BytesIO(output.stdout)


def _state(name):
    return 0 if name in AIR else 1 if name == WATER else 2


def _compare(band, size, columns, stream, description):
    palette = [None] + [s if ":" in s else "minecraft:" + s for s in stream.readline().decode().split()]
    ids = stream.read(size * size * band.height)
    if len(ids) != size * size * band.height:
        raise ValueError("지층 계산 결과가 잘렸습니다.")
    before, after = [], []
    total = different = 0
    saved, predicted = [0, 0, 0], [0, 0, 0]
    cave = band.cut is not None
    for i, (_, top, blocks) in enumerate(columns):
        for dy, old in enumerate(blocks):
            y = top - dy
            new = palette[ids[i * band.height + dy]]
            if cave:
                # Count open/flooded/solid cells, independently of the stone palette.
                a, b = _state(old), _state(new)
                saved[a] += 1
                predicted[b] += 1
                total += 1
                different += a != b
            elif new is not None and old in HOSTS:
                total += 1
                different += old != new
            else:
                new = old
            if old not in AIR:
                before.append([i, y, old])
            if new not in AIR:
                after.append([i, y, new])
    site = dict(title=band.title, x=band.x - size // 2, z=band.z - size // 2, size=size,
                before=before, after=after, description=description, kind="prediction", cave=cave)
    stats = {}
    if cave:
        # The saved dry tunnel crosses five blocks west of the window centre.
        focus_x = band.x - min(5, size // 2) if band.key == "cave" else band.x
        site.update(cut=band.cut, focus=[focus_x, band.cut - 2, band.z])
        stats = dict(savedAir=saved[0], savedWater=saved[1], predictedAir=predicted[0], predictedWater=predicted[1])
    check = dict(name=band.title + (" · 공기·물·기타 구분" if cave else " · 암석 종류"),
                 total=total, different=different, kind="prediction")
    return site, check, stats


def run(run_dir: Path, size: int, *, regional=True, depth=30.0, temperature=12.0) -> dict:
    """Depth (m) and temperature (°C) are the GeologyModel.column fallback inputs."""
    if (type(size) is not int or not 1 <= size <= 64 or type(regional) is not bool
            or not 0 <= depth <= 500 or not -80 <= temperature <= 60):
        raise ValueError("크기는 1~64, 지하수 깊이는 0~500m, 기온은 -80~60°C여야 합니다.")
    reader, receipt, resolution = _fixture(Path(run_dir))
    data = io.BytesIO()
    data.write(struct.pack(">qiiifff?i", int(receipt["seed"]), receipt["scale"], -64, size,
                           resolution, depth, temperature, regional, len(BANDS)))
    cache, windows = {}, {}
    for band in BANDS:
        cols = windows[band.key] = list(_columns(reader, band, size, cache))
        data.write(struct.pack(">?iiii", band.cut is not None, band.x - size // 2,
                               band.z - size // 2, band.cut or 0, band.height))
        data.write(struct.pack(f">{size*size}i", *(c[0] for c in cols)))
    stream = _predict(data.getvalue())
    sites, checks = {}, []
    metrics = dict(chunks=len(cache), regional=regional, depthMeters=depth, temperatureC=temperature,
                   resolution=resolution, regionSha256=reader.hashes,
                   sourceSha256={p.name: sha256(p) for p in SOURCES})
    for band in BANDS:
        if band.cut is None:
            setting = "지역별 지층 켬" if regional else "지역별 지층 끔"
            description = (f"{setting}. 저장 지표 아래 4~24칸의 돌·안산암·화강암·응회암만 다시 계산했습니다. "
                           "지표와 광석은 그대로 두었습니다. 생성 뒤 바뀐 암석과 구조물 보호는 구분할 수 없습니다.")
        else:
            description = (f"Y {band.cut - band.height + 1}~{band.cut} 단면. 기온 {temperature:g}°C, "
                           f"지하수 계산 깊이 {depth:g}m로 가정했습니다. 저장 지표 아래를 돌로 채운 뒤 "
                           "모드의 지층과 동굴만 계산했습니다. 기본 동굴, 구조물 보호, 물의 흐름은 빠집니다.")
        site, check, stats = _compare(band, size, windows[band.key], stream, description)
        sites[band.key] = site
        checks.append(check)
        if stats:
            metrics[band.key] = stats
    if stream.read(1):
        raise ValueError("예상한 범위보다 지층 계산 결과가 많습니다.")
    return dict(sites=sites, checks=checks, metrics=metrics)
