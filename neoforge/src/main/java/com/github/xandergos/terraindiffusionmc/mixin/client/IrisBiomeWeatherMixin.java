package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Pseudo;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.BiomeUniforms", remap = false)
public abstract class IrisBiomeWeatherMixin {
    @WrapOperation(method = "lambda$addBiomeUniforms$2", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"),
            require = 0)
    private static Biome.Precipitation terrainDiffusion$localPhase(Biome biome, BlockPos pos,
            Operation<Biome.Precipitation> original) {
        return LocalAtmosphere.irisPrecipitation(original.call(biome, pos), pos);
    }

    @ModifyExpressionValue(method = "lambda$addBiomeUniforms$3(Lnet/minecraft/client/player/LocalPlayer;)F",
            at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/mixinterface/ExtendedBiome;getDownfall()F"),
            require = 0)
    private static float terrainDiffusion$humidity(float original) {
        return LocalAtmosphere.humidity(original);
    }
}
