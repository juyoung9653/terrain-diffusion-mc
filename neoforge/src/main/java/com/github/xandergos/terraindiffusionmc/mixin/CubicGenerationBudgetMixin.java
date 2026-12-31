package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.CubicGenerationBudget;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.fallingcloud.bettercubicchunks.server.CubicServerLevel", remap = false)
abstract class CubicGenerationBudgetMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private int farThreads;
    @Unique private int td$pressure;
    @Unique private boolean td$active;

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void td$sampleQueues(CallbackInfo ci) {
        td$active = Boolean.getBoolean("td.batch.enabled") && WorldOrogenyRiverState.enabled(level);
        if (!td$active || level.getServer().isDedicatedServer()) return;
        // Both C2ME and the native scheduler post completed columns to the chunk source.
        var inference = LocalTerrainProvider.inferenceSnapshot();
        if (inference.queued() > 0 || inference.active() > 0
                || level.getChunkSource().getPendingTasksCount() > 16
                || level.getServer().getCurrentSmoothedTickTime() > 42f) td$pressure = 20;
        else if (td$pressure > 0) td$pressure--;
    }

    // BCC still applies all eligibility, retry, generation stage and band limits.
    @ModifyExpressionValue(method = "batchRun", at = @At(value = "FIELD",
            target = "Ldev/fallingcloud/bettercubicchunks/server/CubicServerLevel;batchHeight:I"), require = 0)
    private int td$runHeight(int original) {
        return td$active ? CubicGenerationBudget.runHeight(original) : original;
    }

    @ModifyExpressionValue(method = "adjustWorkers", at = @At(value = "FIELD",
            target = "Ldev/fallingcloud/bettercubicchunks/server/CubicServerLevel;configuredThreads:I"), require = 0)
    private int td$localWorkers(int original) {
        return td$active ? CubicGenerationBudget.localWorkers(original, farThreads, td$pressure > 0) : original;
    }
}
