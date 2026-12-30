import dev.juyoung.bettercubiclod.PackedColumnStore;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class ColumnCheck {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
    private static Path fresh(Path root) throws IOException {
        Files.writeString(Files.createDirectories(root.resolve("cubes")).resolve("bcl-packed-v1.marker"),"BCL4:2:4");
        Path path=root.resolve("region");
        check(PackedColumnStore.open(path)==null);
        check(PackedColumnStore.enableNewWorld(path));
        check(!PackedColumnStore.enableNewWorld(path));
        return path;
    }
    private interface Checked { void run() throws IOException; }
    private static void reject(Checked test) throws IOException {
        try { test.run(); } catch(IOException expected) { return; }
        throw new AssertionError("Expected rejection");
    }

    private static void roundTrip(Path dir,Path input) throws IOException {
        for (boolean writing : new boolean[]{true,false}) {
            try (DataInputStream in=new DataInputStream(new BufferedInputStream(Files.newInputStream(input)));
                 PackedColumnStore store=PackedColumnStore.open(dir)) {
                int count=in.readInt();
                for (int i=0;i<count;i++) {
                    int x=in.readInt(),z=in.readInt();
                    byte[] data=new byte[in.readInt()];
                    in.readFully(data);
                    if (writing) store.write(x,z,data);
                    else check(store.has(x,z) && Arrays.equals(store.read(x,z),data));
                }
                check(in.read()==-1);
                if (!writing) System.out.println("Verified all "+count+" raw column NBT payloads on disk.");
            }
        }
    }

    private static void general(Path root) throws IOException {
        Path legacy=Files.createDirectories(root.resolve("legacy/region"));
        Files.writeString(legacy.resolve("r.0.0.mca"),"existing");
        Files.writeString(Files.createDirectories(root.resolve("legacy/cubes")).resolve("bcl-packed-v1.marker"),"BCL4:2:4");
        check(!PackedColumnStore.enableNewWorld(legacy));
        check(PackedColumnStore.open(legacy)==null);
        Path existing=Files.createDirectories(root.resolve("existing/cubes"));
        Files.writeString(existing.resolve("bcl-packed-v1.marker"),"BCL4:2:4");
        Files.writeString(existing.resolve("r.0.0.0.bcl4"),"existing");
        check(!PackedColumnStore.enableNewWorld(root.resolve("existing/region")));
        Path dir=fresh(root.resolve("test"));
        Path recovery=fresh(root.resolve("restart"));
        Random random=new Random(3709);
        byte[] large=new byte[3<<20];
        random.nextBytes(large);
        byte[] a={5,6,7};
        try (PackedColumnStore s=PackedColumnStore.open(dir,true)) {
            check(!s.has(-1,-1));
            s.write(-1,-1,a);
            s.write(-2,-1,new byte[]{8});
            s.write(-3,-1,new byte[0]);
            a[0]=9;
            check(s.read(-1,-1)[0]==5);
            s.flush();
            byte[] value=s.read(-1,-1);
            value[0]=4;
            check(s.read(-1,-1)[0]==5);
            s.write(-1,-1,a);
            s.write(-2,-1,null);
            check(!s.has(-2,-1) && s.read(-2,-1)==null);
            for (String name:List.of("r.-1.-1.bclc","r.-1.-1.bclc.pending"))
                Files.copy(dir.resolve(name),recovery.resolve(name));
            Files.write(recovery.resolve("r.-1.-1.bclc.pending"),new byte[]{7,8},StandardOpenOption.APPEND);
            s.flush();
            check(Arrays.equals(s.read(-1,-1),a) && s.read(-3,-1).length==0);
            for (int i=0;i<20;i++) s.write(i*32,63,a);
            s.write(72,-65,large);
        }
        for (Path p:List.of(dir,recovery,recovery)) {
            try (PackedColumnStore s=PackedColumnStore.open(p)) {
                check(!s.has(-2,-1) && Arrays.equals(a,s.read(-1,-1)) && s.read(-3,-1).length==0);
                if (p.equals(dir)) {
                    check(Arrays.equals(s.read(72,-65),large));
                    for (int i=0;i<20;i++) check(Arrays.equals(a,s.read(i*32,63)));
                }
            }
        }
        Path bad=dir.resolve("r.-1.-1.bclc");
        byte[] bytes=Files.readAllBytes(bad);
        bytes[bytes.length-1]^=1;
        Files.write(bad,bytes);
        reject(()->{try(var s=PackedColumnStore.open(dir)){s.read(-1,-1);}});
        bytes[32]^=1;
        Files.write(bad,bytes);
        reject(()->{try(var s=PackedColumnStore.open(dir)){s.read(-1,-1);}});
        Files.writeString(dir.resolve("r.0.0.mca"),"mixed");
        reject(()->PackedColumnStore.open(dir));
    }
    public static void main(String[] args) throws IOException {
        general(Path.of(args[0]));
        if (args.length>1) roundTrip(fresh(Path.of(args[2])),Path.of(args[1]));
        System.out.println("ColumnCheck PASS");
    }
}
