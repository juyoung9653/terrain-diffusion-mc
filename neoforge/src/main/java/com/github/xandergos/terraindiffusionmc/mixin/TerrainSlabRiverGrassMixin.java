package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.terrainslabs.RegionalBedMaterial;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Terrain Slabs 3.5.2-ts.2 routes both full-block and slab spread to this check. */
@Pseudo
@Mixin(targets = "net.countered.terrainslabs.block.customslabs.soilslabs.SpreadingSoilSlab", remap = false)
public abstract class TerrainSlabRiverGrassMixin {
    @Inject(method = "canPropagate", at = @At("RETURN"), cancellable = true, require = 1)
    private static void terrainDiffusion$submergedGrass(BlockState proposed, LevelReader view, BlockPos pos,
                                                       CallbackInfoReturnable<Boolean> result) {
        if (result.getReturnValueZ() && RegionalBedMaterial.blocksGrassSpread(proposed, view, pos))
            result.setReturnValue(false);
    }
}
