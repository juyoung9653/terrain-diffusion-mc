package com.github.xandergos.terraindiffusionmc.world.structure;

/** Exclusive bounds and levels follow NoiseBasedChunkGenerator and WetlandFluidPicker. */
record StructureColumnRules(int minY, int maxY) {
    static final int SEA_LEVEL = 63;

    // TD density is top - y. Its zero at y=0 is ambiguous when a terrain tile is absent.
    // Higher perched water may instead be suppressed by a river. Ask the native picker.
    StructureHeightCache.Heights heights(int top, int wetlandLevel) {
        int surface = Math.max(top, SEA_LEVEL);
        if (top == 0 || top <= minY || top > maxY || wetlandLevel > surface) return null;
        return new StructureHeightCache.Heights(top - 1, surface - 1);
    }

    // Also valid for native height pairs from the same generator. Without aquifers or
    // veins, stone is continuous through the floor and nothing lies above a dry surface.
    boolean drySupport(int floor, int surface, int cut, int fill) {
        return floor == surface && floor >= SEA_LEVEL - 1
                && (long) floor - cut - 1 >= minY && (long) floor + fill < maxY;
    }
}
