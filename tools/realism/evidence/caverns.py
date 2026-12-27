"""Confirm accessible mineral faces and covered water surfaces in a completed server fixture."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.biome_iteration.measure import AIR, WATER, SavedWorld
from tools.realism.compare.profiles import natural
from tools.river_planner.surface.realism_receipt import validate, MINERALS


def inspect(run):
    world = run / 'world'
    result = world / 'surface-restart.json'
    data = json.loads(result.read_bytes())
    record = json.loads((run / 'validation-evidence.json').read_bytes())
    if (not record['success'] or record['processExit'] or record['probeStatus'] != 'success'
            or hashlib.sha256(result.read_bytes()).hexdigest() != record['receiptSha256']
            or not data['success'] or data['phase'] != 'restart'):
        raise ValueError('Expected a successful, matching restart report')
    counts = validate(data)
    reader = SavedWorld(world, read_fluid_levels=True)

    def block(x, y, z):
        value = reader.state(x, y, z)
        return value[0] if value else None

    def source(x, y, z):
        return block(x, y, z) == 'minecraft:water' and reader.fluid_level(x, y, z) == '0'

    seen, open_faces = Counter(), Counter()
    examples, pools = {}, []
    for row in data['geology']:
        cx, cz = row['cx'], row['cz']
        sections = reader._chunk(cx, cz)
        if not sections:
            raise ValueError(f'Incomplete saved chunk {cx} {cz}')
        top = max(sections) * 16 + 15
        for x in range(cx*16, cx*16+16):
            for z in range(cz*16, cz*16+16):
                ground = None
                for y in range(top, row['minY']-1, -1):
                    name = block(x, y, z)
                    if ground is None and name and natural(name) and name not in WATER:
                        ground = y
                    if y > row['maxY']:
                        continue
                    if name in MINERALS:
                        seen[name] += 1
                        if block(x, y-1, z) in AIR | WATER or block(x, y+1, z) in AIR | WATER:
                            open_faces[name] += 1
                            examples.setdefault(name, [x, y, z])
                    if (name != 'minecraft:water' or ground is None or ground-y <= 24
                            or not source(x,y,z) or not source(x,y-1,z) or block(x,y+1,z) not in AIR):
                        continue
                    connected = sum(source(x+dx,y,z+dz) and block(x+dx,y+1,z+dz) in AIR
                                    for dx,dz in ((1,0),(0,-1),(-1,0),(0,1)))
                    if connected >= 3:
                        pools.append(dict(x=x, y=y, z=z, groundY=ground, adjacent=connected))
    if seen != Counter(counts['minerals']) or not reader.stable():
        raise ValueError('Mineral counts or saved blocks changed after restart')
    return dict(receipt=record['receiptSha256'], chunks=counts['geologyChunks'], totals=counts['minerals'],
                verticallyExposed=dict(open_faces), mineralExamples=examples, poolColumns=len(pools),
                waterSamples=pools, regionHashes=reader.hashes)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.output.resolve().is_relative_to(args.run.resolve()):
        raise ValueError('Choose a new file outside the fixture')
    report = inspect(args.run.resolve())
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')
    print({k:v for k,v in report.items() if k not in ('waterSamples','regionHashes','receipt')})
    print('Water sample', report['waterSamples'][:1])
