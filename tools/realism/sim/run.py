"""Run a recorded TD experiment or generate a new --seed without starting Minecraft."""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import sys
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT))
from tools.build_evidence import source_fingerprint
from tools.realism.atlas.evidence import read_run
from tools.realism.preview.blocks import require
from tools.realism.sim.fresh import Request, generate, parse_seed
from tools.realism.sim.native.run import SIZES
from tools.realism.sim.scenes import GROUPS, WATER, Scenes, terrain
from tools.realism.sim.viewer import export, add_previous

DEFAULT = ROOT / 'build/structure-density/p6-final-6a'
OUTPUT = ROOT / 'build/realism/sim'


def options(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--seed', nargs='?', const='random', metavar='N', help='새 시드로 생성. 번호 생략 시 무작위')
    parser.add_argument('--rivers', action=argparse.BooleanOptionalAction,
                        help='새 시드에 강·호수까지 계산. 기본은 빠른 보기')
    parser.add_argument('--models', type=Path, help='새 시드에 사용할 설치 모델 폴더')
    parser.add_argument('--only', choices=GROUPS, action='append', help='선택한 부분만 실행. 여러 번 지정 가능')
    parser.add_argument('--size', type=int, choices=SIZES, default=64, help='한 변의 블록 수. 128칸 이상은 새 시드용')
    parser.add_argument('--at', type=int, nargs=2, metavar=('X', 'Z'), help='새 시드 위치 또는 저장 자료의 추가 물길 위치')
    parser.add_argument('--erosion', type=float, help='지형 보정의 침식 배율 0~2')
    parser.add_argument('--runoff', type=float, help='강 유출량 입력 배율 0.5~1.5')
    parser.add_argument('--density', type=float, default=1, help='숲의 나무 밀도 배율 0~2')
    parser.add_argument('--uniform', action='store_true', help='지역별 지층 변화 끄기')
    parser.add_argument('--depth', type=float, help='동굴 실험의 가정 지하수 깊이(m)')
    parser.add_argument('--temperature', type=float, help='동굴 실험의 가정 기온(℃)')
    parser.add_argument('--out', type=Path, help='결과 폴더')
    parser.add_argument('--previous', type=Path, help='이전 실험 폴더 또는 result.json과도 비교')
    parser.add_argument('--strict', action='store_true', help='실측 기준 불일치 시 결과 저장 뒤 코드 1로 종료')
    args = parser.parse_args(argv)
    args.request = None
    defaults = dict(erosion=1, runoff=1, depth=30, temperature=12)
    if args.seed is not None:
        if args.only or args.uniform or args.strict or any(getattr(args, k) is not None for k in defaults):
            parser.error('새 시드는 --at, --size, --rivers, --density, --models, --previous, --out과 함께 쓰세요.')
        try:
            args.request = Request(parse_seed(args.seed), *(args.at or (0, 0)), args.size,
                                   bool(args.rivers), args.density)
        except ValueError as exc:
            parser.error(str(exc))
    elif args.rivers is not None or args.models is not None:
        parser.error('--rivers, --no-rivers, --models는 --seed와 함께 쓰세요.')
    elif args.size > 64:
        parser.error('저장된 실험은 최대 64칸입니다. 더 넓게 보려면 --seed와 함께 실행하세요.')
    for k, value in defaults.items():
        if getattr(args, k) is None:
            setattr(args, k, value)
    if not (0 <= args.erosion <= 2 and 0 <= args.density <= 2):
        parser.error('침식과 밀도는 0~2배로 지정하세요.')
    if not .5 <= args.runoff <= 1.5:
        parser.error('강 유출량 입력은 0.5~1.5배로 지정하세요.')
    if not (0 <= args.depth <= 500 and -80 <= args.temperature <= 60):
        parser.error('지하수 깊이는 0~500m, 기온은 -80~60℃로 지정하세요.')
    if args.at and (max(map(abs, args.at)) > 29_999_900 or args.only and 'water' not in args.only):
        parser.error('--at은 월드 범위 내 물길 검사에 사용하세요.')
    args.out = (args.out or (OUTPUT / 'seeds' / args.request.dirname if args.request else OUTPUT)).resolve()
    if args.out.is_relative_to((ROOT / 'build/structure-density').resolve()):
        parser.error('시험 월드 밖에 결과를 저장하세요.')
    return args


def simulate(group, args, centers):
    start = time.perf_counter()
    if group == 'water':
        from tools.realism.sim.water.run import run
        result = run(DEFAULT, centers, args.size, runoff_factor=args.runoff)
    elif group == 'terrain':
        result = terrain(args.size, args.erosion)
    elif group == 'geology':
        from tools.realism.sim.geology.run import run
        result = run(DEFAULT, args.size, regional=not args.uniform,
                     depth=args.depth, temperature=args.temperature)
    else:
        from tools.realism.sim.forest.run import run
        result = run(DEFAULT, args.size, args.density)
    require(result['sites'], f'{GROUPS[group]} 계산 결과가 없습니다.')
    result['seconds'] = round(time.perf_counter() - start, 3)
    return result


def build(args):
    if args.request is not None:
        prev = args.previous
        if prev and prev.is_dir():
            prev = prev / 'result.json'
        request = args.request
        print(f'새 시드 {request.seed} · X {request.x} Z {request.z} · {request.size} × {request.size}', flush=True)
        return generate(request, models=args.models, previous=json.loads(prev.read_bytes()) if prev else None,
                        progress=lambda line: print(line, flush=True))
    start = time.perf_counter()
    selected = [k for k in GROUPS if not args.only or k in args.only]
    centers = {key: (x, z) for key, (_, x, z) in WATER.items()}
    if args.at:
        centers = {'custom': tuple(args.at), **centers}

    # A recorded reference is allowed to predate the edit being tested. Keep its
    # original identity separate from the current one. This is never a release receipt.
    stored = json.loads((DEFAULT / 'fresh-validation-evidence.json').read_bytes())['sourceFingerprint']
    source = source_fingerprint(ROOT)
    reference = read_run(DEFAULT, 6, stored)
    info = reference.info
    require(info['scale'] == 1 and info['seed'] == '8984794872968810960', '기준 시드 또는 배율이 다릅니다.')
    scenes = Scenes(reference)
    data = dict(schema=1, seed=info['seed'], profile=6, scale=1, run=DEFAULT.name, mods=info['mods'],
                reference=stored, source=source, manifest=info['manifestSha256'],
                settings=dict(size=args.size, erosion=args.erosion, density=args.density, runoff=args.runoff,
                              regional=not args.uniform, depth=args.depth, temperature=args.temperature),
                groups={}, scenes=scenes.output, notes=scenes.notes)
    if source != stored:
        scenes.notes.append('현재 모드 코드가 저장 당시와 다릅니다. 이전 단계의 입력은 고정한 실험입니다.')
    with ThreadPoolExecutor(max_workers=4) as pool:
        tasks = {k: pool.submit(simulate, k, args, centers) for k in selected}
        for group, future in tasks.items():
            result = future.result()
            scenes.add(group, result, args, centers)
            result.pop('sites')
            data['groups'][group] = dict(title=GROUPS[group], **result)
            for key, reason in result.get('skipped', {}).items():
                scenes.notes.append(f'{centers[key]} 위치 생략 · {reason}')
            print(f"{GROUPS[group]} 계산 {result['seconds']:.2f}초", flush=True)
    require(scenes.reader.stable() and source_fingerprint(ROOT) == source,
            '검사 도중 월드나 모드 코드가 바뀌었습니다. 다시 실행하세요.')
    (DEFAULT / 'world/session.lock').read_bytes()
    if args.previous:
        prev = args.previous / 'result.json' if args.previous.is_dir() else args.previous
        add_previous(data, json.loads(prev.read_bytes()), scenes.palette)
    data['blocks'] = scenes.palette.blocks
    data['seconds'] = round(time.perf_counter()-start, 3)
    return data


def main(argv=None):
    args = options(argv)
    data = build(args)
    if args.request is not None:
        export(data, args.out)
        print('강과 호수 포함' if args.request.rivers else '빠른 보기 · 강과 호수 생략')
        print(f"지형 {data['terrainSha256']}\n블록 {data['blocksSha256']}")
        print(f"새 시드 계산 {data['seconds']:.2f}초 · {args.out/'index.html'}")
        return 0
    bad = False
    for group, result in data['groups'].items():
        for check in result['checks']:
            measured = group == 'water' and check.get('kind', 'measured') == 'measured'
            bad |= measured and bool(check['different'])
            print('기록 대조' if measured else '예측 비교', check['name'],
                  f"{check['total']:,}곳 중 차이 {check['different']:,}곳")
        if group == 'water':
            for name, row in result['metrics']['savedWaterColumns'].items():
                print(f"물기둥 {name} · 대조 {row['total']}곳 · 차이 {row['different']}곳 · 미확인 {row['missing']}곳")
                bad |= bool(row['different'] or row['missing'])
        bad |= bool(result.get('skipped'))
    for note in data['notes']:
        print(note)
    export(data, args.out)
    print(f"{len(data['scenes'])}개 장면 준비 {data['seconds']:.2f}초 · {args.out/'index.html'}")
    return int(args.strict and bad)


if __name__ == '__main__':
    raise SystemExit(main())
