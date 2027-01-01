package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.structure.TemplateGroundProcessor;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Common endpoint for jigsaw (including legacy) and direct template pieces alike. */
@Mixin(StructureTemplate.class)
public abstract class TemplateGroundMixin {
    @ModifyVariable(method = "placeInWorld", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private StructurePlaceSettings terrainDiffusion$keepGround(StructurePlaceSettings settings, ServerLevelAccessor level) {
        if (!(level instanceof WorldGenRegion) || settings.getBoundingBox() == null
                || !TerrainDiffusionBiomeSources.isTerrainDiffusion(level.getLevel().getChunkSource().getGenerator().getBiomeSource())
                || settings.getProcessors().contains(TemplateGroundProcessor.ROAD)) return settings;
        return settings.copy().addProcessor(TemplateGroundProcessor.forTemplate((StructureTemplate)(Object)this));
    }
}
