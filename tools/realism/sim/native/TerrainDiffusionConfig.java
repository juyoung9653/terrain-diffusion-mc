package com.github.xandergos.terraindiffusionmc.config;

/** Isolated model settings. No game registry or player configuration is loaded. */
public final class TerrainDiffusionConfig {
    public static int tileSize() { return 256; }
    public static int gpuMemoryMiB() { return 0; }
    public static String inferenceDevice() { return "gpu"; }
    public static boolean offloadModels() { return false; }
}
