package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.CubicViewIndex;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Collection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.fallingcloud.bettercubicchunks.server.tracking.CubeViewTracker", remap = false)
abstract class CubicViewIndexMixin {
    @Unique private CubicViewIndex td$index;

    // update also handles remove. No index is enabled until this hook has run.
    @Inject(method = "update", at = @At("HEAD"), require = 0)
    private void td$change(CallbackInfo ci) {
        if (td$index != null) td$index.invalidate();
        else if ("server".equalsIgnoreCase(System.getProperty("td.engine.profile", "single")))
            td$index = new CubicViewIndex();
    }

    @ModifyExpressionValue(method = "priority", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;values()Ljava/util/Collection;"), require = 0)
    private Collection<?> td$column(Collection<?> views, @Local(ordinal = 0) int x, @Local(ordinal = 2) int z) {
        return td$index == null ? views : td$index.candidates(views, x, z);
    }
}
