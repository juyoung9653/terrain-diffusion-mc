package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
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

    public record Entry(int bedY, int waterY, double flowX, double flowZ) {
        boolean contains(int y) { return y > bedY && y <= waterY; }

        Vec3 apply(int y, boolean actualWater, boolean solidBed, Vec3 vanilla) {
            return contains(y) && actualWater && solidBed ? new Vec3(flowX, vanilla.y, flowZ) : vanilla;
        }
    }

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
        private boolean changed;

        private Storage(long[] columns) {
            this.columns = columns;
        }

        private synchronized long get(int index) {
            return columns[index];
        }

        private synchronized void put(int index, long value) {
            if (columns[index] == value) return;
            columns[index] = value;
            changed = true;
        }

        /** A completed cubic section can add many columns in a single pass. */
        public synchronized boolean takeChanges() {
            boolean result = changed;
            changed = false;
            return result;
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

    /** Water still occupies the upper half of a submerged bottom slab. */
    public static boolean carriesWater(BlockState state) {
        return state.is(Blocks.WATER) || submergedStep(state);
    }

    private static boolean submergedStep(BlockState state) {
        return state.getBlock() instanceof SlabBlock
                && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                && state.getFluidState().is(FluidTags.WATER) && state.getFluidState().isSource();
    }

    /** Also called by BCC with planned heights when rebinding a completed column.
     * Water is inclusive. Read the first solid bed under the actual water before encoding. */
    public static void record(ChunkAccess chunk, int localX, int localZ, int bedY, int waterY,
                              OrogenyWaterTile tile, int scale) {
        if (!validLocal(localX, localZ)) return;
        chunk = unwrap(chunk);
        if (waterY < chunk.getMinBuildHeight() || waterY >= chunk.getMaxBuildHeight()) return;
        BlockPos top = new BlockPos(chunk.getPos().getBlockX(localX), waterY, chunk.getPos().getBlockZ(localZ));
        if (!tile.contains(top.getX(), top.getZ())) return;
        BlockState surface = chunk.getBlockState(top);
        // Keep the block check here for Better Cubic LOD's record hook.
        if (!surface.is(Blocks.WATER) && !submergedStep(surface)) return;
        int x = top.getX() - tile.minX, z = top.getZ() - tile.minZ;
        bedY = OrogenyRiverWaterPlacer.actualBed(chunk, top, bedY);
        if (bedY == OrogenyWaterTile.NONE) return;
        double speed = SurfaceRiverHydraulics.speed(tile, x, z, waterY - bedY, scale);
        long packed = encode(bedY, waterY, tile.downstreamX[z][x], tile.downstreamZ[z][x], speed);
        if (packed == 0) return;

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
        storage.put(localX | (localZ << 4), packed);
        chunk.setUnsaved(true);
    }

    static long encode(int bedY, int waterY, int dx, int dz, double speed) {
        if (bedY < Short.MIN_VALUE || waterY > Short.MAX_VALUE || waterY <= bedY
                || dx < -1 || dx > 1 || dz < -1 || dz > 1 || dx == 0 && dz == 0) return 0;
        if (!(speed > 0 && speed <= 1)) return 0;
        double length = Math.hypot(dx, dz);
        int flowX = (int) Math.round(dx / length * speed * VELOCITY_SCALE);
        int flowZ = (int) Math.round(dz / length * speed * VELOCITY_SCALE);
        if (flowX == 0 && flowZ == 0) return 0;
        return (bedY & 0xffffL) | ((waterY & 0xffffL) << 16)
                | ((flowX & 0xffL) << 32) | ((flowZ & 0xffL) << 40);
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
        writeSnapshot(tag, snapshot(chunk));
    }

    static void writeSnapshot(CompoundTag tag, long[] entries) {
        if (entries == null || entries.length == 0) {
            tag.remove(NBT_KEY);
        } else {
            tag.putLongArray(NBT_KEY, entries);
        }
    }

    public static void read(ChunkAccess chunk, CompoundTag tag) {
        restore(chunk, readSnapshot(tag), null);
    }

    static long[] readSnapshot(CompoundTag tag) {
        return tag.contains(NBT_KEY, Tag.TAG_LONG_ARRAY) ? tag.getLongArray(NBT_KEY) : null;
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
                || !WorldOrogenyRiverState.enabled(level)) return vanilla;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return vanilla;
        Entry entry = get(chunk, pos.getX() & 15, pos.getZ() & 15);
        int y = pos.getY();
        if (entry == null || !entry.contains(y)) return vanilla;
        return entry.apply(y, carriesWater(chunk.getBlockState(pos)),
                chunk.getBlockState(pos.atY(entry.bedY())).isSolid(), vanilla);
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
