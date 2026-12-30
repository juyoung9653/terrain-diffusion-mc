"""Compare two settled Orogeny audits and check the persisted currents in their saved chunks."""
from pathlib import Path
import argparse
import gzip
import json
import struct
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/'tools'))
from chunk_profile.compare_rpg import raw_chunk, nbt_fields
from build_evidence import read_validation, source_fingerprint


def stored_currents(world, chunks):
    values={}
    for x,z in chunks:
        raw=raw_chunk(world,x,z)
        tags=nbt_fields(raw)
        if tags['Status',][3]!='minecraft:full':
            raise ValueError(f'Chunk {x},{z} not FULL')
        record=tags.get(('terrain_diffusion_surface_currents',))
        if record is None:
            continue
        kind,start,end,_=record
        count=struct.unpack_from('>i',raw,start)[0]
        if kind!=12 or end-start!=4+count*8:
            raise ValueError('Invalid surface current data')
        for k in range(count):
            index,vz,vx,water,bed=struct.unpack_from('>Hbbhh',raw,start+4+8*k)
            pos=(x*16+(index&15),z*16+(index>>4))
            if pos in values or index>255:
                raise ValueError('Invalid stored column')
            values[pos]=(bed,water,vx,vz)
    return values


def summarize(run):
    read_validation(run/'validation-evidence.json',source_fingerprint(ROOT),ROOT)
    world=run/'world'
    data=json.loads((world/'orogeny-audit.json').read_bytes())
    stored=stored_currents(world,data['chunks'])
    marker=nbt_fields(gzip.decompress((world/'data/terrain_diffusion_orogeny_rivers.dat').read_bytes()))
    if any(marker[k,][3]!=data[v] for k,v in [('seed','seed'),('scale','scale'),('lowerSources','lower')]):
        raise ValueError('Saved profile differs from live server')
    columns={(r['x'],r['z']):r for r in data['columns']}
    before={(r['x'],r['z']):r for r in data['beforeTicks']}
    if columns.keys()!=before.keys():
        raise ValueError('Incomplete post-tick observations')
    saved=0
    risk=set()
    wall=set()
    leaks=set()
    wet_now=set()
    recharge=set()
    equal=set()
    broken=set()
    for pos,c in columns.items():
        plan=c['plan']
        if entry:=c.get('current'):
            expected=(entry['bedY'],entry['waterY'],round(entry['flowX']*127),round(entry['flowZ']*127))
            if stored.get(pos)!=expected:
                raise ValueError(f'Current changed on disk at {pos}')
            saved+=1
        if plan['lower'] and c['actualWater']>plan['water']:
            recharge.add(pos)
        downstream=columns.get((pos[0]+plan['dx'],pos[1]+plan['dz']))
        if downstream and (plan['dx'] or plan['dz']) and not c['connected']:
            broken.add(pos)
        for b in c['banks']:
            key=b['x'],b['z'],b['y']
            if 62<=b['target']<plan['original'] and not plan['mouth'] and not plan['link'] and (plan['dx'] or plan['dz']):
                risk.add(pos)
            elif b['target']==plan['original']:
                equal.add(pos)
            if b['y']>b['target']:
                if b['solid']: wall.add(key)
                if b['wet']:
                    leaks.add(key)
                    if not any((q['x'],q['z'],q['y'])==key and q['wet'] for q in before[pos]['banks']):
                        wet_now.add(key)
    return data, columns, dict(sites=data['sites'],chunks=len(data['chunks']),
            ticks=data['endTick']-data['startTick'], sampled=len(columns), liveFlow=data['currents'],
            storedFlowVerified=saved, risk=len(risk), equalWithoutRisk=len(equal-risk),
            lowered=data['lowered'],missingWater=data['missingWater'],missingBeds=data['missingBeds'],
            wallsAbovePlannedBank=len(wall),wetAbovePlannedBank=len(leaks),newWetAfterTicks=len(wet_now),
            recharged=len(recharge),disconnectedDownstream=len(broken),coastalLinks=data['coastalLinks'],
            controls=data['controlAfterTicks'],examples=dict(spill=sorted(leaks)[:4],gaps=sorted(broken)[:4],
            lowered=sorted(k for k,v in columns.items() if v['plan']['lower'])[:4]))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('a')
    parser.add_argument('b',nargs='?')
    args=parser.parse_args()
    directory=ROOT/'build/structure-density'
    a,aa,am=summarize(directory/args.a)
    result={'A':am}
    if args.b:
        b,bb,bm=summarize(directory/args.b)
        if a['lower'] or not b['lower'] or a['sites']!=b['sites'] or a['chunks']!=b['chunks'] or aa.keys()!=bb.keys():
            raise ValueError('Different sampling sites')
        result['B']=bm
        for key,c in bb.items():
            h=c['plan']
            old=aa[key]['plan']
            if not (old['water']==h['original']==h['water']+int(h['lower'])
                    and old['bed']==h['bed']+int(h['lower'])):
                raise ValueError(f'Different plan or wrong lowering at {key}')
        result['pairedColumns']=len(aa)
    print(json.dumps(result,indent=2))


if __name__=='__main__':
    main()
