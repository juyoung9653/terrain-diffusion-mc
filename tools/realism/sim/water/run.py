"""Replay profile 6 rivers on saved native heights and runoff. No game or model launch."""
from __future__ import annotations

import gzip
import json
import os
from functools import lru_cache
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

from tools.river_planner.surface.verify_saved import (
    AIR, STABLE, boundaries, chunk, digest, fingerprint, read_sites, realism_keys,
    receipt, require, same, terrain, validate,
)
from tools.river_planner.surface.width.measure import WORLD, compile_probe

JAVA = Path(__file__).with_name('WaterReplay.java')


def _reference(run_dir):
    """Recheck saved river and lake observations, without a second underground census."""
    manifest = (run_dir / 'input-manifest.json').read_bytes()
    signature = digest(manifest)
    saved, first = receipt(run_dir, 'fresh', signature)
    restart, last = receipt(run_dir, 'restart', signature)
    same(first, last, ('sourceFingerprint', 'diagnosticInputsSha256'), '재접속 소스')
    same(restart, json.loads(manifest), ('seed', 'scale', 'naturalProfile'), '월드 입력')
    same(restart, saved, STABLE, '재접속 보고서')
    require(saved['version'] == 12 and saved['naturalProfile'] == 6 and saved['lakeFound'],
            '강 버전 12, 자연 설정 6으로 호수까지 확인한 월드가 필요합니다.')
    require(saved['structures'] and saved['sharedCurves'] > 0 and restart['metrics']['tilesLoaded'] > 0
            and saved['order'] == restart['order'][::-1] and saved['plannedWetColumns'] == len(saved['samples']),
            '강과 호수를 다시 불러온 검사 기록이 필요합니다.')
    same(restart, saved, realism_keys(restart), '재접속 관측 기록')
    validate(saved)
    validate(restart)
    world = run_dir / 'world'
    wet, report = read_sites(world, restart)
    boundaries(restart, wet)

    @lru_cache(maxsize=16)
    def loaded(cx, cz):
        return chunk(world, cx, cz)

    def verify_column(x, z, y, expected):
        c = loaded(x >> 4, z >> 4)
        require([c.state(x, y + i, z) for i in range(len(expected))] == expected,
                f'저장한 호수 바닥·물·둑 불일치 {x}, {y}, {z}')

    for row in saved['lakeFinal']['water']:
        verify_column(row['x'], row['z'], row['bed'] - 2, row['column'])
    for bank in saved['lakeFinal']['banks']:
        verify_column(bank['x'], bank['z'], bank['low'], bank['materials'])
        verify_column(bank['outerX'], bank['outerZ'], saved['lakePlan']['waterY'], [bank['outerBlock']])
    report['freshReceiptSha256'] = first['receiptSha256']
    return report, saved, terrain(run_dir, saved)


def _saved_water(world, sites, size, grids):
    """Observed after ticks, independently of the current markers in the reference survey."""
    @lru_cache(maxsize=32)
    def load(cx, cz):
        try:
            c = chunk(world, cx, cz, full=False)
            return c if c.status == 'minecraft:full' else None
        except FileNotFoundError:
            return None
        except ValueError as e:
            if str(e).startswith('저장된 청크가 없습니다.'):
                return None
            raise

    result = {}
    for name, grid in grids.items():
        cx, cz = sites[name]
        total = different = missing = bed_total = bed_different = 0
        examples = []
        for i, water in enumerate(grid['water']):
            if water is None:
                continue
            x, z = cx - size//2 + i%size, cz - size//2 + i//size
            c = load(x >> 4, z >> 4)
            if c is None:
                missing += 1
                continue
            total += 1
            bed = grid['ground'][i]
            blocks = [c.state(x, y, z) for y in range(bed, water + 2)]
            predicted = grid['bed'][i]
            if predicted is not None:
                bed_total += 1
                bed_different += predicted != blocks[0]
            if (blocks[0] in AIR or blocks[0] == 'minecraft:water' or
                    any(b != 'minecraft:water' for b in blocks[1:-1]) or blocks[-1] == 'minecraft:water'):
                different += 1
                if len(examples) < 10:
                    examples.append(dict(x=x, z=z, bed=bed, water=water, savedBedThroughAbove=blocks))
        result[name] = dict(total=total, different=different, missing=missing, examples=examples,
                            bed=dict(total=bed_total, different=bed_different))
    return result


def _compare(saved, current):
    checks, differences = [], []

    def compare(name, before, after):
        keys = sorted(before.keys() | after.keys())
        changed = [k for k in keys if before.get(k) != after.get(k)]
        checks.append(dict(name=name, total=len(keys), different=len(changed)))
        for key in changed:
            differences.append(dict(name=name, key=key, saved=before.get(key), simulated=after.get(key)))

    def paths(data):
        edges, points = {}, {}
        for s, curve in zip(data['plan'], data['curves'], strict=True):
            edge = s['source'], s['target']
            require(edge not in edges, f'중복된 강 구간 {edge}')
            edges[edge] = s
            for i, p in enumerate(curve):
                points[(*edge, i)] = p
        return edges, points

    def columns(rows, *keys):
        return {(r['x'], r['z']): {k: r[k] for k in keys} for r in rows}

    # Match by edge, never by report order. Inserting a tributary should not shift all later edges.
    edges, points = paths(saved)
    new_edges, new_points = paths(current)
    compare('강 구간', edges, new_edges)
    compare('강 중심선 위치·폭·수면', points, new_points)
    compare('구역 경계', dict(tileSize=saved['tileSize'], sharedCurves=saved['sharedCurves'], conflicts=0),
            {k: current[k] for k in ('tileSize', 'sharedCurves', 'conflicts')})
    for name, keys in [('강 위치·바닥·수면', ('bed', 'water')), ('강 물살', ('vx', 'vz'))]:
        compare(name, columns(saved['samples'], *keys), columns(current['samples'], *keys))
    lake = saved['lakePlan']
    center = lake['x'], lake['z']
    compare('호수 위치·수면·유출량', {center: lake},
            {center: row for row in current['lakes'] if (row['x'], row['z']) == center})
    compare('호수 바닥·수면', columns(saved['lakeFinal']['water'], 'bed', 'water'),
            columns(current['lake'], 'bed', 'water'))
    return checks, differences


def _jdk():
    launcher = Path(os.environ.get('APPDATA', '.')) / 'PrismLauncher/java/java-runtime-delta/bin'
    executable = 'javac.exe' if os.name == 'nt' else 'javac'
    for folder in (launcher, Path(os.environ.get('JAVA_HOME', '.')) / 'bin'):
        if (folder / executable).is_file():
            return folder.resolve()
    compiler = shutil.which(executable)
    if compiler:
        return Path(compiler).parent
    raise FileNotFoundError('Java 21 이상 개발 도구가 필요합니다. JAVA_HOME을 확인해 주세요.')


def _adjust_runoff(raw, factor):
    # v12 stores 64 float weights after the height array. Preserve headers and all heights.
    weights = struct.Struct('>64f')
    old = weights.unpack_from(raw, len(raw) - weights.size)
    new = weights.pack(*(max(.6, min(1.4, v * factor)) for v in old))
    return raw[:-weights.size] + new


def _replay(work, run_dir, saved, tiles, sites, size, runoff_factor):
    # The production tile store supports writes. Only give it paths to private copies.
    folder = run_dir / 'world/data/terrain_diffusion_surface_rivers'
    inputs = work / 'tiles'
    inputs.mkdir()
    marker = inputs / 'infinite.bin.gz'
    shutil.copyfile(folder / marker.name, marker)
    profile, resolution = struct.unpack_from('>ii', gzip.decompress(marker.read_bytes()), 20)
    require(resolution == 30, '높이 변환에 필요한 원본 해상도는 30m입니다.')
    for x, z in tiles:
        relative = Path(f'{x//32}_{z//32}/{x}_{z}/input.bin.gz')
        (inputs / relative).parent.mkdir(parents=True)
        if runoff_factor == 1:
            shutil.copyfile(folder / relative, inputs / relative)
        else:
            raw = gzip.decompress((folder / relative).read_bytes())
            changed = _adjust_runoff(raw, runoff_factor)
            (inputs / relative).write_bytes(gzip.compress(changed, compresslevel=0))
    settings = dict(seed=saved['seed'], scale=saved['scale'], profile=profile,
                    resolution=resolution, naturalProfile=saved['naturalProfile'])
    request = dict(settings=settings, order=saved['order'], chunks=saved['sites'],
                   lake=saved['lakeFinal']['water'], sites=sites, size=size)
    config, output = work / 'request.json', work / 'grid.json'
    config.write_text(json.dumps(request), encoding='utf-8')
    command, hashes = compile_probe(work, WORLD, _jdk(), saved['version'],
                                    extra_sources=(JAVA,), use_release=False)
    main = 'com.github.xandergos.terraindiffusionmc.world.river.WaterReplay'
    subprocess.run([*command[:-1], main, config, inputs, output], check=True)
    return json.loads(output.read_bytes()), hashes


def run(run_dir: Path, sites: dict[str, tuple[int, int]], size: int, *, runoff_factor: float = 1.) -> dict:
    """Return z-major squares before caves and dry bank detail. Non-unit runoff is experimental."""
    require(isinstance(size, int) and 0 < size <= 1024, '한 변은 1~1024블록으로 지정해 주세요.')
    require(.5 <= runoff_factor <= 1.5, '유출량 계수 배수는 0.5~1.5로 지정해 주세요.')
    report, saved, tiles = _reference(run_dir)
    with tempfile.TemporaryDirectory(prefix='td-water-') as tmp:
        data, sources = _replay(Path(tmp), run_dir, saved, tiles, sites, size, runoff_factor)
    require(data['metrics']['tilesGenerated'] == 0, '저장한 지형 밖에서 입력이 생성됐습니다.')
    checks, differences = _compare(saved, data)
    metrics = dict(seed=saved['seed'], scale=saved['scale'], naturalProfile=saved['naturalProfile'],
                   riverVersion=saved['version'], savedChunks=report['chunks'],
                   savedWaterBlocks=report['liquidBlocks'], savedTerrainTiles=len(tiles),
                   terrainSha256=fingerprint(sorted(tiles.items())), sourceSha256=fingerprint(sources),
                   freshReceiptSha256=report['freshReceiptSha256'], segments=len(data['plan']),
                   points=sum(map(len, data['curves'])), runoffFactor=runoff_factor,
                   savedWaterColumns=_saved_water(run_dir / 'world', sites, size, data['sites']), **data['metrics'])
    return dict(sites=data['sites'], skipped=data['skipped'], checks=checks, differences=differences,
                metrics=metrics)
