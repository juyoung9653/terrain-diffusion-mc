package dev.juyoung.cubicsurface.mixin;

import dev.fallingcloud.bettercubicchunks.chunk.CubicColumnState;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.CubeApplier;
import dev.fallingcloud.bettercubicchunks.server.light.CubeLightBatch;
import dev.fallingcloud.bettercubicchunks.worldgen.cube.CubeWorldGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Ask BCC to recompute missing direct sources during its own repair passes. */
@Mixin(value = CubeApplier.class, remap = false)
abstract class ExposedSkyRepairMixin {
    @Shadow @Final private ThreadedLevelLightEngine lightEngine;
    @Shadow @Final private CubeWorldGenerator cubeWorld;

    @Inject(method = "scanSkyLight", at = @At("HEAD"))
    private void cubicsurface$checkExposedSky(LevelChunk column, CubicColumnState state, int index,
                                               CubeLightBatch light, CallbackInfo callback) {
        if (cubeWorld != null || column.getLevel().dimension() != Level.OVERWORLD
                || !column.getLevel().dimensionType().hasSkyLight() || !state.isMaterialized(index)) return;
        if (column.getSections()[index].hasOnlyAir()) return;
        var pos = column.getPos();
        int cy = state.sectionYOfIndex(index);
        var sky = lightEngine.getLayerListener(LightLayer.SKY).getDataLayerData(SectionPos.of(pos, cy));
        if (sky == null) {
            light.sectionStatus(cy, false);
        } else if (sky.isDefinitelyFilledWith(15)) {
            return;
        }
        // A saved TERRAIN or DECORATED section may have no sky array at all.
        // The sparse incremental pass stops at the first 15 below the defect.
        // Request the normal column source pass only when direct sky is missing.
        var sources = column.getSkyLightSources();
        boolean firstPass = state.status(index) == CubeStatus.DECORATED;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int source = sources.getLowestSourceY(x, z);
                if ((source >> 4) != cy) continue;
                if (sky != null && sky.get(x, source & 15, z) == 15 && sky.get(x, 15, z) == 15) continue;
                // The threaded engine owns the arrays and computes occlusion.
                // Keep the batch non-empty so BCC waits before finalizing this cube.
                light.check(BlockPos.asLong(pos.getMinBlockX() + x, source, pos.getMinBlockZ() + z));
                if (firstPass) {
                    // BCC deduplicates this stage using lightChecked. Adjacent
                    // and 200-tick FULL checks retain incremental repair only.
                    lightEngine.propagateLightSources(pos);
                    return;
                }
            }
        }
    }
}
