package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Scale the vanilla weather envelope for the active client only. Also consumed by Iris rainStrength. */
@Mixin(Level.class)
public abstract class RealismRainLevelMixin {
    @ModifyReturnValue(method = "getRainLevel", at = @At("RETURN"))
    private float terrainDiffusion$regionalRain(float original) {
        return LocalAtmosphere.rain((Level) (Object) this, original);
    }
}
