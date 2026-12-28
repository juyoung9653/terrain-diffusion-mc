"""Admission checks for pairs of completed, independent surface probes."""
from __future__ import annotations

from dataclasses import dataclass
import gzip
import json
from pathlib import Path

from tools.build_evidence import sha256
from tools.realism.biome_census import PROBE_PRESET, closed_run
from tools.realism.preview.blocks import nbt_fields, require
from tools.realism.preview.profile_blocks import _check_mods


@dataclass
class Run:
    path: Path
    row: dict
    ticked: set
    info: dict
    inputs: tuple


def scope(row):
    """Compare the actual ordered chunks, not the paths of adaptive survey plans."""
    if 'surveyChunks' in row:
        require(row['surveyChunks'], '바이옴 조사 청크가 없습니다.')
        return 'survey', row['surveyChunks']
    require(row['sites'] and row['geologySites'], '강과 지질 조사 지점이 필요합니다.')
    return 'rivers', row['order'], row['tileSize'], row['sites'], row['geologyPoints'], row['geologySites']


def read_run(path: Path, profile: int, source: str) -> Run:
    # Verify success, process exit, diagnostic inputs and current source before reading any regions.
    final, ticked, info = closed_run(path, profile, source)
    world = path / 'world'
    first = json.loads((world / 'surface-fresh.json').read_bytes())
    manifest = json.loads((path / 'input-manifest.json').read_bytes())
    _check_mods(path, manifest)
    hashes = dict(manifest['sha256'])
    del hashes[PROBE_PRESET]
    require(hashes, '시험 입력 파일 기록이 없습니다.')

    # Only the profile may differ inside the preset.
    preset = json.loads((path / PROBE_PRESET).read_bytes())
    biome = preset['dimensions']['minecraft:overworld']['generator']['biome_source']
    require(biome.pop('biome_profile') == profile and biome.get('natural_biomes') is True
            and not biome.get('terralith') and not biome.get('ecology_showcase'),
            '독립형 자연 월드 설정이 필요합니다.')

    level = nbt_fields(gzip.decompress((world / 'level.dat').read_bytes()))
    loaded = {v[-1]: level[k[:-1] + ('ModVersion',)][-1] for k, v in level.items()
              if k[:2] == ('fml', 'LoadingModList') and k[-1] == 'ModId'}
    require({'minecraft', 'terrain_diffusion_mc', 'neoforge'} <= loaded.keys(), '모드 버전이 없습니다.')
    inputs = (hashes, preset, loaded, scope(first), scope(final))
    return Run(path, final, ticked, info, inputs)


def check_pair(before: Run, after: Run):
    for field in ('seed', 'scale', 'mods', 'minY', 'height'):
        require(before.info[field] == after.info[field], f'설정 5와 6의 {field} 값이 다릅니다.')
    require(before.row['independentPalette'] == after.row['independentPalette']
            and before.row['biomeSource'] == after.row['biomeSource'], '바이옴 목록이나 생성기가 다릅니다.')
    require(before.inputs == after.inputs, '모드, 입력 파일, 월드 설정 또는 실제 조사 청크 순서가 다릅니다.')


def stable(run, reader):
    """Release no result if the closed save or its evidence changed while being read."""
    world = reader.world
    (world / 'session.lock').read_bytes()
    files = {p.name for p in (world / 'region').glob('r.*.*.mca')}
    require(reader.hashes.keys() == files and reader.stable(), '읽는 동안 지역 파일이 변경됐습니다.')
    expected = {
        'world/level.dat': run.info['levelSha256'],
        'world/data/terrain_diffusion_world_settings.dat': run.info['settingsSha256'],
        'input-manifest.json': run.info['manifestSha256'],
    }
    for phase, prefix in (('fresh', 'fresh-'), ('restart', '')):
        expected[f'world/surface-{phase}.json'] = run.info[phase]['receiptSha256']
        expected[prefix + 'validation-evidence.json'] = run.info[phase]['validationSha256']
        expected[prefix + 'launcher-output.txt'] = run.info[phase]['logSha256']
    require(all(sha256(run.path / key) == value for key, value in expected.items()),
            '읽는 동안 시험 기록이나 월드 설정이 변경됐습니다.')
