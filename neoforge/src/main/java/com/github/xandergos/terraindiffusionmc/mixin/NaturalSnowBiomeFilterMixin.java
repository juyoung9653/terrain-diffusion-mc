package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.snow.NaturalSnowCover;
import com.github.xandergos.terraindiffusionmc.compat.snow.RestoredSurface;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.MiscOverworldPlacements;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The vanilla unshifted snow feature is filtered at the bottom of the chunk, often a cave. */
@Mixin(BiomeFilter.class)
public abstract class NaturalSnowBiomeFilterMixin {
    @WrapOperation(method = "shouldPlace", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/BiomeGenerationSettings;hasFeature(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;)Z"))
    private boolean terrainDiffusion$surfaceSnow(BiomeGenerationSettings settings, PlacedFeature placed,
                                                Operation<Boolean> original,
                                                @Local(argsOnly = true) PlacementContext context,
                                                @Local(argsOnly = true) BlockPos origin) {
        boolean allowed = original.call(settings, placed);
        if (allowed && !HabitatTrace.enabled()) return true;
        if (origin.getY() != context.getMinBuildHeight()
                || !(context.getLevel() instanceof WorldGenRegion region)
                || origin.getX() != region.getCenter().getMinBlockX()
                || origin.getZ() != region.getCenter().getMinBlockZ()
                || !NaturalSnowCover.defaultFreezePlacement(placed)
                || region.getLevel().dimension() != Level.OVERWORLD
                || region.registryAccess().registryOrThrow(Registries.PLACED_FEATURE)
                        .get(MiscOverworldPlacements.FREEZE_TOP_LAYER) != placed) return allowed;
        int x = origin.getX(), z = origin.getZ();
        boolean trace = HabitatTrace.watches(x, z);
        boolean retry = !allowed && NaturalEcology.habitatRevision(context.generator()) >= 1;
        if (!retry && !trace) return allowed;

        // The feature still runs at its original step and origin. Do not resample below deep water.
        int y = context.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        if (y <= origin.getY()) return allowed;
        var surface = region.getBiome(new BlockPos(x, y, z));
        boolean surfaceAllows = context.generator().getBiomeGenerationSettings(surface).hasFeature(placed);
        boolean result = allowed || retry && surfaceAllows
                && RestoredSurface.prepare(region, origin, context.generator());
        if (trace) HabitatTrace.record(x, origin.getY(), z, "snow.filter",
                "origin=" + region.getBiome(origin).unwrapKey() + " allowed=" + allowed
                + " surfaceY=" + y + " surface=" + surface.unwrapKey()
                + " surfaceAllows=" + surfaceAllows + " result=" + result);
        return result;
    }
}
