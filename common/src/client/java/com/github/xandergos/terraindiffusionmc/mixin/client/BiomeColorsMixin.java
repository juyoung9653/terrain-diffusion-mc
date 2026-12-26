package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.ClientEcologyTint;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.world.level.ColorResolver;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Wrap before renderers retain resolver identities. Leave the water resolver untouched. */
@Mixin(BiomeColors.class)
public abstract class BiomeColorsMixin {
    @Shadow @Final @Mutable public static ColorResolver GRASS_COLOR_RESOLVER;
    @Shadow @Final @Mutable public static ColorResolver FOLIAGE_COLOR_RESOLVER;

    @Inject(method = "<clinit>", at = @At("TAIL"))
    private static void terrainDiffusion$blendEcology(CallbackInfo ci) {
        GRASS_COLOR_RESOLVER = ClientEcologyTint.wrap(GRASS_COLOR_RESOLVER, false);
        FOLIAGE_COLOR_RESOLVER = ClientEcologyTint.wrap(FOLIAGE_COLOR_RESOLVER, true);
    }
}
