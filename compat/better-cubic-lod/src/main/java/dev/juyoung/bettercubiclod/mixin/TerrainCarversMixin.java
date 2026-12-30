package dev.juyoung.bettercubiclod.mixin;

import com.github.xandergos.terraindiffusionmc.world.geology.RegionalLandformGeneration;
import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundRivers;
import com.github.xandergos.terraindiffusionmc.world.river.RiverPreviewService;
import com.github.xandergos.terraindiffusionmc.world.river.WorldRiverPreviewState;
import com.github.xandergos.terraindiffusionmc.world.structure.StructurePlacementRuntime;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.OrogenyRiverWaterPlacer;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeGenRegion;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeGenerator;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk;
import dev.juyoung.bettercubiclod.TerrainDimensions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// BCC runs its own windowed carvers instead of NoiseBasedChunkGenerator.applyCarvers.
// Restore TD's callbacks around that single pass, keeping the cube's write mask.
@Mixin(value = CubeGenerator.class, remap = false)
abstract class TerrainCarversMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private RandomState randomState;
    @Shadow @Final private ChunkGenerator generator;

    @Inject(method = "applyCarvers", at = @At("HEAD"))
    private void bettercubiclod$protectTerrain(CubeGenRegion region, CubeScratchChunk chunk,
            StructureManager structures, GenerationStep.Carving step, CallbackInfo ci) {
        if (TerrainDimensions.isCubicTerrain(level) && generator instanceof NoiseBasedChunkGenerator) {
            if (WorldOrogenyRiverState.enabled(level)) {
                var pos = chunk.getPos();
                var water = LocalTerrainProvider.getOrogenyWaterTile(pos.getMinBlockX(), pos.getMinBlockZ());
                if (water != null) OrogenyRiverWaterPlacer.protectCarving(chunk, step, water);
            }
            StructurePlacementRuntime.protectCarving(region, generator, randomState, chunk, step);
        }
    }

    // 1.21.1 picks the carver list for a column at quart Y=0. Sampling each window at
    // a different Y can change the list (and therefore its random seeds) mid-cave.
    @ModifyArg(method = "carve", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/BiomeSource;getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;"),
            index = 1)
    private int bettercubiclod$carverBiomeY(int y) {
        return TerrainDimensions.isCubicTerrain(level) ? 0 : y;
    }

    @Inject(method = "applyCarvers", at = @At("RETURN"))
    private void bettercubiclod$finishTerrain(CubeGenRegion region, CubeScratchChunk chunk,
            StructureManager structures, GenerationStep.Carving step, CallbackInfo ci) {
        if (!TerrainDimensions.isCubicTerrain(level) || !(generator instanceof NoiseBasedChunkGenerator noise)) return;
        if (step == GenerationStep.Carving.AIR) {
            UndergroundRivers.apply(region, structures, noise, chunk);
            RegionalLandformGeneration.carve(region, structures, noise, randomState, chunk);
        }
        if (WorldRiverPreviewState.settings(level).enabled()) RiverPreviewService.apply(region, chunk);
    }
}
