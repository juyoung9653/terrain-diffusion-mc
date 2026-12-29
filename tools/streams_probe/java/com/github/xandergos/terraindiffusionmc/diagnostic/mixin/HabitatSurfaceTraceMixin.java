package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatWaterQueries;
import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatWaterTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.EcoSurfaceFeature;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = EcoSurfaceFeature.class, remap = false)
public abstract class HabitatSurfaceTraceMixin {
    @Inject(method = "place", at = @At("HEAD"))
    private void tdProbe$beforeSoil(FeaturePlaceContext<?> context, CallbackInfoReturnable<Boolean> callback) {
        if (HabitatTrace.enabled()) HabitatWaterTrace.snapshot(context.level().getChunk(context.origin()),
                "water.beforeSoil");
    }

    @ModifyExpressionValue(method = "place", at = @At(value = "INVOKE", target =
            "Lcom/github/xandergos/terraindiffusionmc/world/ecology/NaturalEcology;plannedWaterLevels" +
            "(Lnet/minecraft/world/level/chunk/ChunkGenerator;)" +
            "Lcom/github/xandergos/terraindiffusionmc/world/ecology/NaturalEcology$PlannedWaterLevels;"))
    private NaturalEcology.PlannedWaterLevels tdProbe$attachWaterCounter(NaturalEcology.PlannedWaterLevels plan,
            @Local(argsOnly = true) FeaturePlaceContext<?> context) {
        if (plan != null && HabitatTrace.enabled()
                && HabitatTrace.watches(context.origin().getX(), context.origin().getZ()))
            ((HabitatWaterQueries) (Object) plan).tdProbe$watchWaterQueries();
        return plan;
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void tdProbe$afterSoil(FeaturePlaceContext<?> context, CallbackInfoReturnable<Boolean> callback,
                                   @Local NaturalEcology.PlannedWaterLevels plan) {
        if (!HabitatTrace.enabled()) return;
        var origin = context.origin();
        if (HabitatTrace.watches(origin.getX(), origin.getZ())) {
            int queries = plan == null ? 0 : ((HabitatWaterQueries) (Object) plan).tdProbe$waterQueries();
            if (queries < 0) throw new IllegalStateException("Surface plan counter was not attached");
            HabitatTrace.record(origin.getX(), origin.getY(), origin.getZ(), "soil.waterQueries",
                    "queries=" + queries + " plan=" + (plan != null));
        }
        HabitatWaterTrace.snapshot(context.level().getChunk(context.origin()),
                "water.afterSoil");
    }
}
