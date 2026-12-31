package dev.juyoung.bettercubiclod;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Both vanilla RegionFileStorage and C2ME's IO thread obtain a RegionFile before
 * reading, clearing or writing. Keep their queues, NBT parsers and visitors, but
 * use one handle for all packed regions. Only the group store compresses the NBT.
 */
public final class PackedRegionFile extends RegionFile {
    private final PackedColumnStore columns;
    private final Path folder;

    public static PackedRegionFile open(RegionStorageInfo info, Path folder, boolean sync) throws IOException {
        var columns = PackedColumnStore.open(folder, sync);
        if (columns == null) return null;
        // RegionFile has no channel-free constructor. Never pass it a world file.
        // Close the empty placeholder and unlink it before publishing the adapter.
        try {
            Path scratch = Files.createTempFile("bcl-column-handle-", ".tmp");
            try {
                return new PackedRegionFile(info, folder, scratch, columns);
            } finally {
                Files.deleteIfExists(scratch);
            }
        } catch (IOException | RuntimeException e) {
            try { columns.close(); } catch (IOException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private PackedRegionFile(RegionStorageInfo info, Path folder, Path scratch,
                             PackedColumnStore columns) throws IOException {
        super(info, scratch, scratch.getParent(), RegionFileVersion.VERSION_NONE, false);
        super.close();
        this.folder = folder;
        this.columns = columns;
    }

    @Override public Path getPath() { return folder; }

    @Override public DataInputStream getChunkDataInputStream(ChunkPos pos) throws IOException {
        byte[] bytes = columns.read(pos.x, pos.z);
        return bytes == null ? null : new DataInputStream(new ByteArrayInputStream(bytes));
    }

    @Override public boolean doesChunkExist(ChunkPos pos) { return hasChunk(pos); }

    @Override public boolean hasChunk(ChunkPos pos) {
        try {
            return columns.has(pos.x, pos.z);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot check packed terrain at " + pos, e);
        }
    }

    @Override public void clear(ChunkPos pos) throws IOException {
        columns.write(pos.x, pos.z, null);
    }

    // Vanilla's inherited ChunkBuffer.close() and C2ME both supply a four-byte
    // length including the format byte, then the format byte and uncompressed NBT.
    @Override public void write(ChunkPos pos, ByteBuffer record) throws IOException {
        var in = record.duplicate();
        if (in.remaining() < 6 || in.getInt() != in.remaining()
                || Byte.toUnsignedInt(in.get()) != RegionFileVersion.VERSION_NONE.getId()) {
            throw new IOException("Invalid packed terrain record at " + pos);
        }
        byte[] raw = new byte[in.remaining()];
        in.get(raw);
        columns.write(pos.x, pos.z, raw);
    }

    // Explicitly implement C2ME 0.4's IRegionFile invoker when that optional
    // interface is mixed into RegionFile. No binary dependency on C2ME.
    public void invokeWriteChunk(ChunkPos pos, ByteBuffer record) throws IOException {
        write(pos, record);
    }

    @Override public void flush() throws IOException { columns.flush(); }
    @Override public void close() throws IOException { columns.close(); }
}
