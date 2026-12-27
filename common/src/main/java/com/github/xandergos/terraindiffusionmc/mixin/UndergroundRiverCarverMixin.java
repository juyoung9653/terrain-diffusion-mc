package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundGeneration;
import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundRivers;
import com.github.xandergos.terraindiffusionmc.world.geology.RegionalLandformGeneration;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class UndergroundRiverCarverMixin {
    @Inject(method = "applyCarvers", at = @At("TAIL"))
    private void terrainDiffusion$undergroundRivers(WorldGenRegion region, long seed, RandomState random,
            BiomeManager biomes, StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step,
            CallbackInfo ci) {
        if (step == GenerationStep.Carving.AIR) {
            var generator = (NoiseBasedChunkGenerator) (Object) this;
            UndergroundGeneration.afterCarvers(region, structures, generator, chunk);
            UndergroundRivers.apply(region, structures, generator, chunk);
            RegionalLandformGeneration.carve(region, structures, generator, random, chunk);
            SurfaceRiverService.apply(region, chunk);
        }
    }
}
