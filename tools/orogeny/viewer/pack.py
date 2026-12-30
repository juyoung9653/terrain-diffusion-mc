"""Pack a standalone interactive comparison from the Java bank experiment."""
import hashlib
import json
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
OUT = HERE.parents[2] / 'build/bank-sim'
FIELDS = ('bed', 'source', 'flow', 'flowLevel', 'wall', 'wallBase')


def validate(scene, key):
    """Compare the displayed columns to the independently counted simulation totals."""
    n = scene['width'] * scene['depth']
    variant = scene['variants'][key]
    ref = scene['variants']['A']
    label = (scene['id'], key)
    if any(len(variant[f]) != n for f in FIELDS):
        raise ValueError(label)
    totals = dict(addedWalls=0, wetBanks=0, rechargedAbove=0, cutBlocks=0, bankCuts=0,
                  sourceDropMax=0, sourceBlocks=0, outsideWaterBlocks=0,
                  bankFill=0, riverColumns=0, groundGap2=0, groundGapTotal=0,
                  fullBedCut=0, bedRestored=0, settledGapTotal=0, settledGap2=0)
    for i, (bed, water, flow, level, wall, base) in enumerate(zip(*(variant[f] for f in FIELDS))):
        if (not isinstance(bed, int) or (water is not None and water <= bed)
                or (flow is not None and (flow <= bed or level not in range(1, 9)))
                or (wall is None) != (base is None)
                or (wall is not None and (wall < base or base <= bed or water is not None))):
            raise ValueError((label, i, bed, water, flow, level, wall, base))
        if wall is not None:
            totals['addedWalls'] += wall - base + 1
        original = ref['source'][i]
        if (original is None) != (water is None):
            raise ValueError(('Source moved horizontally', label, i))
        if water is not None:
            totals['sourceBlocks'] += water - bed
            totals['sourceDropMax'] = max(totals['sourceDropMax'], original - water)
            totals['cutBlocks'] += max(0, ref['bed'][i] - bed)
            totals['bedRestored'] += max(0, bed - ref['bed'][i])
            totals['riverColumns'] += 1
            totals['fullBedCut'] += max(0, scene['ground'][i] - bed)
            for prefix, top in (('groundGap', water), ('settledGap', flow if flow is not None else water)):
                gap = abs(scene['ground'][i] - top)
                totals[prefix + 'Total'] += gap
                totals[prefix + '2'] += gap >= 2
            totals['rechargedAbove'] += original > water and flow is not None
        else:
            totals['bankCuts'] += max(0, scene['ground'][i] - bed)
            totals['bankFill'] += max(0, bed - scene['ground'][i])
            if flow is not None:
                totals['wetBanks'] += 1
                totals['outsideWaterBlocks'] += flow - (bed if wall is None else wall)
    for prefix in ('groundGap', 'settledGap'):
        totals[prefix + 'Mean'] = totals[prefix + 'Total'] / totals['riverColumns']
    for name, value in totals.items():
        if variant['metrics'].get(name) != value:
            raise ValueError((label, name, value, variant['metrics'].get(name)))
    for name in ('wetBanksAt80', 'disconnected'):
        if not 0 <= variant['metrics'][name] <= n:
            raise ValueError((label, name))


def pack(src, dst):
    raw = src.read_bytes()
    data = json.loads(raw)
    digest = hashlib.sha256(raw).hexdigest()
    report = src.with_name('results.json')
    if report.is_file() and json.loads(report.read_bytes())['scenesSha256'] != digest:
        raise ValueError('Simulation output does not match results.json')
    data['scenesSha256'] = digest
    if data['schema'] != 1 or not data['scenes']:
        raise ValueError('Expected bank simulation schema 1 with at least one scene')
    for scene in data['scenes']:
        n = scene['width'] * scene['depth']
        if n < 1 or len(scene['ground']) != n:
            raise ValueError(scene['id'])
        for key in 'ABCD':
            validate(scene, key)
    html = (HERE / 'viewer.html').read_text(encoding='utf-8')
    html = html.replace('__VIEWER__', (HERE / 'viewer.js').read_text(encoding='utf-8'))
    html = html.replace('__STYLE__', (HERE / 'style.css').read_text(encoding='utf-8'))
    html = html.replace('// __BLOCKS__', (HERE / 'blocks.js').read_text(encoding='utf-8'))
    payload = json.dumps(data, ensure_ascii=False, separators=(',', ':')).replace('<', r'\u003c')
    dst.write_text(html.replace('__SCENES__', payload), encoding='utf-8')
    print(dst, len(data['scenes']), 'scenes', dst.stat().st_size, 'bytes')


if __name__ == '__main__':
    pack(*(map(Path, sys.argv[1:]) if len(sys.argv) > 1 else (OUT / 'scenes.json', OUT / 'riverbanks.html')))
