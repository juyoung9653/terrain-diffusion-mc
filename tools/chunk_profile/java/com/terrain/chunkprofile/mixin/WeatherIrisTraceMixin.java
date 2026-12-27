package com.terrain.chunkprofile.mixin;

import com.terrain.chunkprofile.WeatherAudit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
abstract class WeatherIrisTraceMixin {
    @Inject(method = "getRainStrength()F", at = @At("RETURN"), require = 0)
    private static void audit$rainStrength(CallbackInfoReturnable<Float> result) {
        WeatherAudit.irisStrength(result.getReturnValueF());
    }
}
