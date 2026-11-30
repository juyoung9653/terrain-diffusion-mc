package com.github.xandergos.terraindiffusionmc.world;

/** Binds an optional surface catalog to the actual per-world RandomState surface system. */
public interface RegionalSurfaceSystem {
    void terrainDiffusion$bindRegionalSource(TerrainDiffusionBiomeSource source);
}
