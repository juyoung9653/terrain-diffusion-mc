package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.world.level.biome.BiomeSource;

public final class TerrainDiffusionBiomeSources {
    public static TerrainDiffusionBiomeSource find(BiomeSource source) {
        return source instanceof TerrainDiffusionBiomeSource td ? td : null;
    }

    public static boolean isTerrainDiffusion(BiomeSource source) {
        return source.td;
    }
}
