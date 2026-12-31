package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.CubicGenerationBudget;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.github.xandergos.terraindiffusionmc.world.GenerationProfile;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import com.github.xandergos.terraindiffusionmc.pipeline.GenerationTimeline;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.fallingcloud.bettercubicchunks.server.CubicServerLevel", remap = false)
abstract class CubicGenerationBudgetMixin {
    @Shadow @Final private ServerLevel level;
    @Unique private boolean td$active;

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void td$sampleQueues(CallbackInfo ci) {
        td$active = GenerationProfile.forLevel(level).batchCubes() && WorldOrogenyRiverState.enabled(level);
    }

    // BCC still applies all eligibility, retry, generation stage and band limits.
    @ModifyExpressionValue(method = "batchRun", at = @At(value = "FIELD",
            target = "Ldev/fallingcloud/bettercubicchunks/server/CubicServerLevel;batchHeight:I"), require = 0)
    private int td$runHeight(int original) {
        return td$active ? CubicGenerationBudget.runHeight(original) : original;
    }


    @ModifyArg(method = "submitGeneration(JLdev/fallingcloud/bettercubicchunks/server/CubicServerLevel$TaskKind;"
            + "Lnet/minecraft/world/level/chunk/ChunkAccess;[J[[ILdev/fallingcloud/bettercubicchunks/server/gen/CubeGenWindow;[J)V", index = 0, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/concurrent/ThreadPoolExecutor;execute(Ljava/lang/Runnable;)V"))
    private Runnable td$measureCube(Runnable job) {
        return GenerationTimeline.cube(job);
    }
}
