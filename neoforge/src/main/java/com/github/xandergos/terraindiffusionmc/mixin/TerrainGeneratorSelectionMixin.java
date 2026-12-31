package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.TerrainDiffusionChunkGenerator;
import net.minecraft.server.level.ChunkMap;
import com.github.xandergos.terraindiffusionmc.world.GenerationProfile;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Install before ChunkMap creates its RandomState, structure state and WorldGenContext. */
@Mixin(ChunkMap.class)
public abstract class TerrainGeneratorSelectionMixin {
    @Shadow @Final private ServerLevel level;

    @ModifyVariable(method = "<init>", argsOnly = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getSeed()J", ordinal = 0))
    private ChunkGenerator terrainDiffusion$selectGenerator(ChunkGenerator original) {
        if (level.dimension() != Level.OVERWORLD || !GenerationProfile.useGenerator()) return original;
        return TerrainDiffusionChunkGenerator.select(original);
    }
}
