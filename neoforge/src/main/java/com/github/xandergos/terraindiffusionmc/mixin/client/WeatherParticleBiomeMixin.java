package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.github.xandergos.terraindiffusionmc.client.WeatherParticleScope;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Some weather renderers use this second temperature check to select the particle type. */
@Mixin(Biome.class)
abstract class WeatherParticleBiomeMixin {
    @ModifyReturnValue(method = "warmEnoughToRain", at = @At("RETURN"))
    private boolean terrainDiffusion$particlePhase(boolean original, BlockPos pos) {
        if (!WeatherParticleScope.active()) return original;
        return LocalAtmosphere.particleWarmth(original, ((Biome)(Object)this).hasPrecipitation(), pos);
    }
}
