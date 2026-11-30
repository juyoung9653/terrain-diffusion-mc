package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.compat.streams.StreamsWetlandHandoff2173;
import com.github.xandergos.terraindiffusionmc.diagnostic.HydrologyObservations;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = StreamsWetlandHandoff2173.class, remap = false)
public abstract class HydrologyPlanTraceMixin {
    @Inject(method = "lakeBankDistance", at = @At("RETURN"), require = 0, remap = false)
    private static void tdProbe$shore(
            Object engine, int x, int y, int z, CallbackInfoReturnable<Double> cir) {
        HydrologyObservations.lakeDistance(x, y, z, cir.getReturnValueD());
    }
}
