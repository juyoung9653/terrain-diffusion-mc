package com.github.xandergos.terraindiffusionmc.world.river;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/** Persisted liquid columns actually placed by the opt-in surface river carver. */
public final class SurfaceRiverCurrents {
    public static final String NBT_KEY = "terrain_diffusion_surface_currents";
    private static final int COLUMNS = 16 * 16;
    private static final long COLUMN_MASK = (1L << 48) - 1;
    private static final double VELOCITY_SCALE = 127;

    private SurfaceRiverCurrents() { }

    public record Entry(int bedY, int waterY, double flowX, double flowZ) { }

    @FunctionalInterface
    public interface ColumnFilter {
        boolean accept(int localX, int localZ, Entry column);
    }

    public interface Holder {
        Storage terrainDiffusion$surfaceCurrents();
        void terrainDiffusion$setSurfaceCurrents(Storage storage);
    }

    /** Allocated only for marked chunks. Heights and horizontal velocity fit in six bytes per column. */
    public static final class Storage {
        private final long[] columns;

        private Storage(long[] columns) {
            this.columns = columns;
        }

        private synchronized long get(int index) {
            return columns[index];
        }

        private synchronized void put(int index, long value) {
            columns[index] = value;
        }

        private synchronized Storage copy() {
            return new Storage(columns.clone());
        }

        synchronized long[] save() {
            long[] entries = new long[COLUMNS];
            int count = 0;
            for (int i = 0; i < COLUMNS; i++) {
                if (columns[i] != 0) entries[count++] = columns[i] | ((long) i << 48);
            }
            return Arrays.copyOf(entries, count);
        }
    }

    public static void record(ChunkAccess chunk, int localX, int localZ, SurfaceRiverPlan.Sample sample) {
        var column = sample.column();
        if (column.waterY() <= column.groundY()) return;
        double speed = SurfaceRiverHydraulics.speed(sample.slope(), column.waterY() - column.groundY(),
                sample.normalizedOffset());
        record(chunk, localX, localZ, sample, speed);
    }

    static void record(ChunkAccess chunk, int localX, int localZ, SurfaceRiverPlan.Sample sample, double speed) {
        var column = sample.column();
        if (!column.active() || !validLocal(localX, localZ) || !(speed > 0 && speed <= 1)) return;
        chunk = unwrap(chunk);
        int bedY = column.groundY(), waterY = column.waterY();
        if (!validHeights(chunk.getMinBuildHeight(), chunk.getHeight(), bedY, waterY)) return;
        double length = Math.hypot(sample.downstreamX(), sample.downstreamZ());
        if (!Double.isFinite(length) || length <= 0) return;
        int flowX = (int) Math.round(sample.downstreamX() / length * speed * VELOCITY_SCALE);
        int flowZ = (int) Math.round(sample.downstreamZ() / length * speed * VELOCITY_SCALE);
        if (flowX == 0 && flowZ == 0) return;

        var holder = (Holder) chunk;
        Storage storage = holder.terrainDiffusion$surfaceCurrents();
        if (storage == null) {
            synchronized (holder) {
                storage = holder.terrainDiffusion$surfaceCurrents();
                if (storage == null) {
                    storage = new Storage(new long[COLUMNS]);
                    holder.terrainDiffusion$setSurfaceCurrents(storage);
                }
            }
        }
        long packed = (bedY & 0xffffL) | ((waterY & 0xffffL) << 16)
                | ((flowX & 0xffL) << 32) | ((flowZ & 0xffL) << 40);
        storage.put(localX | (localZ << 4), packed);
        chunk.setUnsaved(true);
    }

    public static Entry get(ChunkAccess chunk, int localX, int localZ) {
        if (!validLocal(localX, localZ)) return null;
        Storage storage = ((Holder) unwrap(chunk)).terrainDiffusion$surfaceCurrents();
        if (storage == null) return null;
        long packed = storage.get(localX | (localZ << 4));
        return packed == 0 ? null : decode(packed);
    }

    public static void copy(ChunkAccess source, ChunkAccess target) {
        source = unwrap(source);
        target = unwrap(target);
        if (source == target) return;
        Storage storage = ((Holder) source).terrainDiffusion$surfaceCurrents();
        ((Holder) target).terrainDiffusion$setSurfaceCurrents(storage == null ? null : storage.copy());
    }

    /** Sparse copy for a single chunk send. Never hand server-owned storage to a client. */
    public static long[] snapshot(ChunkAccess chunk) {
        Storage storage = ((Holder) unwrap(chunk)).terrainDiffusion$surfaceCurrents();
        return storage == null ? null : storage.save();
    }

    public static void write(ChunkAccess chunk, CompoundTag tag) {
        long[] entries = snapshot(chunk);
        if (entries == null) {
            tag.remove(NBT_KEY);
        } else {
            tag.putLongArray(NBT_KEY, entries);
        }
    }

    public static void read(ChunkAccess chunk, CompoundTag tag) {
        restore(chunk, tag.contains(NBT_KEY, Tag.TAG_LONG_ARRAY) ? tag.getLongArray(NBT_KEY) : null, null);
    }

    /** Publish once, after validating the same columns and heights as a saved chunk. */
    public static void restore(ChunkAccess chunk, long[] entries, ColumnFilter filter) {
        chunk = unwrap(chunk);
        ((Holder) chunk).terrainDiffusion$setSurfaceCurrents(entries == null ? null
                : unpack(entries, chunk.getMinBuildHeight(), chunk.getHeight(), filter));
    }

    static Storage unpack(long[] entries, int minY, int height, ColumnFilter filter) {
        if (entries == null || entries.length == 0 || entries.length > COLUMNS) return null;
        long[] columns = new long[COLUMNS];
        boolean found = false;
        for (long raw : entries) {
            if ((raw >>> 56) != 0) continue;
            int index = (int) (raw >>> 48);
            long packed = raw & COLUMN_MASK;
            Entry decoded = decode(packed);
            double magnitude = Math.hypot(decoded.flowX(), decoded.flowZ());
            if (columns[index] == 0 && validHeights(minY, height, decoded.bedY(), decoded.waterY())
                    && magnitude > 0 && magnitude <= 1
                    && (filter == null || filter.accept(index & 15, index >> 4, decoded))) {
                columns[index] = packed;
                found = true;
            }
        }
        return found ? new Storage(columns) : null;
    }

    /** Uses physical water in completed, already-loaded chunks and never plans terrain on a fluid tick. */
    public static Vec3 flow(BlockGetter view, BlockPos pos, FluidState fluid, Vec3 vanilla) {
        if (!(view instanceof ServerLevel level) || !fluid.is(FluidTags.WATER)
                || !WorldSurfaceRiverState.enabled(level)) return vanilla;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return vanilla;
        Entry entry = get(chunk, pos.getX() & 15, pos.getZ() & 15);
        int y = pos.getY();
        if (entry == null || y <= entry.bedY() || y > entry.waterY()
                || !chunk.getBlockState(pos).is(Blocks.WATER)) return vanilla;
        if (!chunk.getBlockState(new BlockPos(pos.getX(), entry.bedY(), pos.getZ())).isSolid()) return vanilla;
        return new Vec3(entry.flowX(), vanilla.y, entry.flowZ());
    }

    private static Entry decode(long packed) {
        return new Entry((short) packed, (short) (packed >>> 16),
                (byte) (packed >>> 32) / VELOCITY_SCALE, (byte) (packed >>> 40) / VELOCITY_SCALE);
    }

    private static ChunkAccess unwrap(ChunkAccess chunk) {
        return chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
    }

    private static boolean validLocal(int x, int z) {
        return x >= 0 && x < 16 && z >= 0 && z < 16;
    }

    private static boolean validHeights(int minY, int height, int bed, int water) {
        return bed >= Math.max(minY, Short.MIN_VALUE)
                && bed < water && water <= Short.MAX_VALUE && water < minY + height;
    }
}
