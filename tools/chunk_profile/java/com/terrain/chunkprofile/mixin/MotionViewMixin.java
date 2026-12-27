package com.terrain.chunkprofile.mixin;

import com.terrain.chunkprofile.MotionClip;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Camera.setup has its own TAIL writers, including the ocean height offset. */
@Mixin(GameRenderer.class)
public abstract class MotionViewMixin {
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            shift = At.Shift.AFTER), require = 1, allow = 1)
    private void tdProfile$beforeViewMatrices(CallbackInfo ci) {
        MotionClip.lockView((GameRenderer) (Object) this);
    }
}
