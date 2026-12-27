package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(LevelRenderer.class)
public abstract class RealismCloudMixin {
    @ModifyVariable(method = "renderClouds", at = @At("HEAD"), ordinal = 0, argsOnly = true, require = 0)
    private double terrainDiffusion$crosswindX(double x) { return LocalAtmosphere.cloudsX(x); }

    @ModifyVariable(method = "renderClouds", at = @At("HEAD"), ordinal = 2, argsOnly = true, require = 0)
    private double terrainDiffusion$crosswindZ(double z) { return LocalAtmosphere.cloudsZ(z); }

    @ModifyExpressionValue(method = "renderClouds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/DimensionSpecialEffects;getCloudHeight()F"), require = 0)
    private float terrainDiffusion$cloudHeight(float original) {
        return LocalAtmosphere.cloudHeight(original);
    }
}
