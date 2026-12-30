package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath;

/** Matching full-height and half-height materials. Mud changes collision height. */
enum BedSediment {
    CLAY("clay_slab"), SAND("sand_slab"), GRAVEL("gravel_slab");

    final String slab;

    BedSediment(String slab) {
        this.slab = slab;
    }

    static BedSediment river(long seed, int x, int z, int scale, double speed, boolean supported) {
        if (!supported) return CLAY;
        // Coherent patches across chunk edges, from fines in quiet reaches to
        // coarser deposits in fast water. Keep a margin for bank-to-bank speed variation.
        double patch = FeatureEcologyMath.broadPatch(seed ^ 0x5249564552424544L, x, z, 11 * scale);
        double energy = speed + .30 * (patch - .5);
        if (energy < .105) return CLAY;
        return energy < .315 ? SAND : GRAVEL;
    }

    // A single neighbour is a normal sand/gravel boundary. Only bridge the
    // same deposit when it continues across both faces of the submerged step.
    static BedSediment acrossStep(BedSediment current, BedSediment high, BedSediment low) {
        return high == low && high != current ? high : null;
    }
}
