package dev.juyoung.bettercubiclod.mixin;

import dev.juyoung.bettercubiclod.VoxyHeight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Pseudo
@Mixin(targets = "me.cortex.voxy.client.core.VoxyRenderSystem", remap = false)
abstract class VoxyRenderHeightMixin {
    private static final String TRACKER = "Lme/cortex/voxy/client/core/rendering/RenderDistanceTracker;"
            + "<init>(IIILjava/util/function/LongConsumer;Ljava/util/function/LongConsumer;)V";

    // NodeManager rejects roots whose descendants would wrap when packed at LOD 0.
    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = TRACKER), index = 1)
    private int bettercubiclod$minRoot(int min) {
        return VoxyHeight.minRoot(min);
    }

    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = TRACKER), index = 2)
    private int bettercubiclod$maxRoot(int max) {
        return VoxyHeight.maxRoot(max);
    }
}
