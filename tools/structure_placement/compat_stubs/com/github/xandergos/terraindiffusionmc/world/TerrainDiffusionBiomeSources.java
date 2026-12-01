package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.world.level.biome.BiomeSource;

public final class TerrainDiffusionBiomeSources {
    public static boolean isTerrainDiffusion(BiomeSource source) {
        return source.td;
    }
}
