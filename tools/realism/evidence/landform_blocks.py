"""Read a closed profile-4 probe and the matching crop of the earlier RPG save."""
import argparse
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.build_evidence import read_validation, sha256, source_fingerprint
from tools.realism.preview.blocks import SavedWorld, TREE_HEIGHT, read_chunk, require, tops
from tools.river_planner.surface.realism_receipt import validate


def pair(reader, old, palette, point):
    x0, z0 = ((v // 16 - 1) * 16 for v in point)
    size = 48
    before = {key: [] for key in ('material', 'ground', 'canopy')}
    after = {key: [None] * size**2 for key in before}
    for z in range(z0, z0 + size):
        for x in range(x0, x0 + size):
            dx, dz = x - old['x0'], z - old['z0']
            require(0 <= dx < 144 and 0 <= dz < 144, 'Earlier save does not cover this site')
            for key in before:
                value = old['new'][key][dz * 144 + dx]
                before[key].append(palette[value] if key == 'material' else value)
    for z in range(0, size, 16):
        for x in range(0, size, 16):
            chunk = read_chunk(reader, (x0 + x) // 16, (z0 + z) // 16)
            columns = tops(chunk)
            require(len(columns) == 256, 'Incomplete surface')
            for col, (y, name) in columns.items():
                cx, cz = col % 16, col // 16
                i = (z + cz) * size + x + cx
                after['ground'][i] = y
                after['material'][i] = name
                after['canopy'][i] = int(any(chunk.block(cx, h, cz).endswith('_leaves')
                                             for h in range(y + 1, y + 1 + TREE_HEIGHT)))
    return dict(x0=x0, z0=z0, size=size, before=before, after=after)


def collect(probe, baseline):
    old = json.loads(baseline.read_bytes())
    fingerprint = source_fingerprint(ROOT)
    phases = []
    for prefix, phase in (('fresh-', 'fresh'), ('', 'restart')):
        stamp = read_validation(probe / (prefix + 'validation-evidence.json'), fingerprint)['result']
        receipt = json.loads((probe / stamp['receipt']).read_bytes())
        validate(receipt)
        require(receipt['phase'] == phase and receipt['naturalProfile'] == 4 and receipt['success']
                and str(receipt['seed']) == str(old['seed']) and receipt['scale'] == 1 and old['size'] == 144,
                'Expected a matching profile-4 probe')
        phases.append(receipt)
    points = phases[1]['geologyPoints']
    require(points == phases[0]['geologyPoints'] and len(points) == 4, 'Expected four fixed sites')
    reader = SavedWorld(probe / 'world')
    sites = {k: pair(reader, old['sites'][k], old['palette'], point)
             for k, point in zip(('peaks', 'coast', 'winter', 'basin'), points, strict=True)}
    require(reader.stable(), 'Region changed during extraction')
    return dict(sites=sites, seed=old['seed'], scale=1, baselineSha256=sha256(baseline),
                sourceFingerprint=fingerprint, regions=reader.hashes,
                limits='Different mod sets and climate versions. This comparison does not isolate profile changes.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('probe', type=Path)
    parser.add_argument('--baseline', type=Path, default=ROOT / 'build/realism/independent/blocks.json')
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    result = collect(args.probe, args.baseline)
    with args.output.open('x', encoding='utf-8') as out:
        json.dump(result, out, separators=(',', ':'))
    for name, view in result['sites'].items():
        print(name, view['size']**2, 'columns, covered by leaves', sum(view['after']['canopy']))
