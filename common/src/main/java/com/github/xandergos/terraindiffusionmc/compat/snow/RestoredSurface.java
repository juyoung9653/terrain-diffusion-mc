package com.github.xandergos.terraindiffusionmc.compat.snow;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** Only the recovered vanilla pass may mark a column. Scoped to one decoration region, never a chunk save. */
public final class RestoredSurface {
    public interface Holder {
        RestoredSurface terrainDiffusion$surface();
        void terrainDiffusion$setSurface(RestoredSurface surface);
    }

    private final int x0, z0, sea;
    private final ChunkGenerator generator;
    private BlockPos pending;
    private long[] ice;
    private byte[] snow;

    private RestoredSurface(BlockPos origin, ChunkGenerator generator) {
        this.pending = origin;
        this.x0 = origin.getX();
        this.z0 = origin.getZ();
        this.generator = generator;
        this.sea = generator.getSeaLevel();
    }

    /** Called only after the original filter denied the exact registered placement and the surface accepted it. */
    public static boolean prepare(WorldGenRegion region, BlockPos origin, ChunkGenerator generator) {
        if (!(region instanceof Holder holder) || holder.terrainDiffusion$surface() != null) return false;
        holder.terrainDiffusion$setSurface(new RestoredSurface(origin, generator));
        return true;
    }

    // The single BiomeFilter passes the same position object to the feature. A copied position
    // or a duplicate call must not acquire permission to record writes.
    static RestoredSurface claim(WorldGenLevel level, ChunkGenerator generator, BlockPos origin) {
        RestoredSurface cover = get(level);
        if (cover == null || cover.pending == null) return null;
        BlockPos expected = cover.pending;
        cover.pending = null;
        return expected == origin && generator == cover.generator
                && origin.getY() == level.getMinBuildHeight()
                && cover.x0 == origin.getX() && cover.z0 == origin.getZ() ? cover : null;
    }

    private static RestoredSurface get(WorldGenLevel level) {
        return level instanceof Holder holder ? holder.terrainDiffusion$surface() : null;
    }

    private int index(BlockPos pos) {
        int x = pos.getX() - x0, z = pos.getZ() - z0;
        return x >= 0 && x < 16 && z >= 0 && z < 16 ? x + (z << 4) : -1;
    }

    void froze(BlockPos pos) {
        if (pos.getY() != sea - 1) return;
        int i = index(pos);
        if (i < 0) return;
        if (ice == null) ice = new long[4];
        ice[i >>> 6] |= 1L << (i & 63);
    }

    void covered(BlockPos pos, BlockState support, int layers) {
        int dy = pos.getY() - sea;
        if (dy < 0 || dy > 7 || layers < 1 || layers > 7) return;
        int i = index(pos);
        if (i < 0 || !(support.is(Blocks.SAND) || support.is(Blocks.GRAVEL)
                || dy == 0 && support.is(Blocks.ICE) && markedIce(i))) return;
        if (snow == null) snow = new byte[256];
        snow[i] = (byte) ((layers << 3) | dy);
    }

    private boolean markedIce(int i) {
        return ice != null && i >= 0 && (ice[i >>> 6] & (1L << (i & 63))) != 0;
    }

    public static boolean wasWater(WorldGenLevel level, BlockPos pos) {
        RestoredSurface cover = get(level);
        return cover != null && pos.getY() == cover.sea - 1 && cover.markedIce(cover.index(pos))
                && level.getBlockState(pos).is(Blocks.ICE);
    }

    public static boolean wasAir(WorldGenLevel level, BlockPos pos) {
        RestoredSurface cover = get(level);
        if (cover == null || cover.snow == null) return false;
        int i = cover.index(pos);
        if (i < 0) return false;
        int mark = cover.snow[i];
        if (mark == 0 || pos.getY() != cover.sea + (mark & 7)) return false;
        BlockState state = level.getBlockState(pos);
        return state.is(Blocks.SNOW) && state.getValue(SnowLayerBlock.LAYERS) == (mark >>> 3);
    }
}
