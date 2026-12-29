"""Count saved blocks from closed independent surface probes of one profile.

python -X utf8 -B tools/realism/biome_census.py --profile 6 -o census.json RUN [RUN ...]

stats covers every FULL chunk. ticked.stats is its subset verified in both
phases. A column belongs to the cell at its highest recognized terrain, ice
or liquid. onTop counts the single block directly above that surface, not
trees. Cave totals use all 64 blocks in each saved cave cell, even solid rock.
Server heightmap samples are a separate measurement from the saved surface.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import gzip
import json
from pathlib import Path
import struct
import sys
import zlib

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from tools.build_evidence import read_validation, sha256, source_fingerprint
from tools.chunk_profile.independent import validate_preset, verify_habitat
from tools.realism.compare.profiles import BIOME, GEN
from tools.realism.evidence.scan import AIR, ICE, MINERALS, WET, vegetation
from tools.realism.preview.blocks import Chunk, SavedWorld, nbt_fields, read_chunk, require, tops
from tools.river_planner.surface.realism_receipt import PROBE_PRESET, probe_preset, validate
from tools.river_planner.surface.run import check_survey, survey_plan


def phase_data(run, phase, source, manifest, height):
    prefix = 'fresh-' if phase == 'fresh' else ''
    stamp = read_validation(run / (prefix + 'validation-evidence.json'), source, ROOT)
    proof = stamp['result']
    log_path = run / (prefix + 'launcher-output.txt')
    log = log_path.read_text(encoding='utf-8', errors='replace')
    require('All chunks are saved' in log and 'All dimensions are saved' in log
            and 'AccessDeniedException' not in log, f'{run} {phase} 저장 완료 기록을 확인할 수 없습니다.')
    path = run / 'world' / f'surface-{phase}.json'
    require(proof['receipt'].replace('\\', '/') == path.relative_to(run).as_posix()
            and f'-PtdSurfaceAudit={phase}' in proof['command']
            and any(arg.startswith('-PtdSurfaceDir=') and Path(arg.split('=', 1)[1]).resolve() == run
                    for arg in proof['command'])
            and proof.get('diagnosticInputsSha256'), '서버 검사 단계나 진단 파일이 다릅니다.')
    row = json.loads(path.read_bytes())
    require(row['success'] is True and row['phase'] == phase and row['structures'] is True
            and row['biomeSource'] and row['tickingTicks'] >= 100
            and row['version'] == {5: 11, 6: 12}[manifest['naturalProfile']]
            and row.get('habitatRevision', 0) == manifest.get('habitatRevision', 0)
            and all(row[k] == manifest[k] for k in ('seed', 'scale', 'naturalProfile')),
            f'{phase} 서버 검사 결과와 월드 설정이 다릅니다.')
    palette = row['independentPalette']
    require(isinstance(palette, list) and palette and len(palette) == len(set(palette)),
            '독립형 바이옴 목록을 확인할 수 없습니다.')
    plans = [Path(arg.split('=', 1)[1]) for arg in proof['command'] if arg.startswith('-PtdBiomeSurvey=')]
    if plans:
        plan = (ROOT / plans[0]).resolve()
        require(len(plans) == 1 and plan.relative_to(ROOT).as_posix() in proof['diagnosticInputs']
                and row['surveyHeight'] == height
                and check_survey(row, survey_plan(plan, row['seed']), phase, path,
                                 '-PtdSurfaceReverse=true' in proof['command'] and
                                 (phase == 'fresh' or 'habitatRevision' in row)) == 'success',
                f'{phase} 바이옴 조사 계획 또는 측정값이 다릅니다.')
        sites = row['surveyChunks']
    else:
        require('surveyMeasurements' not in row, '바이옴 조사 명령이 누락됐습니다.')
        validate(row)
        sites = row['geologySites']  # The river sites and the measured extra forced chunks.
    positions = set(map(tuple, sites))
    require(positions and len(positions) == len(sites), '100틱 확인 청크가 없거나 중복됩니다.')
    evidence = dict(validationSha256=stamp['sha256'], receiptSha256=proof['receiptSha256'],
                    diagnosticInputsSha256=proof['diagnosticInputsSha256'], logSha256=sha256(log_path),
                    ticks=row['tickingTicks'])
    return row, positions, evidence


def closed_run(run, profile, source, habitat_revision=0):
    # Only touch the save after the two process receipts exist and the lock is free.
    for name in ('fresh-validation-evidence.json', 'validation-evidence.json'):
        require((run / name).is_file(), f'{run} 서버 검사가 아직 끝나지 않았습니다.')
    world = run / 'world'
    (world / 'session.lock').read_bytes()
    manifest = json.loads((run / 'input-manifest.json').read_bytes())
    require(manifest['naturalProfile'] == profile and manifest['generateStructures'] is True
            and manifest.get('habitatRevision', 0) == habitat_revision
            and manifest['cacheMode'] == 'fresh river cache; fresh chunks',
            f'{run} 설정 {profile}의 새 독립형 시험 월드가 필요합니다.')
    scale = manifest['scale']
    doc = probe_preset(run, profile, scale)
    validate_preset(doc, profile, habitat_revision)
    preset = doc['dimensions']['minecraft:overworld']
    require(sha256(run / PROBE_PRESET) == manifest['sha256'][PROBE_PRESET],
            '서버에서 사용한 월드 설정 파일이 달라졌습니다.')
    dimension = ROOT / 'common/src/main/resources/data/terrain-diffusion-mc/dimension_type'
    bounds = json.loads((dimension / f'terrain_diffusion_scale_{scale}.json').read_bytes())
    low, height = bounds['min_y'], bounds['height']
    require(low % 16 == height % 16 == 0 and height > 0, '월드 높이 범위가 잘못됐습니다.')
    initial, first, a = phase_data(run, 'fresh', source, manifest, height)
    final, last, b = phase_data(run, 'restart', source, manifest, height)
    require(first == last and a['diagnosticInputsSha256'] == b['diagnosticInputsSha256']
            and initial['independentPalette'] == final['independentPalette']
            and initial['biomeSource'] == final['biomeSource'], '재시작 전후의 바이옴 또는 조사 범위가 다릅니다.')
    level = nbt_fields(gzip.decompress((world / 'level.dat').read_bytes()))
    verify_habitat(level, profile, habitat_revision)
    settings = world / 'data/terrain_diffusion_world_settings.dat'
    actual = nbt_fields(gzip.decompress(settings.read_bytes()))
    require(level[GEN + ('seed',)][-1] == manifest['seed'] and actual['data', 'scale'][-1] == scale
            and level[GEN + ('dimensions', 'minecraft:overworld', 'type')][-1] == preset['type']
            and level[BIOME + ('biome_profile',)][-1] == profile and level[BIOME + ('natural_biomes',)][-1] == 1
            and not level.get(BIOME + ('terralith',), (0,))[-1], '저장한 월드의 시드 또는 독립형 설정이 다릅니다.')
    info = dict(run=str(run), seed=str(manifest['seed']), scale=scale, minY=low, height=height,
                mods=manifest['mods'], fresh=a, restart=b, levelSha256=sha256(world / 'level.dat'),
                settingsSha256=sha256(settings), manifestSha256=sha256(run / 'input-manifest.json'))
    return final, last, info


def chunks(reader):
    """Visit allocated slots, including non-FULL slots for coverage accounting."""
    for path in sorted((reader.world / 'region').glob('r.*.*.mca')):
        rx, rz = map(int, path.name.split('.')[1:3])
        data = reader._region(rx, rz)
        if not data:  # Minecraft can leave an unopened empty region at the save boundary.
            continue
        require(len(data) >= 8192, f'지역 파일이 잘렸습니다. {path}')
        for i, (entry,) in enumerate(struct.iter_unpack('>I', data[:4096])):
            if not entry:
                continue
            cx, cz = 32 * rx + i % 32, 32 * rz + i // 32
            at, cap = (entry >> 8) * 4096, (entry & 255) * 4096
            require(at >= 8192 and cap and at + cap <= len(data), f'잘못된 청크 위치 {cx}, {cz}')
            size, codec = struct.unpack_from('>IB', data, at)
            require(1 < size <= cap - 4 and codec in (1, 2, 3), f'지원하지 않는 청크 {cx}, {cz}')
            payload = data[at + 5:at + 4 + size]
            raw = {1: gzip.decompress, 2: zlib.decompress, 3: bytes}[codec](payload)
            # Avoid decoding the much more numerous unfinished neighbours twice.
            full = b'minecraft:full' in raw and nbt_fields(raw)['Status',][-1] == 'minecraft:full'
            yield (cx, cz), read_chunk(reader, cx, cz) if full else None


def is_cave(name):
    return name.startswith('terrain-diffusion-mc:cave/') or name in {
        'minecraft:deep_dark', 'minecraft:dripstone_caves', 'minecraft:lush_caves'}


def measure(chunk, pos, low, height, expected=None):
    cx, cz = pos
    # Discard extra lighting sections above and below the dimension, even if populated.
    sections = range(low // 16, (low + height) // 16)
    require(all(y in chunk.sections for y in sections), f'저장된 청크의 높이 범위가 짧습니다. {pos}')
    chunk = Chunk({y: chunk.sections[y] for y in sections})
    quart, stats, points = Counter(), defaultdict(Counter), {}
    for sy, sec in chunk.sections.items():
        require(len(sec.biome_values) == 64, f'바이옴 칸 수가 잘못됐습니다. {pos}')
        for code, count in Counter(sec.biome_values).items():
            quart[sec.biomes[code]] += count
        if not any(map(is_cave, sec.biomes)):
            continue
        for i, code in enumerate(sec.biome_values):
            name = sec.biomes[code]
            if not is_cave(name):
                continue
            x, z, y = 4 * (i % 4), 4 * (i // 4 % 4), 4 * (i // 16)
            points.setdefault(name, [cx * 16 + x, sy * 16 + y, cz * 16 + z])
            row = stats[name]
            row['cells'] += 1
            indices = Counter()
            for dy in range(y, y + 4):
                for dz in range(z, z + 4):
                    start = dy * 256 + dz * 16 + x
                    indices.update(sec.block_values[start:start + 4])
            for index, count in indices.items():
                block = sec.blocks[index]
                row['block/' + block] += count
                for key, group in (('air', AIR), ('wet', WET), ('ice', ICE), ('mineral', MINERALS)):
                    if block in group:
                        row[key] += count
    require(expected is None or quart == expected, f'저장 바이옴과 재시작 조사 결과가 다릅니다. {pos}')
    columns = tops(chunk)
    require(len(columns) == 256, f'지표를 모두 확인할 수 없습니다. {pos}')
    for index, (y, block) in columns.items():
        x, z = index % 16, index // 16
        name = chunk.biome(x, y, z)
        points.setdefault(name, [16 * cx + x, y, 16 * cz + z])
        row = stats[name]
        row['surface'] += 1
        row['surface/' + block] += 1
        if block in WET:
            row['water'] += 1
        above = chunk.block(x, y + 1, z)
        if kind := vegetation(above):
            row['onTop/' + kind] += 1
            row['plant/' + above] += 1
    return quart, stats, points


def table(palette):
    return dict(full=0, stats={key: Counter() for key in palette}, points={}, pointRuns={}, quartBiomes=Counter())


def add(target, measurement, run_index):
    quart, stats, points = measurement
    require(quart.keys() <= target['stats'].keys(), f"목록 밖 바이옴 {quart.keys() - target['stats'].keys()}")
    target['full'] += 1
    target['quartBiomes'].update(quart)
    for name, row in stats.items():
        target['stats'][name].update(row)
        target['points'].setdefault(name, points[name])
        target['pointRuns'].setdefault(name, run_index)


def missing_biomes(palette, measured):
    """Use a saved ground column or a saved cave cell, never a predicted label."""
    return [name for name in palette
            if not measured['stats'][name].get('cells' if is_cave(name) else 'surface', 0)]


def census(runs, profile, habitat_revision=0):
    runs = [run.resolve() for run in runs]
    require(runs and len(runs) == len(set(runs)), '서로 다른 서버 시험 폴더가 필요합니다.')
    source = source_fingerprint(ROOT)
    report, seen = {}, set()
    for index, run in enumerate(runs):
        row, ticked, info = closed_run(run, profile, source, habitat_revision)
        palette = row['independentPalette']
        if not report:
            report = dict(**table(palette), ticked=table(palette), profile=profile, habitatRevision=habitat_revision,
                          sourceFingerprint=source,
                          independentPalette=palette, skipped=0, runs=[], repeatedChunks=0,
                          scope='Each save counted separately. pointRuns indexes runs from 0. No visual approval.')
        require(palette == report['independentPalette'], f'{run} 독립형 바이옴 목록이 첫 시험과 다릅니다.')
        reader = SavedWorld(run / 'world')
        expected = {(m['cx'], m['cz']): m['quartBiomes'] for m in row.get('surveyMeasurements', [])}
        require('surveyMeasurements' not in row or expected.keys() == ticked, '조사한 청크가 누락됐습니다.')
        saved = set()
        skipped = 0
        for pos, chunk in chunks(reader):
            if chunk is None:
                skipped += 1
                continue
            measured = measure(chunk, pos, info['minY'], info['height'], expected.get(pos))
            add(report, measured, index)
            if pos in ticked:
                add(report['ticked'], measured, index)
            saved.add(pos)
        require(ticked <= saved, f'100틱 검사 뒤 저장되지 않은 청크 {ticked - saved}')
        (reader.world / 'session.lock').read_bytes()
        require(reader.stable() and reader.hashes.keys() == {p.name for p in (reader.world / 'region').glob('r.*.*.mca')}
                and sha256(reader.world / 'level.dat') == info['levelSha256']
                and sha256(reader.world / 'data/terrain_diffusion_world_settings.dat') == info['settingsSha256'],
                '검사 중 월드가 변경됐습니다.')
        keys = {(info['seed'], info['scale'], pos) for pos in saved}
        report['repeatedChunks'] += len(keys & seen)
        seen.update(keys)
        info.update(full=len(saved), skipped=skipped, tickedChunks=sorted(ticked),
                    surveyChunksMatched=len(expected), hashes=reader.hashes)
        report['runs'].append(info)
        report['skipped'] += skipped
    report['hashes'] = (info['hashes'] if len(runs) == 1 else
                        {str(i): run['hashes'] for i, run in enumerate(report['runs'])})
    for measured in (report, report['ticked']):
        measured['missing'] = missing_biomes(report['independentPalette'], measured)
    require(source_fingerprint(ROOT) == source, '검사 중 모드 소스가 바뀌었습니다.')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--profile', type=int, choices=(5, 6), required=True)
    parser.add_argument('--habitat-revision', type=int, choices=(0, 1, 2), default=0)
    parser.add_argument('--require-all', action='store_true',
                        help='100틱을 확인하지 못한 바이옴이 있으면 결과를 저장하고 실패로 끝냅니다.')
    parser.add_argument('runs', type=Path, nargs='+')
    parser.add_argument('-o', '--output', type=Path, required=True)
    args = parser.parse_args()
    require(all(not args.output.resolve().is_relative_to(run.resolve()) for run in args.runs),
            '결과 파일은 서버 폴더 밖에 저장하세요.')
    report = census(args.runs, args.profile, args.habitat_revision)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True), encoding='utf-8')
    total = len(report['independentPalette'])
    missing = report['ticked']['missing']
    print(args.output, '완성 청크', report['full'], '100틱 청크', report['ticked']['full'],
          '저장 바이옴', total - len(report['missing']), '/', total,
          '두 차례 100틱 확인 청크의 최종 저장 바이옴', total - len(missing), '/', total)
    if missing:
        print('100틱 미확인', ', '.join(missing))
        if args.require_all:
            raise SystemExit(1)


if __name__ == '__main__':
    main()
