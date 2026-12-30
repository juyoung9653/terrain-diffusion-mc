"""Compile independent Java storage checks and optionally round-trip an isolated MCA fixture."""
import argparse
from pathlib import Path
import struct
import subprocess
import tempfile
import zlib

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[3]
SRC=HERE.parents[1]/'src/main/java/dev/juyoung/bettercubiclod/PackedColumnStore.java'


def snapshot(region,target):
    count=0
    with target.open('xb') as out:
        out.write(bytes(4))
        for path in sorted(region.glob('r.*.mca')):
            rx,rz=map(int,path.name.split('.')[1:-1])
            data=path.read_bytes()
            if not data:
                continue
            used={0,1}
            for slot,entry in enumerate(struct.unpack_from('>1024I',data)):
                if not entry:
                    continue
                pos,sectors=divmod(entry,256)
                assert sectors and (pos+sectors)*4096<=len(data)
                occupied=set(range(pos,pos+sectors))
                assert not used.intersection(occupied)
                used.update(occupied)
                start=pos*4096
                size,codec=struct.unpack_from('>IB',data,start)
                assert 1<size<=4096*sectors-4 and codec==2
                dec=zlib.decompressobj()
                raw=dec.decompress(data[start+5:start+size+4])
                assert dec.eof and not dec.unused_data
                out.write(struct.pack('>iii',rx*32+(slot&31),rz*32+(slot>>5),len(raw)))
                out.write(raw)
                count+=1
        assert count>0
        out.seek(0)
        out.write(struct.pack('>i',count))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jdk',type=Path)
    parser.add_argument('--world',type=Path,help='Dedicated test world with region/*.mca, read only')
    parser.add_argument('--output',type=Path,help='Optional new, empty destination inside build')
    args=parser.parse_args()
    if not __debug__:
        parser.error('Assertions are required')
    def tool(name):
        return args.jdk/'bin'/name if args.jdk else name
    with tempfile.TemporaryDirectory(dir=HERE) as tmp:
        work=Path(tmp)
        subprocess.run([tool('javac'),'-encoding','UTF-8','--release','21','-proc:none','-d',work,
                        SRC,HERE/'ColumnCheck.java'],check=True,cwd=work)
        cmd=[tool('java'),'-cp',work,'ColumnCheck',work]
        if args.world:
            snapshot(args.world/'region',work/'input.dat')
            output=work/'roundtrip'
            if args.output:
                output=args.output.resolve()
                assert output.is_relative_to((ROOT/'build').resolve()) and not output.exists()
                output.mkdir(parents=True)
            cmd.extend([work/'input.dat',output])
        subprocess.run(cmd,check=True,cwd=work)
        if args.world:
            files=list((output/'region').glob('*.bclc'))
            print('Packed files',len(files),'bytes',sum(p.stat().st_size for p in files))
