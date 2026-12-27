package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologicalPalette;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(OreFeature.class)
public abstract class GeologicalOreMixin {
    @ModifyVariable(method = "place", at = @At("HEAD"), argsOnly = true)
    private FeaturePlaceContext<OreConfiguration> terrainDiffusion$hosts(FeaturePlaceContext<OreConfiguration> context) {
        return context.level() instanceof WorldGenRegion && Realism.enabled(context.chunkGenerator())
                ? GeologicalPalette.adaptOre(context) : context;
    }
}
