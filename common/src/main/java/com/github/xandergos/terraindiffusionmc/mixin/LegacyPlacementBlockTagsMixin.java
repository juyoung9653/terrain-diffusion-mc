package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.LegacyPlacementBlockTags;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagLoader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(TagLoader.class)
public abstract class LegacyPlacementBlockTagsMixin {
    @Shadow @Final private String directory;

    @ModifyExpressionValue(method = "load", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/resources/FileToIdConverter;listMatchingResourceStacks(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"),
            require = 1, allow = 1)
    private Map<ResourceLocation, List<Resource>> terrainDiffusion$legacyPlacementBlockTags(
            Map<ResourceLocation, List<Resource>> current, @Local(argsOnly = true) ResourceManager resources) {
        return LegacyPlacementBlockTags.addMissing(directory, current, resources);
    }
}
