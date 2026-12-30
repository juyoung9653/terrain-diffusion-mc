import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import org.rocksdb.*;
import static org.lwjgl.util.zstd.Zstd.*;

/** Measure only the Zstd calls. Inputs are the original packed Voxy frames. */
public class StorageCosts {
    static final List<ColumnFamilyDescriptor> FAMILIES = List.of(
            new ColumnFamilyDescriptor(RocksDB.DEFAULT_COLUMN_FAMILY),
            new ColumnFamilyDescriptor("world_sections".getBytes()),
            new ColumnFamilyDescriptor("id_mappings".getBytes()));
    static final long ENCODER = ZSTD_createCCtx(), DECODER = ZSTD_createDCtx();
    static final ByteBuffer SCRATCH = ByteBuffer.allocateDirect(400000).order(ByteOrder.LITTLE_ENDIAN);
    record Frame(ByteBuffer decoded, ByteBuffer encoded, byte[] original) {}

    static int check(long result) {
        if (ZSTD_isError(result)) throw new IllegalStateException(ZSTD_getErrorName(result));
        return Math.toIntExact(result);
    }

    static Frame load(byte[] key, byte[] data, boolean lod0) {
        var encoded = ByteBuffer.allocateDirect(data.length).put(data).flip();
        int n = check(ZSTD_decompressDCtx(DECODER, SCRATCH.clear(), encoded));
        long id = ByteBuffer.wrap(key).getLong();
        boolean compact = SCRATCH.getLong(0) == 0x564f58594c303031L;
        if (compact != lod0 || id != SCRATCH.getLong(compact ? 8 : 0))
            throw new IllegalStateException("Unexpected frame layout");
        var raw = ByteBuffer.allocateDirect(n).put(SCRATCH.limit(n)).flip();
        return new Frame(raw, ByteBuffer.allocateDirect(Math.toIntExact(ZSTD_COMPRESSBOUND(n))), data);
    }

    static int encode(Frame frame, int level) {
        var output = frame.encoded().clear();
        int n = check(ZSTD_compressCCtx(ENCODER, output, frame.decoded(), level));
        output.limit(n);
        return n;
    }

    static void measure(String fixture, String part, List<Frame> frames, int level, int round) {
        int warmup = Math.min(frames.size(), 12);
        for (int i = 0; i < warmup; ++i) encode(frames.get(i), level);
        long size = 0;
        long start = System.nanoTime();
        for (Frame f : frames) size += encode(f, level);
        long write = System.nanoTime() - start;
        int matches = 0;
        for (Frame f : frames) {
            int n = check(ZSTD_decompressDCtx(DECODER, SCRATCH.clear(), f.encoded()));
            if (!SCRATCH.limit(n).equals(f.decoded())) throw new IllegalStateException("Round trip changed bytes");
            if (f.encoded().equals(ByteBuffer.wrap(f.original()))) ++matches;
        }
        int passes = 5;
        start = System.nanoTime();
        for (int i = 0; i < passes; i++) for (Frame f : frames)
            check(ZSTD_decompressDCtx(DECODER, SCRATCH.clear(), f.encoded()));
        long read = (System.nanoTime() - start) / passes;
        System.out.printf("%s %s %d %d %d %d %d %d %d%n",
                fixture, part, round, level, frames.size(), size, write, read, matches);
    }

    public static void main(String[] args) throws Exception {
        RocksDB.loadLibrary();
        check(nZSTD_DCtx_setParameter(DECODER, 1002, 1));
        try {
            Map<String, List<Frame>> far = new LinkedHashMap<>(), near = new LinkedHashMap<>();
            for (String fixture : args) {
                var handles = new ArrayList<ColumnFamilyHandle>();
                far.put(fixture, new ArrayList<>());
                near.put(fixture, new ArrayList<>());
                try (var options = new DBOptions();
                     var db = RocksDB.openReadOnly(options, fixture, FAMILIES, handles)) {
                    try (var it = db.newIterator(handles.get(1))) {
                        for (it.seekToFirst(); it.isValid(); it.next()) {
                            boolean lod0 = (it.key()[0] & 0xf0) == 0;
                            (lod0 ? near : far).get(fixture).add(load(it.key(), it.value(), lod0));
                        }
                        it.status();
                    } finally {
                        handles.forEach(ColumnFamilyHandle::close);
                    }
                }
            }
            for (var inputs : List.of(far, near)) {
                boolean lod0 = inputs == near;
                var levels = new ArrayList<>(List.of(6, 9, 12, 15, 19));
                if (!lod0) levels.add(0, 1);
                for (int round = 1; round <= 3; ++round) {
                    for (int level : levels) for (String name : args)
                        measure(name, lod0 ? "lod0" : "lod1+", inputs.get(name), level, round);
                    Collections.rotate(levels, 2);
                }
            }
        } finally {
            ZSTD_freeCCtx(ENCODER);
            ZSTD_freeDCtx(DECODER);
        }
    }
}
