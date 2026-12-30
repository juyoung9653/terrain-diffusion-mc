package dev.juyoung.bettercubiclod;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static java.nio.file.StandardOpenOption.*;

/**
 * Single IO-thread store. Each 16³ cube region contains independent zlib groups
 * of 1×1×4, 2×2×4 or 4×4×4 cubes, selected by the world's marker on disk.
 * An append journal keeps pending writes visible across restarts. A forced save
 * rebuilds only the dirty regions, reusing untouched compressed records, then
 * publishes each complete file with an atomic rename. Replaying a journal after
 * a successful rename is idempotent. No legacy mcr3d file is ever opened.
 */
public final class PackedCubeStore implements Closeable {
    private static final String MARKER = "bcl-packed-v1.marker";
    private static final int MAGIC = 0x42434c34;
    private static final int SECTOR = 4096, HEADER = 8192, GROUPS = 1024;
    private static final int MAX_CUBE = 16 << 20, MAX_RAW = 4 * MAX_CUBE + 256;
    private static final int MAX_REGIONS = 16, JOURNAL_LIMIT = 4 << 20;
    private final Path directory;
    private final int width, side, members, groupCount, version;
    private final int cacheLimit;
    private final LinkedHashMap<GroupKey,byte[][]> cache = new LinkedHashMap<>(32,0.75f,true);
    private int cacheBytes;
    private record GroupKey(Path path,int group) {}
    private final LinkedHashMap<Path,Region> open = new LinkedHashMap<>(16,0.75f,true);
    private boolean closed;
    private IOException fault;

    private PackedCubeStore(Path directory, int width) {
        this.directory=directory;
        this.width=width;
        side=16/width;
        members=4*width*width;
        groupCount=4*side*side;
        version=width==1 ? 1 : 2;
        cacheLimit=Math.clamp(Integer.getInteger("bettercubiclod.packCacheKiB",4096),0,65536)*1024;
    }

    public int width() { return width; }

    private static int weight(byte[][] cubes) {
        int size=256+8*cubes.length;
        for (byte[] cube : cubes) if (cube!=null) size+=24+cube.length;
        return size;
    }

    private void remember(GroupKey key,byte[][] cubes) {
        int bytes=weight(cubes);
        if (bytes>cacheLimit) return;
        while (cacheBytes+bytes>cacheLimit) cacheBytes-=weight(cache.pollFirstEntry().getValue());
        cache.put(key,cubes);
        cacheBytes+=bytes;
    }

    public static PackedCubeStore open(Path directory) throws IOException {
        Path marker = directory.resolve(MARKER);
        boolean present = false, legacy = false, packed = false, nonempty = false;
        if (!Files.notExists(directory)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
                for (Path p : entries) {
                    String name = p.getFileName().toString();
                    present |= name.equals(MARKER);
                    legacy |= name.endsWith(".mcr3d");
                    packed |= name.endsWith(".bcl4") || name.endsWith(".bcl4.pending");
                    nonempty = true;
                }
            }
        }
        int width;
        if (present) {
            if (legacy || Files.size(marker)>32)
                throw new IOException("Mixed or incompatible packed cube directory " + directory);
            width=switch (Files.readString(marker).strip()) {
                case "BCL4" -> 1;
                case "BCL4:2:2" -> 2;
                case "BCL4:2:4" -> 4;
                default -> throw new IOException("Unknown packed cube marker in "+directory);
            };
        } else {
            if (packed) throw new IOException("Missing packed cube marker in " + directory);
            if (nonempty || !Boolean.parseBoolean(System.getProperty("bettercubiclod.pack","true"))) return null;
            width=switch (System.getProperty("bettercubiclod.packWidth","4")) {
                case "1" -> 1;
                case "2" -> 2;
                case "4" -> 4;
                default -> throw new IOException("bettercubiclod.packWidth must be 1, 2 or 4");
            };
            Files.createDirectories(directory);
            try (FileChannel out = FileChannel.open(marker,CREATE_NEW,WRITE)) {
                String tag=width==1 ? "BCL4" : "BCL4:2:"+width;
                put(out,ByteBuffer.wrap(tag.getBytes(java.nio.charset.StandardCharsets.US_ASCII)),0);
                out.force(true);
            }
        }
        return new PackedCubeStore(directory,width);
    }

    private static int slot(int x,int y,int z) { return (y&15)<<8 | (z&15)<<4 | (x&15); }
    private int group(int s) {
        return ((s>>>10)*side+((s>>>4)&15)/width)*side+(s&15)/width;
    }
    private int member(int s) {
        return (((s>>>8)&3)*width+((s>>>4)&15)%width)*width+(s&15)%width;
    }
    private int slotInGroup(int id,int i) {
        return slot((id%side)*width+i%width,(id/(side*side))*4+i/(width*width),
                ((id/side)%side)*width+(i/width)%width);
    }

    private Region region(int x,int y,int z) throws IOException {
        if (closed) throw new IOException("Packed cube store closed");
        if (fault != null) throw new IOException("Earlier packed cube write failed",fault);
        Path path = directory.resolve("r."+(x>>4)+"."+(y>>4)+"."+(z>>4)+".bcl4");
        Region region = open.get(path);
        if (region != null) return region;
        if (open.size() >= MAX_REGIONS) {
            Region first = open.firstEntry().getValue();
            first.commit();
            open.remove(first.path);
        }
        region = new Region(path);
        open.put(path,region);
        return region;
    }

    public byte[] read(int x,int y,int z) throws IOException {
        int s = slot(x,y,z);
        return region(x,y,z).read(s);
    }

    /** Null means deleted. A zero-length payload is distinct from a deletion. */
    public void write(int x,int y,int z,byte[] data) throws IOException {
        if (data!=null && data.length>MAX_CUBE) throw new IOException("Packed cube exceeds 16 MiB");
        try {
            Region r=region(x,y,z);
            int s=slot(x,y,z);
            if (data!=null && !r.fits(s,data.length)) throw new GroupTooLarge();
            r.append(s,data);
        } catch (GroupTooLarge e) {
            throw e; // Rejected before append. Prior writes remain valid and flushable.
        } catch (IOException e) {
            if (fault == null) fault = e;
            throw e;
        }
    }

    private static final class GroupTooLarge extends IOException {
        GroupTooLarge() { super("Packed group exceeds 64 MiB"); }
    }

    public void flush() throws IOException {
        IOException failed = fault;
        for (Region r : open.values()) {
            try { r.commit(); }
            catch (IOException e) {
                if (failed == null) failed = e;
                else if (failed != e) failed.addSuppressed(e);
            }
        }
        if (failed != null) throw failed;
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        try { flush(); }
        finally { open.clear(); cache.clear(); cacheBytes=0; }
    }

    private static void put(FileChannel f,ByteBuffer data,long position) throws IOException {
        while (data.hasRemaining()) {
            int n = f.write(data,position);
            if (n <= 0) throw new IOException("Short packed cube write");
            position += n;
        }
    }

    private static ByteBuffer get(FileChannel f,long position,int length) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(length);
        while (b.hasRemaining()) {
            int n = f.read(b,position);
            if (n <= 0) throw new EOFException("Truncated packed cube file");
            position += n;
        }
        return b.flip();
    }

    private static int checksum(byte[] bytes,int off,int len) {
        CRC32 crc = new CRC32();
        crc.update(bytes,off,len);
        return (int)crc.getValue();
    }

    private final class Region {
        final Path path, pending;
        final int[] index = new int[GROUPS];
        final Map<Integer,byte[]> changes = new HashMap<>();
        long tail;
        int largestRaw;
        boolean damaged;

        Region(Path path) throws IOException {
            this.path = path;
            this.pending = path.resolveSibling(path.getFileName()+".pending");
            if (!Files.notExists(path)) {
                try (FileChannel f = FileChannel.open(path,READ)) {
                    ByteBuffer b = get(f,0,HEADER);
                    if (b.getInt()!=MAGIC || b.getInt()!=version || b.getInt()!=checksum(b.array(),SECTOR,SECTOR)
                            || (version==2 && b.getInt()!=width)
                            || f.size()%SECTOR!=0) throw new IOException("Bad packed cube header: "+path);
                    if (version==2) {
                        largestRaw=b.getInt();
                        int crc=b.getInt();
                        if (largestRaw==0 && crc==0) largestRaw=MAX_RAW; // Early experimental v2.
                        else if (largestRaw<0 || largestRaw>MAX_RAW || crc!=checksum(b.array(),0,20))
                            throw new IOException("Bad packed cube size bound: "+path);
                    }
                    b.position(SECTOR).asIntBuffer().get(index);
                    long size=f.size();
                    for (int i=0;i<index.length;i++)
                        if (index[i]!=0 && (i>=groupCount || index[i]<HEADER || index[i]>size-12))
                            throw new IOException("Invalid cube offset: "+path);
                }
            }
            if (!Files.notExists(pending)) replay();
        }

        void replay() throws IOException {
            try (FileChannel f = FileChannel.open(pending,READ,WRITE)) {
                long size = f.size();
                if (size>JOURNAL_LIMIT+MAX_CUBE+16L) throw new IOException("Invalid journal size: "+pending);
                while (size-tail >= 16) {
                    ByteBuffer h = get(f,tail,16);
                    int slot=h.getInt(), length=h.getInt(), crc=h.getInt(), headCrc=h.getInt();
                    if (headCrc!=checksum(h.array(),0,12) || slot<0 || slot>=4096 || length< -1 || length>MAX_CUBE)
                        throw new IOException("Bad cube journal header: "+pending);
                    int n = Math.max(0,length);
                    if (size-tail-16 < n) break;
                    byte[] bytes = get(f,tail+16,n).array();
                    if (checksum(bytes,0,n)!=crc) throw new IOException("Bad cube journal data: "+pending);
                    changes.put(slot,length<0 ? null : bytes);
                    tail += 16L+n;
                }
                // A power loss may leave an incomplete last append. Keep all complete records.
                if (tail!=size) f.truncate(tail);
            }
        }

        boolean fits(int slot,int length) throws IOException {
            // Four v1 members always fit. For normal v2 regions this conservative bound avoids
            // any disk access. Only a previously committed group above ~44 MiB needs inspection.
            if (version==1 || largestRaw+tail+length<=MAX_RAW) return true;
            int id=group(slot);
            if (index[id]==0) return true;
            byte[][] current=cache.get(new GroupKey(path,id));
            if (current==null) {
                try (FileChannel f=FileChannel.open(path,READ)) {
                    current=unpack(record(f,id));
                }
            }
            int raw=members*4+length;
            for (int i=0;i<members;i++) {
                int s=slotInGroup(id,i);
                if (s==slot) continue;
                byte[] data=changes.getOrDefault(s,current[i]);
                if (data!=null) raw+=data.length;
            }
            return raw<=MAX_RAW;
        }

        void append(int slot,byte[] input) throws IOException {
            if (tail>=JOURNAL_LIMIT) commit(); // Recovered just before a checkpoint.
            int n = input==null ? 0 : input.length;
            byte[] copy = input==null ? null : input.clone();
            ByteBuffer b = ByteBuffer.allocate(16+n);
            b.putInt(slot).putInt(copy==null ? -1 : n).putInt(copy==null ? 0 : checksum(copy,0,n));
            b.putInt(checksum(b.array(),0,12));
            if (copy!=null) b.put(copy);
            try (FileChannel f = FileChannel.open(pending,CREATE,WRITE)) {
                put(f,b.flip(),tail);
            } catch (IOException e) {
                damaged = true;
                throw e;
            }
            tail+=16L+n;
            changes.put(slot,copy);
            if (tail>=JOURNAL_LIMIT) commit();
        }

        byte[] read(int slot) throws IOException {
            if (changes.containsKey(slot)) {
                byte[] bytes = changes.get(slot);
                return bytes==null ? null : bytes.clone();
            }
            int id=group(slot);
            if (index[id]==0) return null;
            GroupKey key=new GroupKey(path,id);
            byte[][] cubes=cache.get(key);
            if (cubes==null) {
                try (FileChannel f=FileChannel.open(path,READ)) {
                    cubes=unpack(record(f,id));
                }
                if (cacheLimit!=0) remember(key,cubes);
            }
            byte[] value=cubes[member(slot)];
            return value==null ? null : value.clone();
        }

        byte[] record(FileChannel f,int id) throws IOException {
            int pos=index[id];
            if (pos==0) return null;
            ByteBuffer h=get(f,pos,12);
            int stored=h.getInt(), packed=h.getInt(), raw=h.getInt();
            if (stored!=id || packed<1 || packed>MAX_RAW+1048576 || raw<members*4 || raw>MAX_RAW
                    || (version==2 && raw>largestRaw)
                    || packed>f.size()-pos-12) throw new IOException("Invalid packed cube group: "+path);
            return get(f,pos,12+packed).array();
        }

        void commit() throws IOException {
            if (damaged) throw new IOException("Incomplete journal write: "+pending);
            if (changes.isEmpty()) return;
            try (FileChannel f=FileChannel.open(pending,WRITE)) { f.force(true); }
            Path tmp=Files.createTempFile(path.getParent(),path.getFileName().toString(),".saving");
            int[] offsets = new int[GROUPS];
            try {
                int nextLargest;
                try (FileChannel source=Files.notExists(path) ? null : FileChannel.open(path,READ);
                     FileChannel dest=FileChannel.open(tmp,WRITE)) {
                    nextLargest=writeSnapshot(source,dest,offsets);
                    dest.force(true);
                }
                Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                largestRaw=nextLargest;
                System.arraycopy(offsets,0,index,0,GROUPS);
                for (int s : changes.keySet()) {
                    byte[][] previous=cache.remove(new GroupKey(path,group(s)));
                    if (previous!=null) cacheBytes-=weight(previous);
                }
                Files.delete(pending);
                changes.clear();
                tail=0;
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        int writeSnapshot(FileChannel source, FileChannel dest, int[] offsets) throws IOException {
            BitSet dirty = new BitSet(GROUPS);
            for (int s : changes.keySet()) dirty.set(group(s));
            int[] free = new int[GROUPS], limit = new int[GROUPS];
            int gaps=0, end=HEADER, nextLargest=0;
            for (int id=0;id<groupCount;id++) {
                byte[] data=record(source,id);
                if (dirty.get(id)) {
                    byte[][] cubes=data==null ? new byte[members][] : unpack(data);
                    for (int i=0;i<members;i++) {
                        int s=slotInGroup(id,i);
                        if (changes.containsKey(s)) cubes[i]=changes.get(s);
                    }
                    data=pack(id,cubes);
                }
                if (data==null) continue;
                nextLargest=Math.max(nextLargest,ByteBuffer.wrap(data).getInt(8));
                int i=0;
                while (i<gaps && limit[i]-free[i]<data.length) i++;
                if (i==gaps) {
                    int bytes=(data.length+SECTOR-1)/SECTOR*SECTOR;
                    if (end>Integer.MAX_VALUE-bytes) throw new IOException("Packed cube region exceeds 2 GiB");
                    free[i]=end;
                    limit[i]=end+=bytes;
                    gaps++;
                }
                offsets[id]=free[i];
                put(dest,ByteBuffer.wrap(data),free[i]);
                free[i]+=data.length;
            }
            ByteBuffer header=ByteBuffer.allocate(HEADER);
            header.position(SECTOR).asIntBuffer().put(offsets);
            header.clear().putInt(MAGIC).putInt(version).putInt(checksum(header.array(),SECTOR,SECTOR));
            if (version==2) {
                header.putInt(width).putInt(nextLargest);
                header.putInt(checksum(header.array(),0,20));
            }
            put(dest,header.clear(),0);
            if (dest.size()<end) put(dest,ByteBuffer.allocate(1),end-1L);
            return nextLargest;
        }
    }

    private static byte[] pack(int id,byte[][] cubes) throws IOException {
        int raw=cubes.length*4, present=0;
        for (byte[] cube : cubes) if (cube!=null) {
            raw+=cube.length;
            present++;
        }
        if (present==0) return null;
        if (raw>MAX_RAW) throw new IOException("Packed group exceeds 64 MiB");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(new byte[12]);
        Deflater deflater=new Deflater(6);
        try (DataOutputStream data=new DataOutputStream(new DeflaterOutputStream(out,deflater))) {
            for (byte[] cube : cubes) data.writeInt(cube==null ? -1 : cube.length);
            for (byte[] cube : cubes) if (cube!=null) {
                data.write(cube);
            }
        } finally { deflater.end(); }
        byte[] result=out.toByteArray();
        ByteBuffer.wrap(result).putInt(id).putInt(result.length-12).putInt(raw);
        return result;
    }

    private byte[][] unpack(byte[] record) throws IOException {
        int raw=ByteBuffer.wrap(record).getInt(8);
        byte[][] cubes=new byte[members][];
        try (DataInputStream data=new DataInputStream(new InflaterInputStream(
                new ByteArrayInputStream(record,12,record.length-12)))) {
            int remain=raw-members*4;
            for (int i=0;i<members;i++) {
                int length=data.readInt();
                if (length< -1 || length>MAX_CUBE || length>remain) throw new IOException("Bad cube length");
                if (length>=0) {
                    cubes[i]=new byte[length];
                    remain-=length;
                }
            }
            if (remain!=0) throw new IOException("Bad cube group size");
            for (byte[] cube : cubes) if (cube!=null) data.readFully(cube);
            if (data.read()!=-1) throw new IOException("Trailing cube group data");
        }
        return cubes;
    }
}
