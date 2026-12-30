package dev.juyoung.bettercubiclod;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static java.nio.file.StandardOpenOption.*;

/**
 * Opt-in replacement for overworld region files in newly created packed worlds.
 * Columns are uncompressed NBT at this boundary. Each 32x32 region has 64
 * independently compressed 4x4 groups. No sectors, migration or lossy NBT edits.
 */
public final class PackedColumnStore implements Closeable {
    private static final String MARKER="bcl-columns-v1.marker", TAG="BCLC:1:4";
    private static final int MAGIC=0x42434c43, VERSION=1, GROUPS=64, HEADER=32+GROUPS*4;
    private static final int MEMBERS=16, LENGTHS=MEMBERS*8, MAX_COLUMN=16<<20, MAX_RAW=(64<<20)+LENGTHS;
    private static final int JOURNAL_LIMIT=2<<20, CACHE_LIMIT=4<<20, MAX_OPEN=16;
    private static final int LOG_HEADER=20, GROUP_HEADER=16;
    private final Path directory;
    private final boolean sync;
    private final LinkedHashMap<Area,Region> regions=new LinkedHashMap<>(16,0.75f,true);
    private final LinkedHashMap<Key,Group> cache=new LinkedHashMap<>(32,0.75f,true);
    private int cacheBytes;
    private boolean closed;
    private record Area(int x,int z) {}
    private record Key(Area area,int id) {}
    private record Column(byte[] data,int timestamp) {}
    private record Group(Column[] values,int weight) {}
    private static final Column DELETED=new Column(null,0);

    private PackedColumnStore(Path region,boolean sync) {
        this.directory=region;
        this.sync=sync;
    }

    private static boolean tagged(Path marker,String expected) throws IOException {
        return Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS) && Files.size(marker)<64
                && Files.readString(marker,StandardCharsets.US_ASCII).strip().equals(expected);
    }

    private static Path cubes(Path region) {
        return region.toAbsolutePath().normalize().resolveSibling("cubes");
    }

    /** Call once only after creating a brand-new BCL4:2:4 cube marker. */
    public static synchronized boolean enableNewWorld(Path region) throws IOException {
        if (!region.endsWith("region")) return false;
        Path cubeDir=cubes(region);
        Path cubeMarker=cubeDir.resolve("bcl-packed-v1.marker");
        if (!tagged(cubeMarker,"BCL4:2:4")) return false;
        try (var files=Files.list(cubeDir)) {
            if (files.anyMatch(p->!p.equals(cubeMarker))) return false;
        }
        Files.createDirectories(region);
        try (var files=Files.list(region)) {
            if (files.findAny().isPresent()) return false;
        }
        try (FileChannel out=FileChannel.open(region.resolve(MARKER),CREATE_NEW,WRITE)) {
            put(out,ByteBuffer.wrap(TAG.getBytes(StandardCharsets.US_ASCII)));
            out.force(true);
        }
        return true;
    }

    public static PackedColumnStore open(Path region) throws IOException {
        return open(region,false);
    }

    /** Never enable storage merely because the current folder happens to be empty. */
    public static synchronized PackedColumnStore open(Path region,boolean sync) throws IOException {
        if (!region.endsWith("region") || Files.notExists(region)) return null;
        Path marker=region.resolve(MARKER);
        boolean enabled=!Files.notExists(marker);
        if (enabled && (!tagged(marker,TAG) || !tagged(cubes(region).resolve("bcl-packed-v1.marker"),"BCL4:2:4")))
            throw new IOException("Incompatible packed column markers: "+region);
        List<Path> pending=new ArrayList<>();
        try (DirectoryStream<Path> files=Files.newDirectoryStream(region)) {
            for (Path p : files) {
                String name=p.getFileName().toString();
                if (enabled && (name.endsWith(".mca") || name.endsWith(".mcc")))
                    throw new IOException("Refusing mixed MCA and packed columns in "+region);
                if (!enabled && (name.endsWith(".bclc") || name.endsWith(".bclc.pending")))
                    throw new IOException("Missing packed column marker in "+region);
                if (name.endsWith(".bclc.pending")) pending.add(p);
            }
        }
        if (!enabled) return null;
        PackedColumnStore store=new PackedColumnStore(region,sync);
        // Recover pending regions even if no player revisits them during this session.
        for (Path p : pending) {
            String[] name=p.getFileName().toString().split("\\.");
            try {
                if (name.length!=5 || !name[0].equals("r")) throw new NumberFormatException();
                Area area=new Area(Integer.parseInt(name[1]),Integer.parseInt(name[2]));
                Region r=store.new Region(area);
                if (!p.equals(r.pending)) throw new IOException("Invalid column journal name: "+p);
                r.checkpoint();
            } catch (NumberFormatException e) {
                throw new IOException("Invalid column journal name: "+p,e);
            }
        }
        return store;
    }

    private static int slot(int x,int z) {
        int group=((z&31)>>2)*8+((x&31)>>2);
        return group*16+(z&3)*4+(x&3);
    }

    private Region region(int x,int z) throws IOException {
        if (closed) throw new IOException("Column store closed");
        Area area=new Area(x>>5,z>>5);
        Region result=regions.get(area);
        if (result!=null) return result;
        if (regions.size()>=MAX_OPEN) {
            Region old=regions.firstEntry().getValue();
            old.checkpoint();
            regions.remove(old.area);
        }
        result=new Region(area);
        regions.put(area,result);
        return result;
    }

    public synchronized byte[] read(int x,int z) throws IOException {
        Column c=region(x,z).column(slot(x,z));
        return c==null || c.data==null ? null : c.data.clone();
    }

    public synchronized boolean has(int x,int z) throws IOException {
        Column c=region(x,z).column(slot(x,z));
        return c!=null && c.data!=null;
    }

    public synchronized void write(int x,int z,byte[] data) throws IOException {
        if (data!=null && data.length>MAX_COLUMN) throw new IOException("Column exceeds 16 MiB");
        region(x,z).append(slot(x,z),data==null ? DELETED
                : new Column(data.clone(),(int)(System.currentTimeMillis()/1000L)));
    }

    public synchronized void flush() throws IOException {
        IOException failure=null;
        for (Region region : regions.values()) {
            try { region.checkpoint(); }
            catch (IOException e) {
                if (failure==null) failure=e;
                else failure.addSuppressed(e);
            }
        }
        if (failure!=null) throw failure;
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed=true;
        try { flush(); }
        finally { regions.clear(); cache.clear(); cacheBytes=0; }
    }

    private static void put(FileChannel f,ByteBuffer b) throws IOException {
        while (b.hasRemaining()) if (f.write(b)<=0) throw new IOException("Short column write");
    }

    private static ByteBuffer get(FileChannel f,long pos,int n) throws IOException {
        ByteBuffer b=ByteBuffer.allocate(n);
        while (b.hasRemaining()) {
            int read=f.read(b,pos);
            if (read<=0) throw new EOFException("Truncated packed column data");
            pos+=read;
        }
        return b.flip();
    }

    private static int crc(byte[] data,int offset,int len) {
        CRC32 c=new CRC32();
        c.update(data,offset,len);
        return (int)c.getValue();
    }

    private final class Region {
        final Area area;
        final Path path,pending;
        final int[] index=new int[GROUPS];
        final Map<Integer,Column> changes=new HashMap<>();
        int largestRaw;
        long tail;
        boolean damaged;

        Region(Area area) throws IOException {
            this.area=area;
            path=directory.resolve("r."+area.x+"."+area.z+".bclc");
            pending=path.resolveSibling(path.getFileName()+".pending");
            if (!Files.notExists(path)) {
                try (FileChannel f=FileChannel.open(path,READ)) {
                    ByteBuffer h=get(f,0,HEADER);
                    if (h.getInt()!=MAGIC || h.getInt()!=VERSION || h.getInt()!=area.x || h.getInt()!=area.z
                            || h.getInt()!=crc(h.array(),32,HEADER-32))
                        throw new IOException("Invalid packed column header: "+path);
                    largestRaw=h.getInt();
                    if (largestRaw<0 || largestRaw>MAX_RAW || h.getInt()!=crc(h.array(),0,24) || h.getInt()!=0)
                        throw new IOException("Invalid packed column metadata: "+path);
                    h.asIntBuffer().get(index);
                    long size=f.size();
                    int last=0;
                    for (int offset : index) {
                        if (offset==0) continue;
                        if ((last==0 ? offset!=HEADER : offset<=last) || offset>size-GROUP_HEADER)
                            throw new IOException("Invalid packed column offset: "+path);
                        last=offset;
                    }
                    if (last==0 && (size!=HEADER || largestRaw!=0)) throw new IOException("Unindexed data: "+path);
                }
            }
            if (!Files.notExists(pending)) recover();
        }

        Column column(int s) throws IOException {
            Column c=changes.get(s);
            if (c!=null) return c;
            int id=s/MEMBERS;
            if (index[id]==0) return null;
            Key key=new Key(area,id);
            Group saved=cache.get(key);
            if (saved==null) {
                try (FileChannel f=FileChannel.open(path,READ)) {
                    byte[] bytes=record(f,id);
                    saved=new Group(unpack(bytes),ByteBuffer.wrap(bytes).getInt(8)+1024);
                }
                if (saved.weight<=CACHE_LIMIT) {
                    while (cacheBytes+saved.weight>CACHE_LIMIT) cacheBytes-=cache.pollFirstEntry().getValue().weight;
                    cache.put(key,saved);
                    cacheBytes+=saved.weight;
                }
            }
            return saved.values[s%MEMBERS];
        }

        byte[] record(FileChannel source,int id) throws IOException {
            if (index[id]==0) return null;
            int offset=index[id];
            long end=source.size();
            for (int i=id+1;i<GROUPS;i++) if (index[i]!=0) { end=index[i]; break; }
            long length=end-offset;
            if (length<=GROUP_HEADER || length>MAX_RAW+1048576) throw new IOException("Bad group extent: "+path);
            ByteBuffer b=get(source,offset,(int)length);
            int group=b.getInt(), packed=b.getInt(), raw=b.getInt(), expected=b.getInt();
            if (group!=id || packed!=b.remaining() || raw<LENGTHS || raw>largestRaw
                    || crc(b.array(),GROUP_HEADER,packed)!=expected)
                throw new IOException("Bad packed column group "+id+" in "+path);
            return b.array();
        }

        void recover() throws IOException {
            try (FileChannel f=FileChannel.open(pending,READ)) {
                long size=f.size();
                if (size>JOURNAL_LIMIT+MAX_COLUMN+LOG_HEADER) throw new IOException("Oversized journal: "+pending);
                while (size-tail>=LOG_HEADER) {
                    ByteBuffer b=get(f,tail,LOG_HEADER);
                    int s=b.getInt(), n=b.getInt(), stamp=b.getInt(), expected=b.getInt();
                    if (s<0 || s>=1024 || n< -1 || n>MAX_COLUMN || b.getInt()!=crc(b.array(),0,16))
                        throw new IOException("Bad journal header: "+pending);
                    int bytes=Math.max(0,n);
                    if (size-tail-LOG_HEADER<bytes) break;
                    byte[] data=get(f,tail+LOG_HEADER,bytes).array();
                    if (crc(data,0,bytes)!=expected) throw new IOException("Bad column journal record: "+pending);
                    changes.put(s,n<0 ? DELETED : new Column(data,stamp));
                    tail+=LOG_HEADER+bytes;
                }
            }
            // Only a partial final append can be discarded. Fully written bad records fail closed.
            if (tail==0) Files.delete(pending);
        }

        void append(int slot,Column value) throws IOException {
            if (damaged) throw new IOException("Column journal requires recovery: "+pending);
            int n=value.data==null ? -1 : value.data.length;
            // Usually the prior high-water mark plus the entire journal is far below this bound.
            if (n>=0 && largestRaw+tail+n>MAX_RAW) {
                int raw=LENGTHS+n;
                int first=slot&~15;
                for (int i=first;i<first+MEMBERS;i++) if (i!=slot) {
                    Column old=column(i);
                    if (old!=null && old.data!=null) raw+=old.data.length;
                }
                if (raw>MAX_RAW) throw new IOException("Packed column group exceeds 64 MiB");
            }
            ByteBuffer h=ByteBuffer.allocate(LOG_HEADER);
            h.putInt(slot).putInt(n).putInt(value.timestamp).putInt(n<0 ? 0 : crc(value.data,0,n));
            h.putInt(crc(h.array(),0,16));
            try (FileChannel f=FileChannel.open(pending,CREATE,WRITE,LinkOption.NOFOLLOW_LINKS)) {
                if (f.size()!=tail) throw new IOException("Column journal changed: "+pending);
                f.position(tail);
                put(f,h.flip());
                if (n>0) put(f,ByteBuffer.wrap(value.data));
                if (sync) f.force(true);
            } catch (IOException e) {
                damaged=true;
                throw e;
            }
            changes.put(slot,value);
            tail+=LOG_HEADER+Math.max(n,0);
            if (tail>=JOURNAL_LIMIT) checkpoint();
        }

        void checkpoint() throws IOException {
            if (damaged) throw new IOException("Incomplete column append: "+pending);
            if (changes.isEmpty()) return;
            try (FileChannel f=FileChannel.open(pending,WRITE)) { f.force(true); }
            Path tmp=path.resolveSibling(path.getFileName()+".saving");
            int[] next=new int[GROUPS];
            int max=0;
            BitSet dirty=new BitSet(GROUPS);
            for (int slot : changes.keySet()) dirty.set(slot/MEMBERS);
            try {
                try (FileChannel in=Files.notExists(path) ? null : FileChannel.open(path,READ);
                     FileChannel out=FileChannel.open(tmp,CREATE,WRITE,TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS)) {
                    out.position(HEADER);
                    for (int id=0;id<GROUPS;id++) {
                        byte[] bytes=record(in,id);
                        if (dirty.get(id)) {
                            Column[] columns=bytes==null ? new Column[MEMBERS] : unpack(bytes);
                            for (int i=0;i<MEMBERS;i++) columns[i]=changes.getOrDefault(id*MEMBERS+i,columns[i]);
                            bytes=pack(id,columns);
                        }
                        if (bytes==null) continue;
                        if (out.position()>Integer.MAX_VALUE-bytes.length) throw new IOException("Region exceeds 2 GiB");
                        next[id]=(int)out.position();
                        max=Math.max(max,ByteBuffer.wrap(bytes).getInt(8));
                        put(out,ByteBuffer.wrap(bytes));
                    }
                    ByteBuffer h=ByteBuffer.allocate(HEADER);
                    h.position(32).asIntBuffer().put(next);
                    h.clear().putInt(MAGIC).putInt(VERSION).putInt(area.x).putInt(area.z)
                            .putInt(crc(h.array(),32,HEADER-32)).putInt(max);
                    h.putInt(crc(h.array(),0,24));
                    out.position(0);
                    put(out,h.clear());
                    out.force(true);
                }
                // Replaying the same journal after a crash between these two steps is idempotent.
                Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                largestRaw=max;
                System.arraycopy(next,0,index,0,GROUPS);
                for (int i=dirty.nextSetBit(0);i>=0;i=dirty.nextSetBit(i+1)) {
                    Group old=cache.remove(new Key(area,i));
                    if (old!=null) cacheBytes-=old.weight;
                }
                Files.delete(pending);
                changes.clear();
                tail=0;
            } finally { Files.deleteIfExists(tmp); }
        }
    }

    private static byte[] pack(int id,Column[] columns) throws IOException {
        int raw=LENGTHS, count=0;
        for (Column column : columns) if (column!=null && column.data!=null) {
            count++;
            raw+=column.data.length;
        }
        if (count==0) return null;
        if (raw>MAX_RAW) throw new IOException("Oversized packed column group");
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        buffer.write(new byte[GROUP_HEADER]);
        Deflater deflater=new Deflater(6);
        try (DataOutputStream out=new DataOutputStream(new DeflaterOutputStream(buffer,deflater))) {
            for (Column c : columns) {
                out.writeInt(c==null || c.data==null ? -1 : c.data.length);
                out.writeInt(c==null ? 0 : c.timestamp);
            }
            for (Column c : columns) if (c!=null && c.data!=null) out.write(c.data);
        } finally { deflater.end(); }
        byte[] record=buffer.toByteArray();
        int size=record.length-GROUP_HEADER;
        ByteBuffer.wrap(record).putInt(id).putInt(size).putInt(raw).putInt(crc(record,GROUP_HEADER,size));
        return record;
    }

    private static Column[] unpack(byte[] record) throws IOException {
        Column[] columns=new Column[MEMBERS];
        int remain=ByteBuffer.wrap(record).getInt(8)-LENGTHS;
        try (DataInputStream in=new DataInputStream(new InflaterInputStream(
                new ByteArrayInputStream(record,GROUP_HEADER,record.length-GROUP_HEADER)))) {
            for (int i=0;i<MEMBERS;i++) {
                int n=in.readInt(), stamp=in.readInt();
                if (n< -1 || n>MAX_COLUMN || n>remain || (n<0 && stamp!=0)) throw new IOException("Invalid column table");
                if (n>=0) {
                    columns[i]=new Column(new byte[n],stamp);
                    remain-=n;
                }
            }
            if (remain!=0) throw new IOException("Invalid group size");
            for (Column c : columns) if (c!=null) in.readFully(c.data);
            if (in.read()!=-1) throw new IOException("Trailing group data");
        }
        return columns;
    }
}
