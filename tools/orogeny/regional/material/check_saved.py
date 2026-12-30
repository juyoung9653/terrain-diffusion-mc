"""Replay material selection only on the reported v4 world. Read-only, no terrain generation."""
from pathlib import Path
from functools import lru_cache
import argparse
import gzip
import os
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT/'tools'))
sys.path.insert(0, str(ROOT/'tools/structure_placement'))
from compare_orogeny import stored_currents, raw_chunk, nbt_fields
from ecology.compare_saved_vegetation import decode_chunk


def inputs(world):
    meta = nbt_fields(gzip.decompress((world/'data/terrain_diffusion_orogeny_rivers.dat').read_bytes()))
    assert tuple(meta[k,][3] for k in ('seed','scale','version')) == (6625205117135903454,2,4)

    @lru_cache(None)
    def read(cx, cz):
        raw = raw_chunk(world,cx,cz)
        fields = nbt_fields(raw)
        sections = {v[3]:k[1] for k,v in fields.items() if len(k)==3 and k[0]=='sections' and k[2]=='Y'}
        return decode_chunk(raw),fields,sections

    def block(x,y,z):
        return read(x//16,z//16)[0].block(x%16,y,z%16)

    def underwater(x,y,z):
        chunk,fields,sections = read(x//16,z//16)
        sec = chunk.sections[y//16]
        i = sec.block_values[(y%16)*256+(z%16)*16+x%16]
        key = ('sections',sections[y//16],'block_states','palette',str(i),'Properties')
        return all(fields.get(key+(k,), (None,)*4)[3]==v
                   for k,v in [('type','bottom'),('waterlogged','true'),('generated','true')])

    def mineral(x,y,z):
        return {'minecraft:sand':'SAND','minecraft:gravel':'GRAVEL'}.get(block(x,y,z),'-')

    for x in range(640,691):
        for z in range(-990,-954):
            for y in range(52,63):
                name = block(x,y,z)
                if name not in ('terrain_slabs:sand_slab','terrain_slabs:gravel_slab'): continue
                if not underwater(x,y,z) or mineral(x,y-1,z)=='-': continue
                slab = 'SAND' if name.endswith(':sand_slab') else 'GRAVEL'
                sides = []
                for dx,dz in [(1,0),(-1,0),(0,1),(0,-1)]:
                    lx,lz=x-dx,z-dz
                    if block(lx,y,lz)=='minecraft:water' or underwater(lx,y,lz):
                        sides.extend([mineral(x+dx,y,z+dz),mineral(lx,y-1,lz)])
                if (x,y,z)==(672,60,-972): assert slab=='SAND' and sides[:2]==['GRAVEL','GRAVEL']
                if (x,y,z)==(662,58,-960): assert slab=='SAND' and 'GRAVEL' not in sides
                yield ' '.join(['shore',slab,*sides])

    flows = stored_currents(world,[(x,z) for x in range(62,94) for z in range(-80,-71)])
    count = 0
    for (x,z),(bed,top,vx,vz) in flows.items():
        if not (992<=x<=1503 and -1268<=z<=-1138): continue
        count += 1
        if block(x,bed,z)=='minecraft:grass_block':
            assert top==bed+1 and block(x,top,z)=='minecraft:water'
            support = block(x,bed-1,z)
        elif block(x,bed+1,z)=='terrain_slabs:grass_slab':
            assert underwater(x,bed+1,z)
            support = block(x,bed,z)
        else: continue
        stable = support not in ('minecraft:air','minecraft:cave_air','minecraft:water')
        yield f'river {x} {z} {vx} {vz} {str(stable).lower()}'
    assert count==1242


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('world',type=Path)
    p.add_argument('td_jar',type=Path)
    p.add_argument('--java-home',type=Path,required=True)
    args=p.parse_args()
    base='com.github.xandergos.terraindiffusionmc.compat.terrainslabs'
    src=ROOT/'neoforge/src/main/java'/base.replace('.','/')/'BedSediment.java'
    with tempfile.TemporaryDirectory() as work:
        subprocess.run([args.java_home/'bin/javac','--release','21','-proc:none','-cp',args.td_jar,
                        '-d',work,src,Path(__file__).with_name('BedSedimentTest.java')],check=True)
        subprocess.run([args.java_home/'bin/java','-cp',work+os.pathsep+str(args.td_jar),
                        base+'.BedSedimentTest'],input='\n'.join(inputs(args.world)),text=True,check=True)


if __name__=='__main__':
    main()
