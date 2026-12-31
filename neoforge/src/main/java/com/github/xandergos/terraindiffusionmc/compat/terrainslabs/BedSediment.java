package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

/** Mineral steps on ocean and beach shores. */
enum BedSediment {
    SAND("sand_slab"), GRAVEL("gravel_slab");

    final String slab;

    BedSediment(String slab) {
        this.slab = slab;
    }

    // A single neighbour is a normal sand/gravel boundary. Only bridge the
    // same deposit when it continues across both faces of the submerged step.
    static BedSediment acrossStep(BedSediment current, BedSediment high, BedSediment low) {
        return high == low && high != current ? high : null;
    }
}
