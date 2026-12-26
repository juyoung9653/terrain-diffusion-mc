package com.github.xandergos.terraindiffusionmc.world.river;

/** World-space bed and bank shapes that stay continuous across planned reaches. */
final class SurfaceRiverMorphology {
    static final double MAX_BANK_FACTOR = 1.32;

    private SurfaceRiverMorphology() { }

    record Bed(double depth, double riffle, boolean rockLedge) { }

    static Bed bed(long seed, int x, int z, int scale, double width, double openWidth,
                   double confinement, double slope, double distance, double offset, double bend) {
        double inside = offset * bend;
        // A broad thalweg gives diagonal blocks the same bed as nearby water.
        // The parabolic V4 cross-section could leave a chain of single-block holes.
        double shoulder = Math.max(0, (distance - .34) / .66);
        double section = 1 - shoulder * shoulder;
        double form = field(seed, x, z, scale, 14);
        double riffle = 1 - 2 * field(seed ^ 0x524946464c45L, x, z, scale, 23);
        double core = (1.65 + openWidth * .20 + Math.min(1, 5 * slope)) * Math.sqrt(confinement);
        // Bars collect on the inside of a bend. Leave some bends clear and vary the
        // toe of each bar so it does not follow the same contour along both banks.
        double bar = Math.max(0, inside) * (.35 + .85 * form);
        double pool = -Math.min(0, inside) * (.38 + .48 * (1 - form));
        double relief = (1 + .7 * Math.min(1, width / 5)) * riffle;
        double depth = (core - relief) * section * (1 + pool - bar);
        // An occasional rock shoulder in a wide, steep reach stays submerged.
        // Keep both the centre and the water beside the bank free of rock shoulders.
        double side = Math.abs(offset);
        boolean rock = width >= 3.8 && slope >= .035 && side >= .35 && side <= .78
                && depth >= 2.3 && field(seed ^ 0x524f434bL, x, z, scale, 6) > .74 && inside < .25;
        return new Bed(rock ? depth - .8 : depth, riffle, rock);
    }

    static double edgeMargin(int scale) { return .85 * Math.sqrt(scale); }

    static double edge(long seed, int x, int z, int scale) {
        double patch = field(seed ^ 0x5741544552454447L, x, z, scale, 12);
        return edgeMargin(scale) * smooth(.36, .83, patch);
    }

    static double bankWidth(long seed, int x, int z, int scale, double offset, double bend) {
        double inside = offset * bend;
        double variation = field(seed ^ 0x42414e4bL, x, z, scale, 12);
        return .62 + .52 * variation + .18 * inside;
    }

    /** Interpolate absolute floor height instead of moving the complete bed at every water step. */
    static int rasterDepth(double depth, double gradeY, int waterY, int limit) {
        return Math.clamp(waterY - (int) Math.round(gradeY - depth), 1, limit);
    }

    static SurfaceRiverHydraulics.Sediment bedMaterial(long seed, int x, int z, int scale, int depth,
                                                       double slope, double speed, double offset, double bend) {
        double patch = field(seed ^ 0x534544494d454e54L, x, z, scale, 7);
        double inside = offset * bend;
        double energy = Math.clamp(.58 * speed + .38 * smooth(.015, .105, slope) - .24 * inside, 0, 1);
        double rock = .83 * smooth(.25, .82, energy);
        // Scour and deposition depend on energy and depth. Avoid painting a
        // continuous band at any particular fraction of the channel width.
        double deposition = .02 + .28 * (1 - smooth(.20, .52, energy))
                + .55 * Math.max(0, inside) + (depth == 1 ? .05 : 0);
        if (patch < rock) return SurfaceRiverHydraulics.Sediment.ROCK;
        if (patch >= Math.min(1, rock + deposition)) return SurfaceRiverHydraulics.Sediment.GRAVEL;
        return patch < rock + deposition * .28 && speed < .30
                ? SurfaceRiverHydraulics.Sediment.CLAY : SurfaceRiverHydraulics.Sediment.SAND;
    }

    static SurfaceRiverHydraulics.Sediment bankMaterial(long seed, int x, int z, int scale, int cut,
                                                        double slope, double offset, double bend) {
        if (cut < 1) return SurfaceRiverHydraulics.Sediment.ORIGINAL;
        double patch = field(seed ^ 0x44525942414e4bL, x, z, scale, 8);
        double inside = offset * bend;
        if (inside > .15 && slope < .045 && patch > .87)
            return SurfaceRiverHydraulics.Sediment.SAND;
        if (cut >= 2 && patch < .22 + .27 * smooth(.02, .11, slope) - .12 * inside)
            return SurfaceRiverHydraulics.Sediment.GRAVEL;
        return patch > .68 ? SurfaceRiverHydraulics.Sediment.COARSE_DIRT : SurfaceRiverHydraulics.Sediment.ORIGINAL;
    }

    static double smooth(double low, double high, double value) {
        double t = Math.clamp((value - low) / (high - low), 0, 1);
        return t * t * (3 - 2 * t);
    }

    static double field(long seed, int x, int z, int scale, int span) {
        double size = span * Math.sqrt(scale);
        // Rotate the sampling grid so its longest patch edges do not run along X/Z.
        double u = (.8 * x + .6 * z) / size;
        double v = (-.6 * x + .8 * z) / size;
        return .73 * SurfaceRiverHydraulics.noise(seed, u, v)
                + .27 * SurfaceRiverHydraulics.noise(seed ^ 0x53484f414cL, 2.03 * u, 2.03 * v);
    }
}
