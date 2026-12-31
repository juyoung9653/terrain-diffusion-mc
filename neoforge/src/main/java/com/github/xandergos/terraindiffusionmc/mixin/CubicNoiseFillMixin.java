package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.CubicNoiseFill;
import com.github.xandergos.terraindiffusionmc.world.structure.TerrainDiffusionChunkGenerator;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** BCC calls doFill directly with its clamped cube range, bypassing fillFromNoise. */
@Mixin(NoiseBasedChunkGenerator.class)
abstract class CubicNoiseFillMixin {
    @Shadow private NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager structures,
                                                Blender blender, RandomState random) {
        throw new AssertionError();
    }

    @WrapMethod(method = "doFill")
    private ChunkAccess terrainDiffusion$fillWindow(Blender blender, StructureManager structures,
            RandomState random, ChunkAccess chunk, int minCell, int count, Operation<ChunkAccess> original) {
        if (CubicNoiseFill.ACTIVE && (Object)this instanceof TerrainDiffusionChunkGenerator td) {
            var plan = td.planCubicNoise(blender, structures, random, chunk, minCell, count);
            if (plan != null) {
                var noise = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structures, blender, random));
                if (plan.verify()) {
                    var result = original.call(blender, structures, random, chunk, minCell, count);
                    plan.apply(noise.aquifer(), true);
                    return result;
                }
                plan.apply(noise.aquifer(), false);
                return chunk;
            }
        }
        return original.call(blender, structures, random, chunk, minCell, count);
    }
}
