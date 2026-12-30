import dev.juyoung.bettercubiclod.PackedCubeStore;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Production storage, including durable flush. No game launch or OS cache eviction. */
public final class PackedBenchmark {
    static final String WIDTH = "bettercubiclod.packWidth", CACHE = "bettercubiclod.packCacheKiB";
    static final int[] WIDTHS = {1,2,4};
    static final String[] LABELS = {"save","sequential","random","repeatRandom","edit64","randomNoCache","sequentialNoCache"};
    static Map<StorageCheck.Pos,byte[]> read(DataInputStream in) throws IOException {
        Map<StorageCheck.Pos,byte[]> rows = new LinkedHashMap<>();
        int count = in.readInt();
        for (int i=0;i<count;i++) {
            var pos = new StorageCheck.Pos(in.readInt(),in.readInt(),in.readInt());
            byte[] bytes = new byte[in.readInt()];
            in.readFully(bytes);
            StorageCheck.check(rows.put(pos,bytes)==null);
        }
        return rows;
    }

    static void regression(Path dir,int width) throws IOException {
        System.setProperty(WIDTH,Integer.toString(width));
        StorageCheck.test(Files.createDirectory(dir));
        Path store = dir.resolve("mixed");
        var a = new StorageCheck.Pos(-4,-4,-4);
        var b = new StorageCheck.Pos(-1,-1,-1);
        var c = new StorageCheck.Pos(-4,-3,-4);
        try (var s=PackedCubeStore.open(store)) {
            StorageCheck.check(s.width()==width);
            a.write(s,new byte[]{1}); b.write(s,new byte[]{2}); c.write(s,new byte[]{3});
            s.flush();
            byte[] raw=s.read(a.x(),a.y(),a.z());
            raw[0]=9;
            a.compare(s,new byte[]{1});
            b.compare(s,new byte[]{2});
            a.write(s,new byte[]{4}); c.write(s,null);
            s.flush();
            a.compare(s,new byte[]{4}); b.compare(s,new byte[]{2}); c.compare(s,null);
        }
        System.setProperty(WIDTH,width==4 ? "1" : "4");
        try (var s=PackedCubeStore.open(store)) {
            StorageCheck.check(s.width()==width);
            a.compare(s,new byte[]{4}); b.compare(s,new byte[]{2}); c.compare(s,null);
        }
        // Header/marker disagreements must never be interpreted with the wrong grid.
        Files.writeString(store.resolve("bcl-packed-v1.marker"),width==4 ? "BCL4:2:2" : "BCL4:2:4");
        StorageCheck.reject(()->{try (var s=PackedCubeStore.open(store)) { s.read(-4,-4,-4); }});
    }

    static void groupLimit(Path dir) throws IOException {
        System.clearProperty(WIDTH);
        byte[] block=new byte[16<<20];
        try (var s=PackedCubeStore.open(dir)) {
            StorageCheck.check(s.width()==4);
            for (int x=0;x<4;x++) s.write(x,0,0,block);
        }
        // Overflow must leave no uncommittable entry in the journal.
        try (var target=PackedCubeStore.open(dir)) {
            StorageCheck.reject(()->target.write(0,1,0,new byte[]{1}));
            target.write(4,1,0,new byte[]{7});
        }
        try (var s=PackedCubeStore.open(dir)) {
            StorageCheck.check(s.read(0,1,0)==null);
            StorageCheck.check(Arrays.equals(s.read(4,1,0),new byte[]{7}));
            for (int x=0;x<4;x++) StorageCheck.check(Arrays.equals(s.read(x,0,0),block));
        }
    }

    static long write(Path path,Map<StorageCheck.Pos,byte[]> records,int width) throws IOException {
        long start=System.nanoTime();
        try (var s=PackedCubeStore.open(path)) {
            StorageCheck.check(s.width()==width);
            for (var row:records.entrySet()) row.getKey().write(s,row.getValue());
            s.flush();
        }
        return System.nanoTime()-start;
    }

    static long lookup(PackedCubeStore s,List<Map.Entry<StorageCheck.Pos,byte[]>> rows) throws IOException {
        long start=System.nanoTime();
        for (var row:rows) row.getKey().compare(s,row.getValue());
        return System.nanoTime()-start;
    }

    record Size(int regions,long fileBytes,long bodyBytes) {}
    static Size size(Path dir) throws IOException {
        int count=0;
        long bytes=0;
        try (var files=Files.newDirectoryStream(dir,"*.bcl4")) {
            for (var file:files) {
                bytes+=Files.size(file);
                count++;
            }
        }
        return new Size(count,bytes,bytes-count*8192L);
    }

    public static void main(String[] args) throws IOException {
        Locale.setDefault(Locale.ROOT);
        Path root=Path.of(args[0]);
        int runs=Integer.parseInt(args[1]);
        Map<StorageCheck.Pos,byte[]> legacy,cubes,surface,edits;
        try (var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(root.resolve("fixture"))))) {
            legacy=read(in); cubes=read(in); surface=read(in); edits=read(in);
            StorageCheck.check(in.read()==-1 && surface.size()==396 && edits.size()==64);
        }
        for (int width:WIDTHS) regression(root.resolve("test-"+width),width);
        groupLimit(root.resolve("overflow"));
        System.setProperty(WIDTH,"4");
        Path old=root.resolve("legacy");
        StorageCheck.verify(old,legacy);
        write(old,edits,1);
        legacy.putAll(edits);
        StorageCheck.verify(old,legacy);
        System.out.printf("PASS legacy=%d replay/delete/corruption/eviction/cache; inputs=%d surface=%d edits=%d%n",
                legacy.size(),cubes.size(),surface.size(),edits.size());
        var after=new LinkedHashMap<>(cubes);
        after.putAll(edits);
        var sequential=new ArrayList<>(surface.entrySet());
        var random=new ArrayList<>(sequential);
        Collections.shuffle(random,new Random(6625205117135903454L));
        long[][][] times=new long[3][LABELS.length][runs];
        Size[] initial=new Size[3], changed=new Size[3];
        for (int pass=-2;pass<runs;pass++) {
            for (int k=0;k<3;k++) {
                int i=(k+pass+3)%3, width=WIDTHS[i];
                Path dir=root.resolve("fresh-"+pass+"-"+width);
                System.setProperty(WIDTH,Integer.toString(width));
                long[] t=new long[LABELS.length];
                t[0]=write(dir,cubes,width);
                Size first=size(dir);
                // Prime the OS file cache equally. Only store-level cache effects are measured.
                StorageCheck.verify(dir,cubes);
                // Each scan starts with an empty store cache except for the deliberate repeat.
                try (var s=PackedCubeStore.open(dir)) { t[1]=lookup(s,sequential); }
                try (var s=PackedCubeStore.open(dir)) {
                    t[2]=lookup(s,random);
                    t[3]=lookup(s,random);
                }
                System.setProperty(CACHE,"0");
                try (var s=PackedCubeStore.open(dir)) {
                    t[5]=lookup(s,random);
                    t[6]=lookup(s,sequential);
                }
                finally { System.clearProperty(CACHE); }
                t[4]=write(dir,edits,width);
                StorageCheck.verify(dir,after);
                Size last=size(dir);
                if (initial[i]==null) { initial[i]=first; changed[i]=last; }
                StorageCheck.check(initial[i].equals(first) && changed[i].equals(last));
                if (pass>=0) {
                    System.out.printf("run=%d width=%d ns=%s%n",pass,width,Arrays.toString(t));
                    for (int j=0;j<t.length;j++) times[i][j][pass]=t[j];
                }
            }
        }
        for (int i=0;i<3;i++) {
            System.out.printf("width=%d %s after=%s median(ms)",WIDTHS[i],initial[i],changed[i]);
            for (int j=0;j<LABELS.length;j++) {
                Arrays.sort(times[i][j]);
                System.out.printf(" %s=%.4f",LABELS[j],times[i][j][runs/2]/1e6);
            }
            System.out.println();
        }
        System.out.println("PackedBenchmark PASS");
    }
}
