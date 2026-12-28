package com.github.xandergos.terraindiffusionmc.world;

/** The same scale and natural profile as the independent profile-6 survey. */
public final class WorldScaleManager {
    public static int getCurrentScale() { return 1; }
    public static int clampScale(int scale) { return Math.clamp(scale, 1, 6); }
    public static int naturalTerrainProfile() { return 6; }
    public static boolean isFastGroundSampling() { return true; }
    public static boolean isNaturalTerrain() { return true; }
}
