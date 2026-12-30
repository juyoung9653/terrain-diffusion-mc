package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.terrainslabs.RegionalBedMaterial;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
public abstract class RegionalBedMaterialMixin {
    // The slab feature runs before sediment disks. Read their combined result
    // once while decorating the owner chunk, before lighting and fluid ticks.
    @Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
    private void terrainDiffusion$bedMaterials(WorldGenLevel level, ChunkAccess chunk, StructureManager structures,
                                              CallbackInfo ci) {
        var settings = WorldOrogenyRiverState.settings();
        if (settings != null && settings.regional() && WorldOrogenyRiverState.enabled(level.getLevel()))
            RegionalBedMaterial.finish(level, chunk, settings.seed(), settings.scale());
    }
}
