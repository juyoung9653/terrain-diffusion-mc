package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatPlants;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The last predicate sees the actual stop cell, even on a failed search. Never rerun the scan. */
@Mixin(EnvironmentScanPlacement.class)
public abstract class HabitatEnvironmentScanMixin {
    @Inject(method = "getPositions", at = @At(value = "INVOKE", ordinal = 3,
            target = "Lnet/minecraft/world/level/levelgen/blockpredicates/BlockPredicate;test(Ljava/lang/Object;Ljava/lang/Object;)Z"))
    private void terrainDiffusion$scanEnd(PlacementContext context, RandomSource random, BlockPos start,
            CallbackInfoReturnable<Stream<BlockPos>> result, @Local BlockPos.MutableBlockPos stop) {
        var plants = HabitatPlants.current(context);
        if (plants != null) plants.scanEnd(start, stop);
    }
}
