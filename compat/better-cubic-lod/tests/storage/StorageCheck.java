import dev.juyoung.bettercubiclod.PackedCubeStore;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

public final class StorageCheck {
    record Pos(int x,int y,int z) {
        void write(PackedCubeStore s,byte[] b) throws IOException { s.write(x,y,z,b); }
        void compare(PackedCubeStore s,byte[] expected) throws IOException {
            if(!Arrays.equals(expected,s.read(x,y,z))) throw new AssertionError("Mismatch "+this);
        }
    }
    static void check(boolean yes) { if (!yes) throw new AssertionError(); }
    interface Test { void run() throws IOException; }
    static void reject(Test test) throws IOException {
        try {test.run();}
        catch(IOException expected){return;}
        throw new AssertionError("Invalid input was accepted");
    }
    static void verify(Path data,Map<Pos,byte[]> expected) throws IOException {
        try(var s=PackedCubeStore.open(data)) {
            check(s!=null);
            for(var entry:expected.entrySet())entry.getKey().compare(s,entry.getValue());
        }
        try(var files=Files.list(data)){
            check(files.noneMatch(p->p.toString().endsWith(".pending")||p.toString().endsWith(".saving")));
        }
    }
    static void replay(Path test) throws IOException {
        Path source=test.resolve("journal"),recovery=test.resolve("recovery");
        Path pending=source.resolve("r.-1.0.0.bcl4.pending");
        Pos a=new Pos(-1,0,0),b=new Pos(-1,3,0);
        try(var s=PackedCubeStore.open(source)){
            a.write(s,new byte[]{7});
            b.write(s,new byte[]{4});
            s.flush();
            a.write(s,new byte[]{3});
            b.write(s,null);
            Files.createDirectory(recovery);
            try(var files=Files.list(source)){
                for(var file:files.toList())Files.copy(file,recovery.resolve(file.getFileName()));
            }
            Files.write(recovery.resolve(pending.getFileName()),new byte[]{1,2,3},StandardOpenOption.APPEND);
        }
        Map<Pos,byte[]> expected=new HashMap<>();
        expected.put(a,new byte[]{3});expected.put(b,null);
        verify(recovery,expected);
        verify(recovery,expected);
        Path file=recovery.resolve("r.-1.0.0.bcl4");
        byte[] bytes=Files.readAllBytes(file);
        bytes[4096]^=1;
        Files.write(file,bytes);
        reject(()->{try(var s=PackedCubeStore.open(recovery)){a.compare(s,new byte[]{3});}});
    }
    static void test(Path test) throws IOException {
        Path existing=Files.createDirectory(test.resolve("legacy"));
        Path legacy=Files.write(existing.resolve("r.0.0.0.mcr3d"),new byte[]{99});
        check(PackedCubeStore.open(existing)==null);
        check(Files.readAllBytes(legacy)[0]==99);
        check(!Files.exists(existing.resolve("bcl-packed-v1.marker")));
        Path data=test.resolve("fresh");
        System.setProperty("bettercubiclod.pack","false");
        check(PackedCubeStore.open(data)==null && Files.notExists(data));
        System.clearProperty("bettercubiclod.pack");
        Random rand=new Random(514);
        Map<Pos,byte[]> expected=new LinkedHashMap<>();
        try(var s=PackedCubeStore.open(data)){
            check(s!=null);
            for(int ry=-10;ry<=10;ry++)for(int dy=0;dy<16;dy++){
                Pos p=new Pos(-17,ry*16+dy,16);
                byte[] b=new byte[dy==0 ? 0 : dy==2 ? 20777 : rand.nextInt(800)];
                rand.nextBytes(b);expected.put(p,b.clone());p.write(s,b);
                if(b.length!=0)b[0]^=1;
                p.compare(s,expected.get(p));
            }
            s.flush();
        }
        System.setProperty("bettercubiclod.pack","false");
        verify(data,expected);
        try(var s=PackedCubeStore.open(data)){
            Pos p=new Pos(-17,-2,16);
            byte[] large=new byte[4200000];rand.nextBytes(large);
            p.write(s,large);expected.put(p,large);
            Pos removed=new Pos(-17,-3,16);
            removed.write(s,null);expected.put(removed,null);
            removed.compare(s,null);
        }
        verify(data,expected);
        System.clearProperty("bettercubiclod.pack");
        replay(test);
        Path marker=data.resolve("bcl-packed-v1.marker");
        check(Files.readString(marker).equals("BCL4:2:4"));
        for (String removedFormat : List.of("BCL4", "BCL4:2:2")) {
            Files.writeString(marker,removedFormat);
            reject(()->PackedCubeStore.open(data));
            check(Files.readString(marker).equals(removedFormat));
        }
        Files.writeString(marker,"BCL4:2:4");
        Path wrongHeader=data.resolve("r.-2.0.1.bcl4");
        byte[] bytes=Files.readAllBytes(wrongHeader);
        ByteBuffer.wrap(bytes).putInt(12,2);
        Files.write(wrongHeader,bytes);
        reject(()->{try(var store=PackedCubeStore.open(data)){store.read(-17,0,16);}});
        check(Arrays.equals(bytes,Files.readAllBytes(wrongHeader)));
        Files.write(data.resolve("r.0.0.0.mcr3d"),new byte[0]);
        reject(()->PackedCubeStore.open(data));
    }
    static void captured(Path root,Path input) throws IOException {
        Path dir=root.resolve("captured-"+input.getFileName());
        Map<Pos,byte[]> expected=new LinkedHashMap<>();
        try(var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(input)));
            var s=PackedCubeStore.open(dir)){
            int count=in.readInt();
            for(int i=0;i<count;i++){
                var p=new Pos(in.readInt(),in.readInt(),in.readInt());
                byte[] data=new byte[in.readInt()];
                in.readFully(data);check(expected.put(p,data)==null);
                p.write(s,data);
            }
            check(in.read()==-1);
        }
        verify(dir,expected);
        long total=0;int count=0;
        try(var files=Files.list(dir)){
            for(var f:files.filter(p->p.toString().endsWith(".bcl4")).toList()){
                total+=Files.size(f);count++;
            }
        }
        System.out.println("roundtrip "+input.getFileName()+" entries="+expected.size()+" regions="+count+" disk="+total+" payloadSectors="+(total-count*8192L));
        try(var s=PackedCubeStore.open(dir)){
            try(var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(input.resolveSibling(input.getFileName()+".edits"))))){
                int n=in.readInt();
                for(int i=0;i<n;i++){
                    var p=new Pos(in.readInt(),in.readInt(),in.readInt());
                    byte[] bytes=new byte[in.readInt()];in.readFully(bytes);
                    check(expected.containsKey(p) && !Arrays.equals(expected.get(p),bytes));
                    expected.put(p,bytes);
                    p.write(s,bytes);
                }
                check(n==64 && in.read()==-1);
            }
        }
        verify(dir,expected);
        System.out.println("after 64 edits and reopen: "+expected.size()+" matched");
    }
    public static void main(String[] args) throws IOException {
        Path root=Files.createDirectory(Path.of(args[0]));
        test(root);
        for(int i=1;i<args.length;i++)captured(root,Path.of(args[i]));
        System.out.println("StorageCheck PASS");
    }
}
