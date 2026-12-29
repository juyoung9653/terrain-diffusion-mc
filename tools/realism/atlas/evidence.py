"""Admission checks for pairs of completed, independent surface probes."""
from __future__ import annotations

from dataclasses import dataclass
import gzip
import hashlib
import json
from pathlib import Path

from tools.build_evidence import sha256
from tools.realism.biome_census import PROBE_PRESET, closed_run
from tools.realism.preview.blocks import nbt_fields, require
from tools.realism.preview.profile_blocks import _check_mods


@dataclass(frozen=True)
class Launch:
    command: tuple[str, ...]
    java_home: str
    diagnostics: tuple[str, ...]
    soil_choices: int


@dataclass
class Run:
    path: Path
    row: dict
    ticked: set
    info: dict
    inputs: tuple
    launches: tuple[Launch, ...] = ()


def scope(row):
    """Compare the actual ordered chunks, not the paths of adaptive survey plans."""
    if 'surveyChunks' in row:
        require(row['surveyChunks'], '바이옴 조사 청크가 없습니다.')
        return 'survey', row['surveyChunks']
    require(row['sites'] and row['geologySites'], '강과 지질 조사 지점이 필요합니다.')
    return 'rivers', row['order'], row['tileSize'], row['sites'], row['geologyPoints'], row['geologySites']


def launch(path, phase, row, evidence):
    prefix = 'fresh-' if phase == 'fresh' else ''
    raw = (path / (prefix + 'validation-evidence.json')).read_bytes()
    require(hashlib.sha256(raw).hexdigest() == evidence['validationSha256'],
            f'{phase} 실행 기록이 바뀌었습니다.')
    proof = json.loads(raw)
    command = proof['command']
    require([Path(arg.split('=', 1)[1]).resolve() for arg in command if arg.startswith('-PtdSurfaceDir=')]
            == [path.resolve()], f'{phase} 서버 폴더가 다릅니다.')
    choices = 0
    if '-PtdHabitatSoil=true' in command and phase == 'fresh':
        seen = set()
        for event in row.get('habitatTrace', []):
            if event['stage'] != 'soil.compare':
                continue
            kind = event['detail'].partition(' ')[0]
            key = kind, event['x'], event['z']
            require(kind in ('land', 'shelf') and key not in seen, '첫 재료 선택 기록의 종류나 위치가 잘못됐습니다.')
            seen.add(key)
        choices = len(seen)
        require(choices and '-PtdProbe.habitatTrace=true' in command and row.get('habitatDropped') == 0,
                '새 월드의 첫 재료 선택 기록이 없거나 일부가 빠졌습니다.')
    return Launch(tuple(arg for arg in command if not arg.startswith('-PtdSurfaceDir=')),
                  proof.get('javaHome', ''), tuple(proof['diagnosticInputs']), choices)


def read_run(path: Path, profile: int, source: str, habitat_revision=0) -> Run:
    # Verify success, process exit, diagnostic inputs and current source before reading any regions.
    final, ticked, info = closed_run(path, profile, source, habitat_revision)
    world = path / 'world'
    first = json.loads((world / 'surface-fresh.json').read_bytes())
    manifest = json.loads((path / 'input-manifest.json').read_bytes())
    _check_mods(path, manifest)
    hashes = dict(manifest['sha256'])
    del hashes[PROBE_PRESET]
    require(hashes, '시험 입력 파일 기록이 없습니다.')

    # Normalize only the two fields already verified in the preset, save and both launches.
    preset = json.loads((path / PROBE_PRESET).read_bytes())
    biome = preset['dimensions']['minecraft:overworld']['generator']['biome_source']
    require(biome.pop('biome_profile') == profile and biome.pop('habitat_revision', 0) == habitat_revision
            and biome.get('natural_biomes') is True
            and not biome.get('terralith') and not biome.get('ecology_showcase'),
            '독립형 자연 월드 설정이 필요합니다.')

    level = nbt_fields(gzip.decompress((world / 'level.dat').read_bytes()))
    loaded = {v[-1]: level[k[:-1] + ('ModVersion',)][-1] for k, v in level.items()
              if k[:2] == ('fml', 'LoadingModList') and k[-1] == 'ModId'}
    require({'minecraft', 'terrain_diffusion_mc', 'neoforge'} <= loaded.keys(), '모드 버전이 없습니다.')
    inputs = (hashes, preset, loaded, scope(first), scope(final),
              first.get('habitatWatch'), final.get('habitatWatch'))
    launches = tuple(launch(path, phase, row, info[phase])
                     for phase, row in (('fresh', first), ('restart', final))) if profile == 6 else ()
    return Run(path, final, ticked, info, inputs, launches)


def check_pair(before: Run, after: Run, *, reverse=False):
    for field in ('seed', 'scale', 'mods', 'minY', 'height'):
        require(before.info[field] == after.info[field], f'두 월드의 {field} 값이 다릅니다.')
    require(before.row['independentPalette'] == after.row['independentPalette']
            and before.row['biomeSource'] == after.row['biomeSource'], '바이옴 목록이나 생성기가 다릅니다.')
    same_profile = before.row.get('naturalProfile') == after.row.get('naturalProfile') == 6
    expected = before.inputs
    if reverse:
        require(same_profile and before.row.get('habitatRevision', 0) == after.row.get('habitatRevision', 0),
                '역순 검사는 같은 설정 6의 같은 시험값에서만 가능합니다.')
        require(all(stage[0] == 'survey' and len(stage[1]) > 1 for stage in expected[3:5]),
                '역순 검사는 두 청크 이상의 바이옴 조사에만 가능합니다.')
        expected = expected[:3] + tuple((kind, order[::-1]) for kind, order in expected[3:5]) + expected[5:]
    require(expected == after.inputs, '모드, 입력 파일, 월드 설정 또는 실제 조사 청크 순서가 다릅니다.')
    if not same_profile:
        return
    require(len(before.launches) == len(after.launches) == 2, '생성과 재시작 실행 기록이 필요합니다.')
    for phase, a, b in zip(('fresh', 'restart'), before.launches, after.launches, strict=True):
        require(a.java_home and a.java_home == b.java_home, f'{phase} 자바 실행 경로가 다릅니다.')
        require(a.diagnostics and a.diagnostics == b.diagnostics and
                before.info[phase]['diagnosticInputsSha256'] == after.info[phase]['diagnosticInputsSha256'],
                f'{phase} 진단 파일 또는 조사 계획이 다릅니다.')
        expected_command = a.command
        if reverse:
            flags = [arg for arg in a.command if arg.startswith('-PtdSurfaceReverse=')]
            opposites = {'-PtdSurfaceReverse=true': '-PtdSurfaceReverse=false',
                         '-PtdSurfaceReverse=false': '-PtdSurfaceReverse=true'}
            require(len(flags) == 1 and flags[0] in opposites, f'{phase} 조사 순서 옵션이 잘못됐습니다.')
            expected_command = tuple(opposites.get(arg, arg) for arg in a.command)
        require(expected_command == b.command, f'{phase} 서버 실행 옵션이 다릅니다.')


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
