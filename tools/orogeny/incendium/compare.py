import argparse
import json
import math
from pathlib import Path


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def receipt(path, candidate):
    run = json.loads(path.read_bytes())
    check(run.get('status') == 'success', f'{path}: server probe did not succeed')
    audit = run.get('incendiumFunctional', {})
    check(audit.get('status') == 'passed' and audit.get('candidate') is candidate,
          f'{path}: missing functional audit for expected pack')
    check(audit.get('originForced') is (not candidate)
          and audit.get('originHelpers') == (0 if candidate else 1),
          f'{path}: incorrect origin state')
    return audit


def close(left, right):
    return len(left) == len(right) and all(math.isclose(a, b, abs_tol=1e-5, rel_tol=0)
                                           for a, b in zip(left, right))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    args = parser.parse_args()
    before, after = receipt(args.baseline, False), receipt(args.candidate, True)
    for key in ('position', 'helmScores', 'helmSpeed', 'helmModifiers', 'pivotYaw'):
        check(before[key] == after[key], f'{key} differs: {before[key]} vs {after[key]}')
    for key, count in (('aims', 5), ('shieldPoses', 4)):
        check(len(before[key]) == len(after[key]) == count
              and all(close(a, b) for a, b in zip(before[key], after[key])),
              f'{key} differs: {before[key]} vs {after[key]}')
    remaining = after['multiplex'].copy()
    check(len(before['multiplex']) == len(remaining) == 13, 'Expected two 13-arrow bursts')
    for arrow in before['multiplex']:
        for index, other in enumerate(remaining):
            if close(arrow, other):
                remaining.pop(index)
                break
        else:
            raise SystemExit(f'Multiplex arrow {arrow} has no match. Remaining: {remaining}')
    print(json.dumps(dict(status='passed', aims=5, arrows=13, shields=4,
                          helm_scores=after['helmScores'], helm_speed=after['helmSpeed'],
                          origin_forced=[before['originForced'], after['originForced']],
                          origin_helpers=[before['originHelpers'], after['originHelpers']]),
                     ensure_ascii=False))


if __name__ == '__main__':
    main()
