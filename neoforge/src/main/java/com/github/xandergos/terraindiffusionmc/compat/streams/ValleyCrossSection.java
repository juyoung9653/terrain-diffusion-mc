package com.github.xandergos.terraindiffusionmc.compat.streams;

/** An immutable native centreline and its two surveyed valley flanks. Widths are half-widths in blocks. */
final class ValleyCrossSection {
    static final int HALO = 22;
    static final int MISSING = Short.MIN_VALUE;

    @FunctionalInterface
    interface Ground { int at(int x, int z); }

    private ValleyCrossSection() {}

    static double width(double width, double cx, double cz, double flowX, double flowZ, int water,
                        double junctionDistance, double outletDistance, Ground terrain) {
        double length = Math.hypot(flowX, flowZ);
        if (!(width >= 4 && width <= 9 && length > .01)) return width;
        double clearance = Math.min(junctionDistance, outletDistance) - Math.max(12, width * 3);
        if (!(clearance > 0)) return width;
        double nx = -flowZ / length, nz = flowX / length;
        double relief = Double.POSITIVE_INFINITY;
        for (int side : new int[]{-1, 1}) {
            // A three-point longitudinal mean suppresses single-pixel cliffs and exposed boulders.
            double mean = 0;
            for (int along = -1; along <= 1; along++) {
                int x = (int) Math.round(cx + side * nx * (width + 1) + along * nz);
                int z = (int) Math.round(cz + side * nz * (width + 1) - along * nx);
                int bank = terrain.at(x, z);
                if (bank == MISSING) return width;
                mean += bank / 3.0;
            }
            relief = Math.min(relief, mean - water);
        }
        double confinement = Math.clamp((relief - 2) / 5, 0, 1);
        return width * (1 - .25 * confinement * Math.min(1, clearance / 6));
    }
}
