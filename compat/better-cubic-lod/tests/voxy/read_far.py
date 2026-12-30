from client import RUNS,BENCH,HERE,INST,VOXY,JAVAC,launch
import json,os,subprocess,tempfile,zipfile,shutil,sys,re
from pathlib import Path

java="""
import java.nio.*;
import java.util.*;
import org.rocksdb.*;
import org.lwjgl.util.zstd.Zstd;
public class ReadFar {
    static int state(RocksDB db,ColumnFamilyHandle cf,int bx,int by,int bz,int level) throws Exception {
        int x=bx>>level, y=by>>level, z=bz>>level;
        long key=((long)level<<60)|(((y>>5)&255L)<<52)|(((z>>5)&0xffffffL)<<28)|(((x>>5)&0xffffffL)<<4);
        byte[] raw=db.get(cf,ByteBuffer.allocate(8).putLong(key).array());
        if(raw==null) return -1;
        ByteBuffer input=ByteBuffer.allocateDirect(raw.length).put(raw).flip();
        ByteBuffer b=ByteBuffer.allocateDirect(330000).order(ByteOrder.LITTLE_ENDIAN);
        long size=Zstd.ZSTD_decompress(b,input);
        int slot=((y&31)<<10)|((z&31)<<5)|(x&31);
        // CompactLod0 stores the palette before split low/high index bytes.
        if(level==0 && size>=24 && b.getLong(0)==0x564f58594c303031L) {
            int count=(int)(b.getLong(16)&65535), start=24+8*count;
            if (Zstd.ZSTD_isError(size) || b.getLong(8)!=key || count<1 ||
                    size!=start+(count==1?0:count<=256?32768:65536))
                throw new IllegalStateException("Invalid compact Voxy frame "+size);
            int index=count==1?0:Byte.toUnsignedInt(b.get(start+slot));
            if(count>256) index|=Byte.toUnsignedInt(b.get(start+32768+slot))<<8;
            if(index>=count) throw new IllegalStateException("Compact palette index");
            return (int)((b.getLong(24+index*8)>>>27)&0xfffff);
        }
        if (Zstd.ZSTD_isError(size) || b.getLong(0)!=key || size!=65552+8*(b.getLong(8)&65535))
            throw new IllegalStateException("Invalid Voxy frame "+size);
        int index=Short.toUnsignedInt(b.getShort(16+slot*2));
        if(index>=(b.getLong(8)&65535)) throw new IllegalStateException("Palette index");
        return (int)((b.getLong(65552+index*8)>>>27)&0xfffff);
    }
    public static void main(String[] args) throws Exception {
        RocksDB.loadLibrary();
        List<ColumnFamilyHandle> handles=new ArrayList<>();
        List<ColumnFamilyDescriptor> families=List.of(new ColumnFamilyDescriptor(RocksDB.DEFAULT_COLUMN_FAMILY),
            new ColumnFamilyDescriptor("world_sections".getBytes()),new ColumnFamilyDescriptor("id_mappings".getBytes()));
        try(var opts=new DBOptions();var db=RocksDB.openReadOnly(opts,args[0],families,handles)) {
            try {
                for(int i=1;i<args.length;i+=3) {
                    int x=Integer.parseInt(args[i]),y=Integer.parseInt(args[i+1]),z=Integer.parseInt(args[i+2]);
                    var cf=handles.get(1);
                    System.out.printf("%d %d %d %d %d %d %d %d %d %d%n",x,y,z,state(db,cf,x,y,z,4),state(db,cf,x,y-16,z,4),
                        state(db,cf,x,y,z,3),state(db,cf,x,y,z,2),state(db,cf,x,y,z,1),state(db,cf,x,y,z,0),state(db,cf,x,y-32,z,4));
                }
            } finally { handles.forEach(ColumnFamilyHandle::close); }
        }
    }
}
"""
assert re.fullmatch('v[0-9]+',sys.argv[1])
run=RUNS/sys.argv[1]
assert json.loads((run/'launch-result.json').read_bytes())['exit_code']==0
rows=json.loads((run/'voxy-sample.json').read_bytes())['rows']
db,=(run/'saves/BclVoxyFresh/voxy').glob('*/storage')
rock,=(INST/'mods').glob('terrain-diffusion-external-voxy-rocksdbjni-10.2.1.jar')
with tempfile.TemporaryDirectory(dir=BENCH) as tmp:
    path=Path(tmp)
    shutil.copytree(db,path/'data')
    lw=launch.DEFAULT_LIBRARIES/'org/lwjgl'
    with zipfile.ZipFile(VOXY) as jar:
        (path/'zstd.jar').write_bytes(jar.read('META-INF/jarjar/lwjgl-zstd-3.3.3.jar'))
        (path/'lwjgl_zstd.dll').write_bytes(jar.read('lwjgl_zstd.dll'))
    with zipfile.ZipFile(lw/'lwjgl-natives-windows/3.3.3/lwjgl-natives-windows-3.3.3.jar') as jar:
        (path/'lwjgl.dll').write_bytes(jar.read(next(k for k in jar.namelist() if k.endswith('lwjgl.dll'))))
    cp=os.pathsep.join(map(str,[rock,lw/'lwjgl/3.3.3/lwjgl-3.3.3.jar',path/'zstd.jar',path]))
    (path/'ReadFar.java').write_text(java)
    subprocess.run([JAVAC,'-proc:none','--release','21','-cp',cp,'-d',path,path/'ReadFar.java'],check=True,cwd=path)
    result=subprocess.check_output([JAVAC.with_name('java.exe'),'-Djava.library.path='+tmp,'-Djava.io.tmpdir='+tmp,
        '-cp',cp,'ReadFar','data',*[str(row[k]) for row in rows for k in ('x','y','z')]],cwd=path,text=True)
    cells=[]
    for row,line in zip(rows,result.splitlines(),strict=True):
        x,y,z,far,lower,d3,d2,d1,d0,below32=map(int,line.split())
        assert (x,y,z)==tuple(row[k] for k in ('x','y','z'))
        cells.append(dict(x=x,y=y,z=z,live4=row['farStateId'],stored4=far,below4=lower,stored3=d3,stored2=d2,stored1=d1,stored0=d0,below32=below32))
    print("Stored far blocks",sum(r["stored4"]>0 for r in cells),"of",len(cells),"live/stored match",sum(r["live4"]==r["stored4"] for r in cells))
    with (run/'voxy-far-cells.json').open('x',encoding='utf8') as f: json.dump(cells,f,indent=2)
