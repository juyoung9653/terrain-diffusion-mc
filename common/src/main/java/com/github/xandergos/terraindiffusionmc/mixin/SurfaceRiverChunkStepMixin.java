package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStatusTask;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.concurrent.CompletableFuture;

/** Keep ChunkStep's normal completion, profiling and persisted-status publication. */
@Mixin(ChunkStep.class)
public abstract class SurfaceRiverChunkStepMixin {
    @WrapOperation(method = "apply", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/status/ChunkStatusTask;doWork(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<ChunkAccess> terrainDiffusion$surfaceStep(ChunkStatusTask task, WorldGenContext context,
            ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
            Operation<CompletableFuture<ChunkAccess>> original) {
        var status = step.targetStatus();
        if ((status == ChunkStatus.STRUCTURE_STARTS || status == ChunkStatus.CARVERS)
                && chunk.getPersistedStatus().isBefore(status)) {
            return SurfaceRiverService.generate(context.level(), chunk, status == ChunkStatus.CARVERS,
                    () -> original.call(task, context, step, cache, chunk));
        }
        return original.call(task, context, step, cache, chunk);
    }
}
