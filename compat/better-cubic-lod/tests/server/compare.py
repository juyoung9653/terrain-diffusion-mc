"""Read matched TD5 dedicated server captures. Keep surface and later arrivals separate."""
from collections import Counter
import argparse
import gzip
import json
from math import prod
from pathlib import Path
import struct

BASE = Path(__file__).resolve().parents[4] / 'build/og-regional/build/structure-density'

def read(name):
    p = BASE / name
    receipt = json.loads((p / 'validation-evidence.json').read_bytes())
    assert receipt['processExit'] == 0 and receipt['success'] and receipt['probeStatus'] == 'success'
    report = json.loads((p / 'world/cubic-bench.json').read_bytes())
    assert report['status'] == 'success' and report['measureFull'] == 64 and report['lit'] == 64
    surface = {(r['x'],r['z']): r for r in json.loads((p / 'world/cubic-surface.json').read_bytes())}
    details = []
    if 'detailBounds' in report:
        records = iter(struct.iter_unpack('>IBB',gzip.decompress((p/'world/cubic-details.bin.gz').read_bytes())))
        for bounds in report['detailBounds']:
            count = prod(b-a+1 for a,b in zip(bounds[:3],bounds[3:]))
            rows = []
            for _ in range(count):
                idx,sky,light = next(records)
                rows.append((report['detailPalette'][idx],sky,light))
            details.append(rows)
        assert next(records,None) is None
    return report,surface,details

def compare(a,b):
    r1,s1,d1 = read(a)
    r2,s2,d2 = read(b)
    for k in ('seed','profile','structures','minY','maxYExclusive','generator','streams','scale'):
        assert r1[k] == r2[k], k
    assert len(s1)==len(s2)==16384 and s1.keys()==s2.keys()
    assert not r1['bcc'] and r2['bcc'] and r2['measuredFullCubes']==396
    shown = ('warmInitiallyFull','measureInitiallyFull','initialMeasuredFullCubes','warmNanos','measureNanos','walkingInitial',
             'walkingFull','walkingLowestSection','walkingNanos','descentInitial','descentFull',
             'descentLowestSection','descentNanos','towerCubes','refineryCubes','structureNanos',
             'structureFull','structureInitial','preserved','prefetch','detailLoaded','structureStarts','slabs')
    for name,r in ((a,r1),(b,r2)):
        print(name,{k:r[k] for k in shown if k in r},
              'columns/s',round(64e9/r['measureNanos'],4),'seconds incl warmup',(r['measureNanos']+r['warmNanos'])/1e9)
    print('Surface differences', {k:sum(r[k]!=s2[i][k] for i,r in s1.items()) for k in next(iter(s1.values()))})
    print('Candidate air tops',sum('air}' in r['block'] for r in s2.values()))
    if d2:
        assert r1['detailBounds']==r2['detailBounds']
        print('Same starts',r1['structureStarts']==r2['structureStarts'])
        # Keep the interior stream separate from the waterlogged slab that blocks it.
        x0,y0,z0,x1,y1,z1=r1['detailBounds'][1]
        def cell(x,y,z):
            assert x0<=x<=x1 and y0<=y<=y1 and z0<=z<=z1
            return ((y-y0)*(z1-z0+1)+z-z0)*(x1-x0+1)+x-x0
        def under_water(row):
            return row[0].startswith('Block{terrain_slabs:deepslate_slab}') and 'waterlogged=true' in row[0]
        targets=[i for i,row in enumerate(d1[1]) if under_water(row)]
        assert len(targets)>0
        print('Refinery waterlogged slabs',len(targets),'exact matches',
              sum(d1[1][i][0]==d2[1][i][0] for i in targets),'candidate total',sum(map(under_water,d2[1])))
        for name,rows in ((a,d1[1]),(b,d2[1])):
            print(name,'water in shaft',sum('minecraft:water}' in rows[cell(979,y,-1014)][0] for y in range(-10,-6)))
        for label,x,y in zip(('tower','refinery','descent'),d1,d2,strict=True):
            assert len(x)==len(y)
            diff = Counter((l[0],r[0]) for l,r in zip(x,y) if l[0]!=r[0])
            print(label,len(x),'different block, sky, light',
                  [sum(l[i]!=r[i] for l,r in zip(x,y)) for i in range(3)],'top changes',diff.most_common(5))
            for name,rows in ((a,x),(b,y)):
                print(name,'common blocks',Counter(k[0].split('}')[0][6:] for k in rows).most_common(6))
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('control')
    p.add_argument('candidate')
    args=p.parse_args()
    compare(args.control,args.candidate)
