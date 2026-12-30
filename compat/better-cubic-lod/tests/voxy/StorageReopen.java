import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.*;
import me.cortex.voxy.common.config.compressors.ZSTDCompressor;
import me.cortex.voxy.common.config.storage.rocksdb.RocksDBStorageBackend;
import me.cortex.voxy.common.util.MemoryBuffer;

/** Runs against one real Voxy JAR per JVM. Only accepts temporary fixtures from storage_reopen.py. */
public class StorageReopen {
    static final ZSTDCompressor CODEC = new ZSTDCompressor(1);
    record Snapshot(TreeMap<Long, byte[]> sections, TreeMap<Integer, byte[]> mappings, long encodedBytes) {
        void check(Path path, boolean capture) throws IOException {
            if (capture) {
                try (var out = new DataOutputStream(new BufferedOutputStream(
                        Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)))) {
                    out.writeInt(sections.size());
                    out.writeInt(mappings.size());
                    for (var map : List.of(sections, mappings)) for (var entry : map.entrySet()) {
                        out.writeLong(entry.getKey().longValue());
                        out.writeInt(entry.getValue().length);
                        out.write(entry.getValue());
                    }
                }
            } else {
                try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                    if (in.readInt() != sections.size() || in.readInt() != mappings.size())
                        throw new IOException("Key count changed");
                    for (var map : List.of(sections, mappings)) for (var entry : map.entrySet()) {
                        if (in.readLong() != entry.getKey().longValue() ||
                            !Arrays.equals(entry.getValue(), in.readNBytes(in.readInt())))
                            throw new IOException("Record changed " + entry.getKey());
                    }
                    if (in.read() != -1) throw new IOException("Extra data");
                }
            }
        }
    }

    static Snapshot read(RocksDBStorageBackend db) {
        var keys = new TreeSet<Long>();
        db.iterateStoredSectionPositions(keys::add);
        var sections = new TreeMap<Long, byte[]>();
        var mappings = new TreeMap<Integer, byte[]>();
        mappings.putAll(db.getIdMappingsData());
        if (keys.isEmpty() || mappings.isEmpty()) throw new IllegalStateException("Empty database");
        long total = 0;
        var scratch = new MemoryBuffer(400000);
        try {
            for (long key : keys) {
                var data = db.getSectionData(key, scratch.createUntrackedUnfreeableReference());
                total += data.size;
                var raw = CODEC.decompress(data).asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
                if (raw.getLong(0) != key) throw new IllegalStateException("Key mismatch");
                byte[] bytes = new byte[raw.remaining()];
                raw.get(bytes);
                sections.put(key, bytes);
            }
        } finally {
            scratch.free();
        }
        return new Snapshot(sections, mappings, total);
    }

    static void write(RocksDBStorageBackend db, Snapshot data) {
        data.mappings().forEach((id, raw) -> db.putIdMapping(id, ByteBuffer.wrap(raw)));
        data.sections().forEach((key, raw) -> {
            var input = new MemoryBuffer(raw.length);
            try {
                input.asByteBuffer().put(raw);
                var compressed = CODEC.compress(input);
                try {
                    db.setSectionData(key, compressed);
                } finally {
                    compressed.free();
                }
            } finally {
                input.free();
            }
        });
        db.flush();
    }

    public static void main(String[] args) throws Exception {
        if (!Files.exists(Path.of("temporary-voxy-probe"))) throw new IOException("Missing test directory");
        for (String operation : args) {
            String[] fields = operation.split(":");
            if (!fields[0].matches("[a-zA-Z0-9_-]+")) throw new IOException("Invalid input");
            var db = new RocksDBStorageBackend(fields[0]);
            var canonical = Path.of(fields[1] + ".bin");
            Snapshot original;
            try {
                original = read(db);
                original.check(canonical, fields[2].equals("capture"));
                if (fields[2].equals("rewrite")) write(db, original);
            } finally {
                long t = System.nanoTime();
                db.close();
                System.out.printf("close %s %d%n", fields[0], System.nanoTime()-t);
            }
            System.out.printf("records %s %d %d %d%n", fields[0], original.sections().size(),
                    original.mappings().size(), original.encodedBytes());
        }
    }
}
