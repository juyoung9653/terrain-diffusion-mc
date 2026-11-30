package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.river.RiverPreviewService;
import com.github.xandergos.terraindiffusionmc.world.river.WorldRiverPreviewState;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.StructureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Applies the bounded preview only after Minecraft has finished its carver pass. */
@Mixin(NoiseBasedChunkGenerator.class)
public class RiverPreviewCarverMixin {
    @org.spongepowered.asm.mixin.Unique
    private static final boolean terrainDiffusion$testBedGuard = Boolean.getBoolean("td.worldgen.experimentalRiverbedGuard");
    @Inject(method = "applyCarvers", at = @At("HEAD"))
    private void terrainDiffusion$protectPreparedBed(WorldGenRegion region, long seed, RandomState randomState,
                                                    BiomeManager biomeManager, StructureManager structureManager,
                                                    ChunkAccess chunk, GenerationStep.Carving carving, CallbackInfo ci) {
        if (!terrainDiffusion$testBedGuard || !(chunk instanceof ProtoChunk proto)
                || !WorldRiverPreviewState.settings(region.getLevel()).enabled()) return;
        var mask = proto.getOrCreateCarvingMask(carving);
        var pos = chunk.getPos();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int bed = RiverPreviewService.preparedBedY(region.getLevel(), pos.getMinBlockX() + x, pos.getMinBlockZ() + z);
            for (int y = Math.min(bed, chunk.getMaxBuildHeight() - 1);
                 y >= chunk.getMinBuildHeight() && RiverPreviewService.protectsBed(bed, y); y--)
                mask.set(x, y, z);
        }
    }

    @Inject(method = "applyCarvers", at = @At("TAIL"))
    private void terrainDiffusion$applyRiverPreview(WorldGenRegion region, long seed, RandomState randomState,
                                                    BiomeManager biomeManager, StructureManager structureManager,
                                                    ChunkAccess chunk, GenerationStep.Carving carving,
                                                    CallbackInfo ci) {
        NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
        if (!TerrainDiffusionBiomeSources.isTerrainDiffusion(generator.getBiomeSource())
                || !WorldRiverPreviewState.settings(region.getLevel()).enabled()) {
            return;
        }
        RiverPreviewService.apply(region, chunk);
    }
}
