package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.HydrologyObservations;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(
        targets =
                "com.github.xandergos.terraindiffusionmc.compat.streams.StreamsWetlandHandoff2173$WetlandMaskCache",
        remap = false)
public abstract class HydrologyValleyTraceMixin {
    @Inject(method = "fitValley", at = @At("RETURN"), require = 0, remap = false)
    private void tdProbe$width(
            Object input, int x, int z, CallbackInfoReturnable<Object> callback) {
        HydrologyObservations.planBoundary(x, z, input, callback.getReturnValue());
    }
}
