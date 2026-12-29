package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatPlants;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Preserve the original lazy stream, including failed filters and nested mod feature calls. */
@Mixin(PlacedFeature.class)
public abstract class HabitatPlacedFeatureMixin {
    @WrapMethod(method = "placeWithContext")
    private boolean terrainDiffusion$habitatScope(PlacementContext context, RandomSource random,
                                                   BlockPos origin, Operation<Boolean> original) {
        if (!HabitatPlants.enabled() || context.topFeature().isEmpty()
                || !(context.getLevel() instanceof WorldGenRegion region)
                || origin.getY() != context.getMinBuildHeight()
                || origin.getX() != region.getCenter().getMinBlockX()
                || origin.getZ() != region.getCenter().getMinBlockZ())
            return original.call(context, random, origin);
        try (var plants = HabitatPlants.begin(context, origin)) {
            boolean placed = original.call(context, random, origin);
            if (plants != null) plants.finish(placed);
            return placed;
        }
    }

    @ModifyExpressionValue(method = "placeWithContext", at = @At(value = "INVOKE",
            target = "Ljava/util/stream/Stream;flatMap(Ljava/util/function/Function;)Ljava/util/stream/Stream;"))
    private Stream<BlockPos> terrainDiffusion$countStages(Stream<BlockPos> result,
            @Local(argsOnly = true) PlacementContext context, @Local PlacementModifier modifier) {
        var plants = HabitatPlants.current(context);
        return plants == null ? result : plants.observe(modifier, result);
    }

    @WrapOperation(method = "lambda$placeWithContext$4", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/feature/ConfiguredFeature;place(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private static boolean terrainDiffusion$plantResult(ConfiguredFeature<?, ?> feature, WorldGenLevel level,
            ChunkGenerator generator, RandomSource random, BlockPos pos, Operation<Boolean> original,
            @Local(argsOnly = true) PlacementContext context) {
        var plants = HabitatPlants.current(context);
        if (plants != null) plants.startAttempt(pos);
        boolean placed = original.call(feature, level, generator, random, pos);
        if (plants != null) plants.attempt(pos, placed);
        return placed;
    }
}
