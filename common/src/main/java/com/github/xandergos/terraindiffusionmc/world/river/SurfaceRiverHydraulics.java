package com.github.xandergos.terraindiffusionmc.world.river;

/** A bounded current and deposition rule for the planned water surface. */
final class SurfaceRiverHydraulics {
    private SurfaceRiverHydraulics() { }

    enum Sediment { ORIGINAL, CLAY, SAND, GRAVEL, ROCK, COARSE_DIRT }

    /** Slope is the downstream drop in blocks per horizontal block. */
    static double speed(double slope, int depth, double offset) {
        if (depth < 1 || !Double.isFinite(slope) || !Double.isFinite(offset)) return 0;
        double conveyance = Math.sqrt(Math.min(depth, 4));
        double centerSpeed = Math.min(.95, .20 + 1.50 * conveyance * Math.sqrt(Math.max(0, slope)));
        double edge = Math.min(1, Math.abs(offset));
        return centerSpeed * (1 - .38 * edge * edge);
    }

    static Sediment bed(double slope, int depth, double offset, double patch) {
        double current = speed(slope, depth, offset);
        double edge = Math.abs(offset);
        if (current >= .56) {
            return patch < .62 || current > .75 ? Sediment.ROCK : Sediment.GRAVEL;
        }
        if (current <= .32 && (edge > .58 || depth < 2)) {
            if (current < .26 && patch < .34) return Sediment.CLAY;
            return patch < .76 ? Sediment.SAND : Sediment.GRAVEL;
        }
        if (current < .31 && depth >= 2 && patch < .24) return Sediment.CLAY;
        return patch < .78 ? Sediment.GRAVEL : Sediment.ROCK;
    }

    static Sediment bank(double slope, int cut, double patch) {
        if (cut < 1) return Sediment.ORIGINAL;
        if (slope > .035 && cut >= 2 && patch > .69) return Sediment.GRAVEL;
        return patch < .26 ? Sediment.COARSE_DIRT : Sediment.ORIGINAL;
    }

    /**
     * A rectangular hydraulic radius approximates confinement: the same depth moves
     * water more freely in a wider reach. Measure the cross-section in native units.
     */
    static double speedV2(double slope, int depth, double halfWidth, int scale, double offset, double bend) {
        if (depth < 1 || halfWidth <= 0 || scale < 1 || !Double.isFinite(halfWidth)
                || !Double.isFinite(slope) || !Double.isFinite(offset) || !Double.isFinite(bend)) return 0;
        double d = Math.min(12, (double) depth / scale);
        double width = 2 * Math.min(128, halfWidth / scale);
        double radius = width * d / (width + 2 * d);
        double current = .16 + 1.35 * Math.cbrt(radius * radius) * Math.sqrt(Math.max(0, slope));
        double edge = Math.min(1, Math.abs(offset));
        return Math.min(.95, current * (1 - .30 * edge * edge) * (1 - .40 * bendSide(offset, bend)));
    }

    /** The unconfined discharge width and the actual channel use the same world scale. */
    static double confinement(double openHalfWidth, double halfWidth) {
        return Math.clamp(openHalfWidth / halfWidth, 1, 2.5);
    }

    static int depthV4(double openHalfWidth, double confinement, double slope, double offset,
                       double inside, int depthLimit) {
        double core = (1.65 + openHalfWidth * .20 + Math.min(1., 5 * slope)) * Math.sqrt(confinement);
        return Math.clamp((int) Math.round(core * (1 - offset * offset) * (1 - .85 * inside)), 1, depthLimit);
    }

    /** Depth offsets part of the lost width, leaving a bounded increase in velocity. */
    static double speedV4(double slope, int depth, double halfWidth, int scale, double offset,
                          double bend, double confinement) {
        return Math.min(.95, speedV2(slope, depth, halfWidth, scale, offset, bend) * Math.sqrt(confinement));
    }

    static double speedV5(SurfaceRiverPlan.Sample sample) {
        var column = sample.column();
        if (!column.active() || column.waterY() <= column.groundY()) return 0;
        double offset = sample.normalizedOffset();
        double confinement = sample.confinement();
        double width = column.halfWidth();
        int scale = sample.scale();
        // Neighbouring pools and riffles carry the same river. Use its nominal
        // profile for conveyance, then accelerate the shallower field.
        int nominal = depthV4(width * confinement, confinement, sample.slope(),
                Math.abs(offset), offset * sample.bend(), 5 + scale);
        double current = speedV4(sample.slope(), nominal, width, scale, offset, sample.bend(), confinement);
        current = Math.min(.95, current * (1 + .30 * sample.riffle() * (1 - .7 * Math.abs(offset))));
        // Two units keep diagonal currents representable in the saved signed bytes.
        // A V12 inland terminus also settles into slack water instead of pushing at its bank.
        float mix = Math.max(sample.oceanMix(), sample.inlandMix());
        return mix == 0 ? current : current + (2. / 127 - current) * mix;
    }

    static Sediment bedV2(double slope, double speed, double offset, double bend, double patch) {
        double inside = bendSide(offset, bend);
        double edge = Math.min(1, Math.abs(offset));
        double energy = Math.clamp(.72 * speed + .27 * smooth(.008, .080, slope) - .32 * inside, 0, 1);
        double rock = .80 * smooth(.20, .86, energy);
        double fines = Math.min(1 - rock, (1 - smooth(.20, .62, energy))
                * Math.clamp(.24 + .47 * edge + .45 * inside, 0, .90));
        if (patch < rock) return Sediment.ROCK;
        if (patch >= rock + fines) return Sediment.GRAVEL;
        double clay = Math.clamp(.22 + .36 * inside + .22 * (1 - energy) - .09 * edge, .08, .75);
        return patch < rock + fines * clay ? Sediment.CLAY : Sediment.SAND;
    }

    static Sediment bankV2(double slope, int cut, double offset, double bend, double patch) {
        if (cut < 1) return Sediment.ORIGINAL;
        double inside = bendSide(offset, bend);
        double grade = smooth(.015, .075, slope);
        double exposed = Math.clamp(.12 + .34 * grade - .35 * inside, 0, .75);
        if (cut >= 2 && patch < exposed) return Sediment.GRAVEL;
        if (patch > .78 && inside > .34 && grade < .35) return Sediment.SAND;
        return patch > .73 ? Sediment.COARSE_DIRT : Sediment.ORIGINAL;
    }

    private static double bendSide(double offset, double bend) {
        return Math.clamp(offset, -1, 1) * Math.clamp(bend, -1, 1);
    }

    private static double smooth(double low, double high, double value) {
        double t = Math.clamp((value - low) / (high - low), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Smooth patches avoid a new block choice every column along a bar or shoal. */
    static double patch(long seed, int x, int z) {
        return patch(seed, x, z, 1);
    }

    static double patch(long seed, int x, int z, int scale) {
        return .70 * noise(seed, x, z, 11 * scale) + .30 * noise(seed ^ 0x5249564552424544L, x, z, 23 * scale);
    }

    private static double noise(long seed, int x, int z, int size) {
        int gx = Math.floorDiv(x, size), gz = Math.floorDiv(z, size);
        double dx = Math.floorMod(x, size) / (double) size;
        double dz = Math.floorMod(z, size) / (double) size;
        return interpolateNoise(seed, gx, gz, dx, dz);
    }

    static double noise(long seed, double x, double z) {
        int gx = (int) Math.floor(x), gz = (int) Math.floor(z);
        return interpolateNoise(seed, gx, gz, x - gx, z - gz);
    }

    private static double interpolateNoise(long seed, int gx, int gz, double dx, double dz) {
        dx = dx * dx * (3 - 2 * dx);
        dz = dz * dz * (3 - 2 * dz);
        double a = value(seed, gx, gz), b = value(seed, gx + 1, gz);
        double c = value(seed, gx, gz + 1), d = value(seed, gx + 1, gz + 1);
        return (a + (b - a) * dx) * (1 - dz) + (c + (d - c) * dx) * dz;
    }

    private static double value(long seed, int x, int z) {
        long bits = seed ^ ((long) x * 0x9E3779B97F4A7C15L) ^ ((long) z * 0xD1B54A32D192ED03L);
        bits = (bits ^ (bits >>> 30)) * 0xBF58476D1CE4E5B9L;
        bits = (bits ^ (bits >>> 27)) * 0x94D049BB133111EBL;
        return ((bits ^ (bits >>> 31)) >>> 11) * 0x1.0p-53;
    }
}
