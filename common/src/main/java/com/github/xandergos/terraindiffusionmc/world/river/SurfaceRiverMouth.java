package com.github.xandergos.terraindiffusionmc.world.river;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverMorphology.smooth;

/** Coastal transition, located once on the frozen height field before carving. */
record SurfaceRiverMouth(double x, double z, double dx, double dz, double unit, double side, double offshore,
                         Shelf shelf) {
    record Shelf(double reach, double tilt) { }

    static SurfaceRiverMouth locate(InfiniteRiverPlanner.Terrain terrain, int endX, int endZ,
                                    int startX, int startZ, int scale, double shoulder) {
        return locate(terrain, endX, endZ, startX, startZ, scale, shoulder, 0);
    }

    static SurfaceRiverMouth locate(InfiniteRiverPlanner.Terrain terrain, int endX, int endZ,
                                    int startX, int startZ, int scale, double shoulder, double halfWidth) {
        // The last routing cell can be tens of blocks offshore. Walk back to
        // the landward edge of the water connected to that cell.
        int steps = Math.max(Math.abs(endX - startX), Math.abs(endZ - startZ));
        if (steps == 0 || terrain.meters(endX, endZ) >= 0) return null;
        double vx = (endX - startX) / (double) steps, vz = (endZ - startZ) / (double) steps;
        for (int k = 1; k <= steps; k++) {
            if (terrain.meters((int) Math.round(endX - k * vx), (int) Math.round(endZ - k * vz)) < 0) continue;
            double length = Math.hypot(vx, vz);
            double x = endX - (k - .5) * vx, z = endZ - (k - .5) * vz;
            double dx = vx / length, dz = vz / length, unit = Math.sqrt(scale), side = Math.signum(shoulder);
            double offshore = (k - .5) * length * unit;
            Shelf shelf = null;
            if (halfWidth > 0) {
                // Read both flanks of the shoal in native terrain pixels. A broad
                // river spreads farther, but never past its last routing cell.
                double reach = Math.min(offshore, Math.min(13, 6 + halfWidth / unit));
                double cx = x + .65 * reach * dx / unit, cz = z + .65 * reach * dz / unit;
                double across = side * halfWidth / scale;
                int bar = terrain.meters((int) Math.round(cx - dz * across), (int) Math.round(cz + dx * across));
                int cut = terrain.meters((int) Math.round(cx + dz * across), (int) Math.round(cz - dx * across));
                shelf = new Shelf(reach, Math.clamp((cut - bar) / 3., -1, 1));
            }
            return new SurfaceRiverMouth(x * scale, z * scale, dx, dz, unit, side, offshore, shelf);
        }
        return null;
    }

    private double along(int bx, int bz) {
        return ((bx - x) * dx + (bz - z) * dz) / unit;
    }

    /** Bend away from the point bar. Keep the width of the flowing channel
     * separate from the much broader, shallow water over the beach. */
    double width(int bx, int bz, double cross, double extra) {
        return width(bx, bz, cross, extra, 0);
    }

    double width(int bx, int bz, double cross, double extra, long seed) {
        double a = along(bx, bz);
        double swing = smooth(-14, -3, a);
        double fan = cross * side > 0 ? 1 - swing : swing;
        double limit = SurfaceRiverChannel.MOUTH_WIDTH * unit;
        double width = extra + (limit * fan - extra) * smooth(-26, -15, a);
        if (shelf == null || a <= -68 || a >= -9) return width;
        // Continue the shoals into the lowland approach. Keep the flowing
        // core intact and vary only the extra width reserved for the estuary.
        double patch = SurfaceRiverMorphology.field(seed ^ 0x4241525637L, bx, bz, (int) Math.round(unit * unit), 14);
        double exposure = Math.signum(cross * side) * shelf.tilt;
        double channel = 1 - smooth(.30, .70, patch - .08 * exposure);
        double blend = smooth(-68, -48, a) * (1 - smooth(-20, -9, a));
        return width + .82 * blend * (limit * channel - width);
    }

    /** Only on a flat beach at sea level, inside the already indexed bank.
     * The cut bank sweeps out to sea while a shallower cove farther upstream
     * leaves a curved tongue of the other bank in place. */
    double opening(int bx, int bz, double offset) {
        double a = along(bx, bz);
        if (a <= -22 || a >= 6) return 0;
        // An upstream bend can run parallel to the beach at the same
        // longitudinal position but well beyond the mouth.
        double across = Math.abs((bz - z) * dx - (bx - x) * dz) / unit;
        double sweep = smooth(-14, .5, a);
        double cove = smooth(-22, -14, a) * (1 - smooth(-13, -4, a));
        // Sweep farther over a broad or low shelf than into the high beach.
        double span = shelf == null ? 24 : Math.clamp(
                shelf.reach * (1.5 + .5 * Math.signum(side * offset) * shelf.tilt), 10, 24);
        return unit * (1 - smooth(span, span + 10, across)) * (1 - smooth(1, 6, a)) * (side * offset < 0
                ? 12 * sweep * sweep : 5.5 * cove + 4 * smooth(-6, 2, a));
    }

    int ground(int bx, int bz, double offset, int water, int original, int depth) {
        double a = along(bx, bz);
        if (shelf != null && a > -13) {
            // Follow the cut bank, then spread back toward the lower side
            // of the shelf. A short, weaker arm washes around the outer bar.
            double turn = smooth(-13, 1, a);
            double t = a / shelf.reach;
            double spread = smooth(.05, .85, t);
            double axis = .16 - turn + (.58 + .25 * shelf.tilt) * spread;
            double radius = .82 - .36 * turn + .15 * spread;
            double cross = side * offset - axis;
            double main = 1 - smooth(0, radius, Math.abs(cross));
            double outer = cross + .79 * smooth(0, .64, t);
            double arm = (1 - smooth(.50, .81, t)) * (1 - smooth(0, .43, Math.abs(outer)));
            double groove = Math.max(main, .76 * arm) * (1 - smooth(.32, 1, t));
            // The rounded bed has at most one extra block on a shallow
            // shelf. A deeper seabed is already open and stays untouched.
            return Math.min(original, water - 1 - (int) Math.round(1.45 * groove));
        }
        // Blend over a longer approach on broad shelves so a widening
        // shoulder does not leave isolated pockets beside the deeper thread.
        double bend = smooth(shelf == null ? -26 : -26 - 1.5 * shelf.reach, -13, a);
        double axis = .16 - 1.29 * smooth(-13, 2, a);
        double radius = .82 - .53 * smooth(-11, 5, a);
        double groove = 1 - smooth(0, 1, Math.abs(side * offset - axis) / radius);
        double section = 1 + 1.45 * groove;
        double cut = depth + (section - depth) * bend;
        if (original >= water) return water - Math.max(1, (int) Math.round(cut));
        // Fade the remaining excavation into the native seabed. Never
        // raise the shelf or carry a channel-shaped mound into deeper water.
        double excess = Math.max(0, cut - (water - original));
        return original - (int) Math.round(excess * (1 - smooth(-3, Math.min(9, offshore), a)));
    }

    float oceanMix(int bx, int bz) {
        return (float) smooth(0, Math.min(22, offshore), along(bx, bz));
    }

    int bank(int bx, int bz, double offset, double distance, int water, int original, int ground) {
        double beach = smooth(-28, -6, along(bx, bz));
        double span = (offset * side > 0 ? 11 : 7) * unit;
        double profile = water + (original - water) * smooth(0, span, distance);
        return (int) Math.round(ground + Math.min(0, profile - ground) * beach);
    }

    boolean sand(long seed, int bx, int bz, int scale, double offset) {
        if (shelf != null && along(bx, bz) >= 0) return true;
        double beach = smooth(-31, -5, along(bx, bz));
        return beach > 0 && SurfaceRiverMorphology.field(seed ^ 0x4d4f555448L, bx, bz, scale, 8)
                < beach * (1 + .08 * side * offset);
    }
}
