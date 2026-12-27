package com.github.xandergos.terraindiffusionmc.world;

import java.util.Locale;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Side-effect-free scoring shared by terrain forecasts and loaded-block confirmation. */
final class TerrainFindSearch {
    enum Kind {
        PEAK, RIDGE, CLIFF, VALLEY, PLAIN, COAST, LAKE,
        SALT_CAVE(SALT), GYPSUM_CAVE(GYPSUM), SULFUR_CAVE(SULFUR),
        ICE_CAVE(ICE), GLOW_CAVE(GLOW), UNDERGROUND_LAKE;

        final int mineral;
        Kind() { this(0); }
        Kind(int mineral) { this.mineral = mineral; }
        String key() { return name().toLowerCase(Locale.ROOT); }
        boolean cave() { return mineral != 0 || this == UNDERGROUND_LAKE; }
    }

    static final int UNKNOWN = Integer.MIN_VALUE;
    static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};
    interface Heights { int at(int x, int z); }
    record Area(int x, int z, int radius, int minX, int maxX, int minZ, int maxZ) {
        double distance(int px, int pz) { return Math.hypot(px - (double) x, pz - (double) z); }
        boolean contains(int px, int pz) {
            return px >= minX && px <= maxX && pz >= minZ && pz <= maxZ && distance(px, pz) <= radius;
        }
    }

    /** Read a signed, weight-normalized coarse channel at the actual block centre.
     * These broad statistics only rank tiles and can never identify a specific cave. */
    static float coarse(float[] raw, int col, int row, int w, int h, int cell, int x, int z, int channel) {
        double fx = (x + .5) / cell - .5 - col, fz = (z + .5) / cell - .5 - row;
        int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz), plane = w * h;
        if (ix < 0 || iz < 0 || ix + 1 >= w || iz + 1 >= h) return Float.NaN;
        double sum = 0;
        for (int dz = 0; dz <= 1; dz++) for (int dx = 0; dx <= 1; dx++) {
            int i = (iz + dz) * w + ix + dx;
            float weight = raw[6 * plane + i];
            if (!(weight > 1e-6f)) return Float.NaN;
            float root = raw[channel * plane + i] / weight;
            sum += root * Math.abs(root) * (dx == 0 ? 1 - (fx - ix) : fx - ix)
                    * (dz == 0 ? 1 - (fz - iz) : fz - iz);
        }
        return (float) sum;
    }

    static double hint(Kind kind, float mean, float low, float temperature, float rain) {
        if (!Float.isFinite(mean) || !Float.isFinite(low)) return 0;
        if (kind == Kind.COAST) return 1 / (1 + Math.abs(mean) / 300.) + (mean >= 0 && low < 0 ? 1 : 0);
        if (mean < -100) return 0;
        float relief = Math.max(0, mean - low);
        return switch (kind) {
            case PEAK, RIDGE -> Math.max(0, mean + relief) / 1200.;
            case VALLEY, CLIFF -> relief / 600.;
            case PLAIN -> low > 10 ? 1 / (1 + relief / 120.) : 0;
            case SALT_CAVE, GYPSUM_CAVE -> 1 / (1 + Math.max(0, rain) / 350.);
            case ICE_CAVE -> Math.max(.02, (10 - temperature) / 20.);
            case GLOW_CAVE, UNDERGROUND_LAKE -> Math.max(.02, rain / 1200.);
            case SULFUR_CAVE -> Math.max(.02, (temperature + 10) / 25.);
            default -> 0;
        };
    }

    static boolean broadCandidate(Kind kind, float mean, float low) {
        if (!(mean > 0)) return false;
        return switch (kind) {
            case PEAK, RIDGE -> mean > 300 && mean - low > 200;
            case CLIFF, VALLEY -> mean - low > 250;
            case COAST -> low < 0;
            case PLAIN -> low > 10 && mean - low < 120;
            default -> false;
        };
    }

    /** Positive scores require measurements, including opposing slopes at crests and troughs. */
    static double shape(Kind kind, Heights heights, int x, int z, int scale) {
        int centre = heights.at(x, z);
        if (centre < SEA_LEVEL) return 0;
        int minDrop = Integer.MAX_VALUE, maxDrop = Integer.MIN_VALUE;
        int ridge = 0, valley = 0, face = 0;
        for (int i = 0; i < 4; i++) {
            int dx = DX[i], dz = DZ[i];
            int span = Math.min(24, 12 + 4 * scale);
            int a = heights.at(x + dx * span, z + dz * span);
            int b = heights.at(x - dx * span, z - dz * span);
            if (a == UNKNOWN || b == UNKNOWN) return 0;
            int lo = centre - Math.max(a, b), hi = centre - Math.min(a, b);
            minDrop = Math.min(minDrop, lo);
            maxDrop = Math.max(maxDrop, hi);
            ridge = Math.max(ridge, lo);
            valley = Math.max(valley, -hi);
            if (kind == Kind.CLIFF || kind == Kind.COAST) {
                int near = kind == Kind.CLIFF ? 4 : 3;
                int u = heights.at(x + dx * near, z + dz * near);
                int v = heights.at(x - dx * near, z - dz * near);
                if (u == UNKNOWN || v == UNKNOWN) return 0;
                face = Math.max(face, centre - Math.min(u, v));
            }
        }
        return switch (kind) {
            case PEAK -> minDrop >= 2 && maxDrop >= 8 ? minDrop + .25 * maxDrop + (centre - 63) / 16. : 0;
            case RIDGE -> ridge >= 7 && minDrop <= 2 ? ridge : 0;
            case CLIFF -> face >= 5 && maxDrop >= 10 ? face + maxDrop * .25 : 0;
            case VALLEY -> valley >= 6 && maxDrop >= -2 ? valley : 0;
            case PLAIN -> centre > 64 && Math.max(Math.abs(minDrop), Math.abs(maxDrop)) <= 2
                    ? 4 - Math.max(Math.abs(minDrop), Math.abs(maxDrop)) : 0;
            case COAST -> centre - face < SEA_LEVEL - 1 && centre - maxDrop < SEA_LEVEL - 1
                    ? 1 + Math.min(20, maxDrop) * .05 : 0;
            default -> 0;
        };
    }

    private TerrainFindSearch() {}
}
