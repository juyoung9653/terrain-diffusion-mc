package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.Optional;

@Mixin(StructurePlacement.class)
public interface StructurePlacementAccess {
    @Accessor("locateOffset") net.minecraft.core.Vec3i terrainDiffusion$locateOffset();
    @Accessor("frequencyReductionMethod") StructurePlacement.FrequencyReductionMethod terrainDiffusion$frequencyMethod();
    @Accessor("frequency") float terrainDiffusion$frequency();
    @Accessor("salt") int terrainDiffusion$salt();
    @Accessor("exclusionZone") Optional<StructurePlacement.ExclusionZone> terrainDiffusion$exclusionZone();
}
