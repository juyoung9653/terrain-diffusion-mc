package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.greeneries.GreeneriesPlacementGuard;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Lush 2.2 scatters mushrooms with direct writes independent of its grass feature. */
@Pseudo
@Mixin(targets = "com.rhysr6s.lush.worldgen.feature.MushroomScatterFeature", remap = false)
public abstract class LushMushroomScatterFeatureMixin {
    @WrapOperation(method = "place", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/WorldGenLevel;setBlock(Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;I)Z"), require = 1)
    private boolean terrainDiffusion$checkMushroom(WorldGenLevel level, BlockPos pos, BlockState state,
                                                     int flags, Operation<Boolean> original) {
        return GreeneriesPlacementGuard.allowsHabitat(level, pos, state) && original.call(level, pos, state, flags);
    }
}
