package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.github.xandergos.terraindiffusionmc.client.WeatherParticleScope;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
public abstract class RealismWeatherMixin {
    @WrapMethod(method = "tickRain")
    private void terrainDiffusion$weatherTick(Camera camera, Operation<Void> original) {
        if (LocalAtmosphere.active()) WeatherParticleScope.run(() -> original.call(camera));
        else original.call(camera);
    }

    @WrapOperation(method = {"renderSnowAndRain", "tickRain"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"),
            require = 0)
    private Biome.Precipitation terrainDiffusion$precipitation(Biome biome, BlockPos pos,
            Operation<Biome.Precipitation> original) {
        return LocalAtmosphere.precipitation(original.call(biome, pos), pos);
    }
}
