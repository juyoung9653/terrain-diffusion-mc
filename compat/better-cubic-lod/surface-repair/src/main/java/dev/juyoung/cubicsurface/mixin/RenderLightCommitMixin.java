package dev.juyoung.cubicsurface.mixin;

import dev.juyoung.cubicsurface.client.CubeRenderUpdates;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class RenderLightCommitMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I", shift = At.Shift.AFTER))
    private void cubicsurface$afterLightCommit(CallbackInfo callback) {
        CubeRenderUpdates.redraw(level);
    }
}
