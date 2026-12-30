"""Run with Python 3.10+ and Java 21. Only the copy inside TemporaryDirectory is writable."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

from inspect_packed import ROOT, nbt_fields, records
from run import HERE, SRC


def modify(raw, x, y, z):
    """Change just the chosen grass block's palette index to dirt in the original cube NBT."""
    fields = nbt_fields(raw)
    palette = {int(k[2]): v[3] for k, v in fields.items()
               if len(k) == 4 and k[:2] == ('block_states','palette') and k[3] == 'Name'}
    dirt = next((k for k, v in palette.items() if v == 'minecraft:dirt'), None)
    if dirt is None:
        return None
    bits = max(4, (len(palette)-1).bit_length())
    slots = 64 // bits
    kind, start, end, _ = fields['block_states','data']
    assert kind == 12 and end-start == 4+8*((4096+slots-1)//slots)
    idx = (y&15)*256+(z&15)*16+(x&15)
    offset = start+4+8*(idx//slots)
    shift = bits*(idx%slots)
    mask = (1 << bits)-1
    word = struct.unpack_from('>Q', raw, offset)[0]
    if palette[word >> shift & mask] != 'minecraft:grass_block':
        return None
    changed = (word & ~(mask << shift)) | (dirt << shift)
    assert changed != word and (changed ^ word) & ~(mask << shift) == 0
    return raw[:offset]+struct.pack('>Q', changed)+raw[offset+8:]


def fixture(world, work):
    directory = world/'cubes'
    marker = directory/'bcl-packed-v1.marker'
    assert marker.read_bytes().strip() == b'BCL4'
    assert not any(directory.glob('*.pending')) and not any(directory.glob('*.saving'))
    legacy = (work/'legacy')
    legacy.mkdir()
    shutil.copyfile(marker, legacy/marker.name)
    original = {}
    for region in sorted(directory.glob('*.bcl4')):
        copy = legacy/region.name
        shutil.copyfile(region, copy)
        for (x,z), group, _ in records(copy):
            for y, raw in group.items():
                assert (x,y,z) not in original
                original[x,y,z] = raw

    cols = {(x,z) for x in range(62,70) for z in range(-76,-68)}
    cubes = {p: raw for p, raw in original.items() if (p[0],p[2]) in cols}
    surface = {(r['x'],y,r['z']) for r in json.loads((world/'cubic-windows.json').read_bytes())
               if (r['x'],r['z']) in cols for y in range(r['min'],r['max']+1)}
    assert len(surface) == 396 and surface <= cubes.keys()
    assert all(nbt_fields(cubes[p])['status',][3] == 5 for p in surface)
    edits = {}
    done = set()
    for row in json.loads((world/'cubic-surface.json').read_bytes()):
        x,y,z = row['x'],row['y'],row['z']
        pos = x//16,y//16,z//16
        col = x//16,z//16
        if pos not in surface or col in done or row['block'] != 'Block{minecraft:grass_block}[snowy=false]':
            continue
        data = modify(cubes[pos], x,y,z)
        if data is not None:
            edits[pos] = data
            done.add(col)
    assert done == cols and len(edits) == 64

    with (work/'fixture').open('xb') as out:
        for values in (original, cubes, {p:cubes[p] for p in surface}, edits):
            out.write(struct.pack('>i', len(values)))
            for x,y,z in sorted(values, key=lambda p:(p[0],p[2],p[1])):
                data = values[x,y,z]
                out.write(struct.pack('>iiii',x,y,z,len(data)))
                out.write(data)
    print('world',world,'fixture SHA256',hashlib.sha256((work/'fixture').read_bytes()).hexdigest(),
          'store SHA256',hashlib.sha256(SRC.read_bytes()).hexdigest(),flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path,
                        default=ROOT/'build/og-regional/build/structure-density/BclBenchSlabB/world')
    parser.add_argument('--jdk', type=Path)
    parser.add_argument('--rounds', type=int, default=7)
    args = parser.parse_args()
    if not __debug__ or args.rounds < 5 or args.rounds%2 != 1:
        parser.error('Run with assertions enabled and an odd number of rounds >= 5')
    def tool(name):
        return args.jdk/'bin'/name if args.jdk else name
    with tempfile.TemporaryDirectory(dir=HERE) as tmp:
        work = Path(tmp)
        fixture(args.world, work)
        subprocess.run([tool('javac'),'-encoding','UTF-8','--release','21','-proc:none','-d',work,
                        SRC,HERE/'StorageCheck.java',HERE/'PackedBenchmark.java'],check=True)
        subprocess.run([tool('java'),'-Xms512m','-Xmx512m','-cp',work,'PackedBenchmark',work,
                        str(args.rounds)],check=True)
