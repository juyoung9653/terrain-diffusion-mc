package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.SurfaceRiverCurrentSync;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** BCC sends an empty column first. Better Cubic LOD binds currents as individual cubes finish. */
@Pseudo
@Mixin(targets = "dev.fallingcloud.bettercubicchunks.server.CubicServerLevel", remap = false)
abstract class CubicRiverCurrentSyncMixin {
    @Shadow @Final private ServerLevel level;

    @Inject(method = "onColumnSent", at = @At("RETURN"), require = 0)
    private void terrainDiffusion$sendCurrents(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        SurfaceRiverCurrentSync.sendCubic(player, level, pos);
    }

    // Run after RiverCurrentMixin's normal-order (1000) TAIL injection.
    @Inject(method = "finalizeFull", at = @At("TAIL"), order = 1100, require = 0)
    private void terrainDiffusion$lateCurrents(CallbackInfo ci, @Local(argsOnly = true) LevelChunk chunk) {
        SurfaceRiverCurrentSync.cubicSectionReady(level, chunk);
    }
}
