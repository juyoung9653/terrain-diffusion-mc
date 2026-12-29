package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.compat.snow.NaturalSnowCover;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.stream.Collectors;

/** Probe-only observations of fixed water columns. Read the owner directly, even under a canopy. */
public final class HabitatWaterTrace {
    private static final BlockPos[] BEDS = {
            new BlockPos(-6826, 70, 11703), new BlockPos(-6828, 70, 11702),
            new BlockPos(-6823, 84, 11692),
            new BlockPos(3113, -23, -1056), new BlockPos(-7906, -32, -4457),
            new BlockPos(-6856, -52, 11672), new BlockPos(-4756, -12, -2032)
    };

    private HabitatWaterTrace() {}

    public static void completed(ChunkAccess chunk, ChunkStatus status) {
        if (!HabitatTrace.enabled()) return;
        if (status == ChunkStatus.NOISE || status == ChunkStatus.SURFACE || status == ChunkStatus.CARVERS
                || status == ChunkStatus.FEATURES) snapshot(chunk, "water." + status);
    }

    public static void snapshot(ChunkAccess chunk, String stage) {
        if (!HabitatTrace.enabled()) return;
        for (BlockPos bed : BEDS) {
            int x = bed.getX(), z = bed.getZ();
            if (chunk.getPos().x != x >> 4 || chunk.getPos().z != z >> 4 || !HabitatTrace.watches(x, z)) continue;
            HabitatTrace.record(x, bed.getY(), z, stage, "below=" + chunk.getBlockState(bed.below())
                    + " bed=" + chunk.getBlockState(bed) + " above=" + chunk.getBlockState(bed.above())
                    + " above2=" + chunk.getBlockState(bed.above(2)));
        }
    }

    public static void written(ChunkAccess chunk, BlockPos pos, BlockState before, BlockState requested) {
        if (!HabitatTrace.enabled() || before == null || before == requested) return;
        // A few noise / surface writers pass local X and Z to ChunkAccess.
        int x = chunk.getPos().getMinBlockX() + (pos.getX() & 15), y = pos.getY();
        int z = chunk.getPos().getMinBlockZ() + (pos.getZ() & 15);
        if (!HabitatTrace.watches(x, z)) return;
        HabitatPlants.treeWrite(chunk, x, y, z, before, requested);
        boolean fixedWater = false;
        for (BlockPos bed : BEDS) {
            if (x == bed.getX() && z == bed.getZ() && y >= bed.getY() - 1 && y <= bed.getY() + 2) {
                fixedWater = true;
                break;
            }
        }
        if (!fixedWater && !NaturalSnowCover.isSnow(before) && !NaturalSnowCover.isSnow(requested)) return;
        String writer = StackWalker.getInstance().walk(frames -> frames.skip(3).limit(10)
                .map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber())
                .collect(Collectors.joining(" <- ")));
        HabitatTrace.record(x, y, z, fixedWater ? "water.write" : "snow.write",
                "before=" + before + " requested=" + requested + " actual=" + chunk.getBlockState(pos)
                + " writer=" + writer);
    }
}
