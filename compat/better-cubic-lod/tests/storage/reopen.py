"""Check a closed 64³ server save using the exact deployed JAR on an isolated copy."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile

from inspect_packed import ROOT, groups

JAVA = """import dev.juyoung.bettercubiclod.PackedCubeStore;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
class Reopen {
    public static void main(String[] args) throws IOException {
        int count=0, missing=0;
        try (var file=new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of("expected"))));
             var store=PackedCubeStore.open(Path.of("copy"))) {
            if (store.width()!=4) throw new IOException("Expected 64x64x64 storage");
            for (int n=file.readInt();n>0;n--) {
                int x=file.readInt(), y=file.readInt(), z=file.readInt(), length=file.readInt();
                byte[] data=store.read(x,y,z);
                if (length<0) {
                    if (data!=null) throw new IOException("Unexpected cube");
                    missing++;
                } else {
                    byte[] expected=new byte[length];
                    file.readFully(expected);
                    if (!Arrays.equals(expected,data)) throw new IOException("Mismatch at "+x+","+y+","+z);
                    count++;
                }
            }
            if (file.read()!=-1 || count==0 || missing==0) throw new IOException("Incomplete check");
        }
        System.out.println("Verified saved cubes="+count+", absent slots="+missing);
    }
}
"""

def verify(run, jdk):
    receipt=json.loads((run/'validation-evidence.json').read_bytes())
    assert receipt['success'] and receipt['processExit']==0
    manifest=(run/'input-manifest.json').read_bytes()
    assert hashlib.sha256(manifest).hexdigest()==receipt['inputManifestSha256']
    mods=json.loads(manifest)['sha256']
    name,=(Path(key).name for key in mods if key.startswith('mods/bettercubiclod-'))
    build={'bettercubiclod-1.0.6-td5-experimental.jar':'ready7',
           'bettercubiclod-1.0.7-td5-experimental.jar':'ready8'}[name]
    jar=ROOT/'build/og-regional/build/cubic-bench'/build/name
    assert hashlib.sha256(jar.read_bytes()).hexdigest()==json.loads(manifest)['sha256']['mods/'+name]
    cubes=run/'world/cubes'
    assert (cubes/'bcl-packed-v1.marker').read_bytes()==b'BCL4:2:4'
    assert not any(cubes.glob('*.pending')) and not any(cubes.glob('*.saving'))
    with tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parent) as tmp:
        work=Path(tmp)
        copy=work/'copy'
        shutil.copytree(cubes,copy)
        regions=sorted(copy.glob('*.bcl4'))
        with (work/'expected').open('xb') as stream:
            stream.write(struct.pack('>i',4096*len(regions)))
            for f in regions:
                records={(x,y,z):raw for entries,_,_ in groups(f,2,4) for (x,z),y,raw in entries.values()}
                rx,ry,rz=map(int,f.name.split('.')[1:-1])
                for i in range(4096):
                    pos=(rx*16+(i&15),ry*16+(i>>8),rz*16+((i>>4)&15))
                    raw=records.pop(pos,None)
                    stream.write(struct.pack('>iiii',*pos,-1 if raw is None else len(raw)))
                    if raw is not None:
                        stream.write(raw)
                assert not records
        (work/'Reopen.java').write_text(JAVA,encoding='utf8')
        subprocess.run([jdk/'bin/java','-cp',jar,'Reopen.java'],check=True,cwd=work)

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jdk',type=Path,required=True)
    parser.add_argument('run',type=Path)
    args=parser.parse_args()
    if not __debug__:
        parser.error('Enable assertions')
    verify(args.run.resolve(),args.jdk.resolve())
