"""Run independent samples in rotated order and summarize their original evidence."""
import argparse
import json
import os
from pathlib import Path
from uuid import uuid4

if __package__:
    from . import analyze, bench_runner, launch
else:
    import analyze
    import bench_runner
    import launch

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / 'build' / 'optimization-bench'
VARIANTS = {'baseline': None, 'no-badopt': 'BadOptimizations-',
            'no-cullleaves': 'cullleaves-', 'no-gpubooster': 'GPUBooster-'}


def schedule(args):
    variants = list(dict.fromkeys(args.variants))
    for rep in range(args.repeats):
        # Rotate order to spread OS cache and thermal effects across variants.
        offset = rep % len(variants)
        order = variants[offset:] + variants[:offset]
        for pos, variant in enumerate(order, start=1):
            name = launch.safe_name(f'{args.prefix}-r{rep+1}-{variant}')
            command = ['run', name, '--probe-jar', str(WORK / bench_runner.PROBE),
                       '--property', f'optbench.warmup={args.warmup}',
                       '--property', f'optbench.seconds={args.seconds}', '--timeout', '600']
            if VARIANTS[variant]:
                command.extend(['--exclude-prefix', VARIANTS[variant]])
            config = launch.parser().parse_args(command)
            config.plan, config.offline_only, config.force = args.plan, args.offline_only, args.force
            yield config, dict(variant=variant, repeat=rep+1, position=pos, order=order)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--prefix', required=True)
    parser.add_argument('--variants', nargs='+', choices=VARIANTS, default=list(VARIANTS))
    parser.add_argument('--repeats', type=int, default=3)
    parser.add_argument('--seconds', type=int, default=60)
    parser.add_argument('--warmup', type=int, default=45)
    launch.add_modes(parser)
    parser.set_defaults(plan=False, offline_only=False, force=False)
    args = parser.parse_args(argv)
    if min(args.repeats, args.seconds, args.warmup) < 1:
        parser.error('준비 시간, 측정 시간, 반복 횟수는 모두 1 이상이어야 합니다')
    runs = []
    offline = args.offline_only or os.getenv('MC_TEST_OFFLINE_ONLY') == '1'
    with bench_runner.runner.batch():
        pending, memo = [], {}
        for config, context in schedule(args):
            invoke = bench_runner.prepare(config, context, memo)
            pending.append((config, context, invoke, invoke(check_only=True)))
        memo.clear()
        measured = False
        for config, context, invoke, result in pending:
            if not offline and result['status'] == 'offline':
                result = invoke(ready=True, refresh=measured)
                measured |= result['status'] == 'ran'
            summary = dict(**context, requested=config.name, status=result['status'], key=result['key'])
            if result['source'] is not None:
                original = launch.RUNS / result['source']['run']
                summary['run'] = original.name
                if result['status'] != 'planned':
                    summary.update(analyze.summarize(original))
            if 'missing' in result:
                summary['missing'] = result['missing']
            runs.append(summary)
            print(json.dumps(summary, ensure_ascii=False), flush=True)
    if not (args.plan or args.offline_only or os.getenv('MC_TEST_PLAN') == '1'
            or os.getenv('MC_TEST_OFFLINE_ONLY') == '1'):
        out = WORK / (args.prefix + '-summary.json')
        if out.exists():
            out = WORK / f'{args.prefix}-{uuid4().hex[:12]}-summary.json'
        with out.open('x', encoding='utf-8') as stream:
            json.dump({'complete': True, 'runs': runs}, stream, indent=2)
        print(out)
    return runs


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError) as error:
        raise SystemExit(str(error))
