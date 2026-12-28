"""Read immutable profile-3 through profile-6 river inputs without writing in the save."""
import argparse
import gzip
import json
from pathlib import Path
import statistics
import struct
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from terrain.run import java_bin, PIPELINE

RIVER = PIPELINE.parent / 'world/river'
SOURCES = ('DrainagePlanner RiverGeometry SurfaceRiverPlan SurfaceRiverHydraulics SurfaceRiverMorphology '
           'SurfaceRiverShore SurfaceRiverChannel SurfaceRiverMouth SurfaceRiverTerrain InfiniteRiverPlanner '
           'SurfaceRiverTiles SurfaceLakes').split()


def survey(root):
    magic, version, seed, scale, profile, resolution, natural, *dims = struct.unpack(
        '>iiq10i', gzip.decompress((root / 'infinite.bin.gz').read_bytes()))
    if (magic != 0x54445349 or (version, natural) not in ((9, 3), (10, 3), (11, 4), (11, 5), (12, 6))
            or dims != [256, 32, 512, 1024, 0, 0]):
        raise ValueError('Expected a complete profile-3/4/5/6 river marker (9, 10, 11 or 12)')
    tiles = {tuple(map(int, f.parent.name.split('_'))) for f in root.glob('*/*/input.bin.gz')}
    cores = [(x * 256, z * 256) for x, z in sorted(tiles) if not (x % 2 or z % 2)
             and all((x + i, z + j) in tiles for i in range(-2, 4) for j in range(-2, 4))]
    if not cores:
        raise ValueError('No complete lake windows')
    jdk = java_bin()
    with tempfile.TemporaryDirectory(prefix='td-lake-survey-') as out:
        subprocess.run([jdk / 'javac', '--release', '21', '-encoding', 'UTF-8', '-d', out,
                        *(RIVER / (name + '.java') for name in SOURCES), HERE / 'LakeSurvey.java'], check=True)
        cmd = [jdk / 'java', '-Xmx512m', '-ea', '-cp', out,
               'com.github.xandergos.terraindiffusionmc.world.river.LakeSurvey', root, str(seed), str(scale),
               str(profile), str(resolution), str(natural)]
        rows = []
        for i in range(0, len(cores), 256):
            args = [str(v) for pair in cores[i:i+256] for v in pair]
            rows.extend(subprocess.check_output(cmd + args, text=True).splitlines())
    records, lakes = [], []
    for line in rows:
        kind, *values = line.split(',')
        if kind == 'C':
            keys = 'x z land wet millis bytes'
        elif kind == 'L':
            keys = 'x z waterY area depthMeters spillX spillZ stageMeters sillMeters catchment storage runoff rain evaporation recharge outflow'
        else:
            raise ValueError(line)
        row = dict(zip(keys.split(), [float(v) if '.' in v else int(v) for v in values], strict=True))
        (records if kind == 'C' else lakes).append(row)
    if len(records) != len(cores):
        raise ValueError('Missing survey results')
    times = sorted(r['millis'] for r in records)
    return dict(sourceVersion=version, seed=str(seed), scale=scale, resolution=resolution, cores=len(cores),
                land=sum(r['land'] for r in records), wet=sum(r['wet'] for r in records), count=len(lakes),
                full=sum(l['stageMeters'] == l['sillMeters'] for l in lakes),
                medianMs=statistics.median(times), p95Ms=times[int(.95*len(times))],
                windows=records, lakes=sorted(lakes, key=lambda l: -l['area']))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    result = survey(args.root)
    if args.root.resolve() in args.output.resolve().parents:
        raise ValueError('Output must be outside the input cache')
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    print({k: v for k, v in result.items() if k not in ('windows', 'lakes')})
    for item in result['lakes'][:5]:
        print({k: item[k] for k in ('x', 'z', 'waterY', 'area', 'depthMeters', 'stageMeters', 'sillMeters')})
