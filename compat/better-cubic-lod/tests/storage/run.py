"""Run StorageCheck using Java 21. --bench points to a local cubic-bench/surface-space directory."""
import argparse
import struct
import subprocess
import tempfile
from pathlib import Path
import sys

HERE=Path(__file__).resolve().parent
SRC=HERE.parents[1]/'src/main/java/dev/juyoung/bettercubiclod/PackedCubeStore.java'


def fixtures(bench, work):
    sys.path.insert(0,str(bench))
    from cluster import load
    from edits import edits
    def save(file,items):
        with file.open('xb') as f:
            f.write(struct.pack('>i',len(items)))
            for (x,y,z),data in items.items():
                f.write(struct.pack('>iiii',x,y,z,len(data)))
                f.write(data)
    names=[]
    for name in ('BCCsurface1','BCCsurface2','cubicbcc3'):
        inputs={}
        for region,rows in load(name)[1].items():
            x,y,z=map(int,region.name.split('.')[1:-1])
            for slot,value in rows.items():
                inputs[(x*16+(slot&15),y*16+(slot>>8),z*16+(slot>>4&15))]=value
        save(work/name,inputs)
        save(work/(name+'.edits'),edits(name))
        names.append(work/name)
    return names


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bench',type=Path)
    parser.add_argument('--jdk',type=Path)
    args=parser.parse_args()
    def tool(name):
        return args.jdk/'bin'/name if args.jdk else name
    with tempfile.TemporaryDirectory(dir=HERE) as tmp:
        work=Path(tmp)
        subprocess.run([tool('javac'),'-encoding','UTF-8','--release','21','-proc:none','-d',work,
                        SRC,HERE/'StorageCheck.java'],check=True)
        additional=fixtures(args.bench,work) if args.bench else []
        subprocess.run([tool('java'),'-cp',work,'StorageCheck',work/'scratch',*additional],check=True)
