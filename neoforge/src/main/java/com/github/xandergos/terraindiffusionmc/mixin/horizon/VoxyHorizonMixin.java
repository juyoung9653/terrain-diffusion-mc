package com.github.xandergos.terraindiffusionmc.mixin.horizon;

import com.github.xandergos.terraindiffusionmc.client.horizon.HorizonPreview;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only the audited client renderer, after occlusion traversal and opaque terrain, before water and sky. */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.AbstractRenderPipeline", remap = false)
abstract class VoxyHorizonMixin {
    @Inject(method = "runPipeline(Lme/cortex/voxy/client/core/rendering/Viewport;III)V",
            at = @At(value = "INVOKE", target = "Lme/cortex/voxy/client/core/AbstractRenderPipeline;postOpaquePreTranslucent(Lme/cortex/voxy/client/core/rendering/Viewport;)V"),
            require = 0, remap = false)
    private void terrainDiffusion$horizon(@Coerce Object viewport, int target, int width, int height,
                                          CallbackInfo ci) {
        HorizonPreview.drawVoxy(this, viewport);
    }
}
