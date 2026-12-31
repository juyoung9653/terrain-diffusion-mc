package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.OrogenyRiverWaterPlacer;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = NoiseBasedChunkGenerator.class, priority = 1100)
public final class OrogenyRiverGenerationMixin {
    // Resolve the biome's dry topsoil before Orogeny decides how to dress the submerged floor.
    @Inject(method = "buildSurface(Lnet/minecraft/server/level/WorldGenRegion;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;)V", at = @At("RETURN"))
    private void terrainDiffusion$finishOrogenyRivers(WorldGenRegion region, StructureManager manager,
                                                     RandomState random, ChunkAccess chunk, CallbackInfo ci) {
        var settings = WorldOrogenyRiverState.settings();
        if (settings == null) return;
        var tile = terrainDiffusion$orogenyTile(region, chunk);
        if (tile != null) OrogenyRiverWaterPlacer.place(chunk, tile, settings.scale());
    }

    @Inject(method = "applyCarvers", at = @At("HEAD"))
    private void terrainDiffusion$protectOrogenyBeds(WorldGenRegion region, long seed, RandomState random,
                                                   BiomeManager biomes, StructureManager manager, ChunkAccess chunk,
                                                   GenerationStep.Carving step, CallbackInfo ci) {
        var tile = terrainDiffusion$orogenyTile(region, chunk);
        if (tile != null) OrogenyRiverWaterPlacer.protectCarving(chunk, step, tile);
    }

    @Unique
    private static OrogenyWaterTile terrainDiffusion$orogenyTile(WorldGenRegion region, ChunkAccess chunk) {
        return WorldOrogenyRiverState.enabled(region.getLevel())
                ? LocalTerrainProvider.getOrogenyWaterTile(chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ()) : null;
    }
}
