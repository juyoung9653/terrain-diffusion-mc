package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.Arrays;

/** Round shallow coves into long freshwater shores before density and fluids read the same plan. */
final class FreshwaterPlanOutline {
    private static final int REACH = 4, SUPPORT = 8, SIDE = SUPPORT * 2 + 1;
    private static final int ARM_PROOF = 13;
    static final int HALO = ARM_PROOF + REACH;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    private FreshwaterPlanOutline() {}

    static void apply(short[][] heights, short[][] rawWater, int pad,
                           int worldX0, int worldZ0, float metresPerBlock, long seed) {
        if (rawWater == null) return;
        if (pad < HALO) throw new IllegalArgumentException("missing freshwater outline halo");
        int h = heights.length, w = heights[0].length;
        int endX = w - pad, endZ = h - pad;
        short[][] fringe = null;
        Support support = new Support();
        for (int z = pad - REACH; z < endZ + REACH; z++) {
            for (int x = pad - REACH; x < endX + REACH; x++) {
                short level = rawWater[z][x];
                if (level <= 63) continue;
                int sides = 0;
                for (int k = 0; k < 4; k++)
                    if (rawWater[z + DZ[k]][x + DX[k]] == 0) sides |= 1 << k;
                if (sides == 0) continue;
                boolean broad = support.broad(rawWater, x, z, level);
                for (int k = 0; k < 4; k++) {
                    if ((sides & 1 << k) == 0) continue;
                    int dx = DX[k], dz = DZ[k];
                    if (blindArm(rawWater, x, z, dx, dz, level)) {
                        if (fringe == null) fringe = new short[endZ - pad][endX - pad];
                        roundTip(rawWater, heights, fringe, pad, x, z, dx, dz, level, metresPerBlock);
                    }
                    if (!broad) continue;
                    int firstX = x + dx, firstZ = z + dz;
                    if (firstX >= pad && firstX < endX && firstZ >= pad && firstZ < endZ
                            && corner(rawWater, heights, x, z, dx, dz, level, metresPerBlock)) {
                        if (fringe == null) fringe = new short[endZ - pad][endX - pad];
                        fringe[firstZ - pad][firstX - pad] = level;
                    }
                    boolean divide = false;
                    for (int n = 2; n <= REACH * 2; n++)
                        if (rawWater[z + dz * n][x + dx * n] != 0) { divide = true; break; }
                    if (divide) continue;
                    double radius = setback(seed, worldX0 + x, worldZ0 + z, dx == 0);
                    // Rasterise a rounded lobe, not parallel offsets of every
                    // bank. Each accepted dry column has a four-neighbour path
                    // from this donor through original low, compatible ground.
                    for (int t = -REACH + 1; t < REACH; t++) {
                        int tangent = Math.abs(t);
                        if (1 + tangent * tangent > radius * radius) continue;
                        int tx = x, tz = z;
                        boolean open = true;
                        // Walk outward first. Then move along the first shelf
                        // row to reach this part of the arc. Never jump a ridge.
                        for (int i = 0; i <= tangent; i++) {
                            tx = x + dx - dz * Integer.signum(t) * i;
                            tz = z + dz + dx * Integer.signum(t) * i;
                            if (!safe(rawWater, heights, tx, tz, dx, dz, level, metresPerBlock)) {
                                open = false; break;
                            }
                        }
                        if (!open) continue;
                        for (int n = 1; n * n + tangent * tangent <= radius * radius; n++) {
                            int px = tx + (n - 1) * dx, pz = tz + (n - 1) * dz;
                            if (n > 1 && !safe(rawWater, heights, px, pz, dx, dz, level, metresPerBlock)) break;
                            if (px < pad || px >= endX || pz < pad || pz >= endZ) continue;
                            if (fringe == null) fringe = new short[endZ - pad][endX - pad];
                            fringe[pz - pad][px - pad] = level;
                        }
                    }
                }
            }
        }
        if (fringe != null) {
            // Commit after all donors have been evaluated: fringe never seeds
            // more fringe, irrespective of visit order or request bounds.
            for (int z = pad; z < endZ; z++) for (int x = pad; x < endX; x++) {
                short level = fringe[z - pad][x - pad];
                if (level == 0) continue;
                heights[z][x] = (short) Math.ceil((level - 1 - 63) * metresPerBlock);
                rawWater[z][x] = level;
            }
        }
    }

    /** A short, blind, narrow tongue leading back into a broad sheet. Its
     * blunt cap is often flush, unlike the raised long banks. The spine must
     * pre-exist and continue into the pond; an isolated pool or a straight
     * through-channel is not a source. */
    private static boolean blindArm(short[][] water, int x, int z, int dx, int dz, short level) {
        if (water[z - dz][x - dx] != level) return false;
        int broadRows = 0;
        for (int n = 0; n <= ARM_PROOF; n++) {
            int px = x - dx * n, pz = z - dz * n;
            if (water[pz][px] != level) return false;
            int width = 1;
            for (int s = -1; s <= 1; s += 2)
                for (int d = 1; d <= 4 && water[pz + dx * s * d][px - dz * s * d] == level; d++) width++;
            if (n < 4 && width > 3) return false;
            if (n >= 4 && width >= 5) broadRows++;
        }
        if (broadRows < 2) return false;
        for (int n = 1; n <= 5; n++) for (int t = -2; t <= 2; t++)
            if (water[z + dz * n + dx * t][x + dx * n - dz * t] != 0) return false;
        return true;
    }

    private static void roundTip(short[][] water, short[][] heights, short[][] fringe, int pad,
                                 int x, int z, int dx, int dz, short level, float metres) {
        for (int u = -2; u <= 2; u++) for (int v = -2; v <= 2; v++) {
            if (u * u + v * v > 5) continue;
            // Walk a four-connected path from the spine. A high shoulder or a
            // different water table blocks the cut; never tunnel through it.
            int px = x, pz = z;
            boolean open = true;
            for (int step = 0; step < Math.abs(u) + Math.abs(v); step++) {
                if (step < Math.abs(u)) { px += dx * Integer.signum(u); pz += dz * Integer.signum(u); }
                else { px -= dz * Integer.signum(v); pz += dx * Integer.signum(v); }
                if (water[pz][px] == level) continue;
                int boundary = 63 + (int) (heights[pz][px] / metres);
                if (water[pz][px] != 0 || heights[pz][px] < 0 || boundary < level || boundary > level + 3) {
                    open = false; break;
                }
                for (int k = 0; k < 4; k++) {
                    int next = water[pz + DZ[k]][px + DX[k]];
                    if (next != 0 && next != level) open = false;
                }
                if (!open) break;
            }
            if (open && water[pz][px] == 0 && pz >= pad && pz < pad + fringe.length
                    && px >= pad && px < pad + fringe[0].length) fringe[pz - pad][px - pad] = level;
        }
    }

    /** A convex dry corner with one continuous L of original water. Do not
     * leave it as a one-cell post when the two rounded banks meet. Opposing
     * water instead identifies a thin divider, which is kept. */
    private static boolean corner(short[][] water, short[][] heights, int x, int z,
                                  int dx, int dz, short level, float metres) {
        int px = x + dx, pz = z + dz;
        if (heights[pz][px] < 0 || water[pz + dz][px + dx] != 0) return false;
        int boundary = 63 + (int) (heights[pz][px] / metres);
        if (boundary <= level || boundary > level + 3) return false;
        for (int sign = -1; sign <= 1; sign += 2) {
            int ax = -dz * sign, az = dx * sign;
            if (water[pz + az][px + ax] == level && water[z + az][x + ax] == level
                    && water[pz - az][px - ax] == 0) return true;
        }
        return false;
    }

    private static boolean safe(short[][] water, short[][] heights, int x, int z, int dx, int dz,
                                int level, float metres) {
        if (water[z][x] != 0 || heights[z][x] < 0) return false;
        int boundary = 63 + (int) (heights[z][x] / metres);
        // A flush dry mudflat is already graded and may separate adjacent
        // waters; erosion here is for elevated edges, not wetland expansion.
        if (boundary <= level || boundary > level + 3) return false;
        // Two advancing coves cannot meet across a low divider. Examine the
        // outward fan on the original raster; forbid other water tables nearby.
        for (int n = 1; n <= REACH; n++) {
            for (int t = -1; t <= 1; t++) {
                int next = water[z + dz * n + dx * t][x + dx * n - dz * t];
                if (next != 0) return false;
            }
        }
        for (int az = -REACH; az <= REACH; az++) for (int ax = -REACH; ax <= REACH; ax++) {
            int neighbour = water[z + az][x + ax];
            if (neighbour != 0 && neighbour != level) return false;
        }
        return true;
    }

    // Sample along the local tangent, with a globally continuous phase. Thus
    // an axis-aligned shore alternates between low points and rounded coves;
    // corners receive the union of both arcs rather than a square dilation.
    private static double setback(long seed, int x, int z, boolean alongX) {
        int cell = 16, gx = Math.floorDiv(x, cell), gz = Math.floorDiv(z, cell);
        double fx = smooth(Math.floorMod(x, cell) / (double) cell);
        double fz = smooth(Math.floorMod(z, cell) / (double) cell);
        long salt = seed ^ (alongX ? 0x35f3a892dadbL : 0x369acf28adb7L);
        double a = lerp(hash(salt, gx, gz), hash(salt, gx + 1, gz), fx);
        double b = lerp(hash(salt, gx, gz + 1), hash(salt, gx + 1, gz + 1), fx);
        double phase = (alongX ? x : z) * .42 + 5 * lerp(a, b, fz);
        return .65 + 3.35 * (.5 + .5 * Math.cos(phase));
    }
    private static double smooth(double x) { return x * x * (3 - 2 * x); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double hash(long seed, int x, int z) {
        long v = seed ^ (0x9E3779B97F4A7C15L * x) ^ (0xC2B2AE3D27D4EB4FL * z);
        v = (v ^ (v >>> 30)) * 0xBF58476D1CE4E5B9L;
        v = (v ^ (v >>> 27)) * 0x94D049BB133111EBL;
        return ((v ^ (v >>> 31)) >>> 11) * 0x1.0p-53;
    }

    // Require a locally connected sheet, not a small pool or a long one-cell
    // watercourse. Bound the flood search independent of tile size and reuse
    // its scratch space across all donors within this provider request.
    private static final class Support {
        final int[] seen = new int[SIDE * SIDE], queue = new int[SIDE * SIDE];
        int generation;
        boolean broad(short[][] water, int x, int z, short level) {
            if (++generation == 0) { Arrays.fill(seen, 0); generation = 1; }
            int centre = SUPPORT * SIDE + SUPPORT;
            int front = 0, end = 1, xmin = SUPPORT, xmax = SUPPORT, zmin = SUPPORT, zmax = SUPPORT;
            seen[centre] = generation;
            queue[0] = centre;
            while (front < end) {
                int next = queue[front++], rx = next % SIDE, rz = next / SIDE;
                xmin = Math.min(xmin, rx); xmax = Math.max(xmax, rx);
                zmin = Math.min(zmin, rz); zmax = Math.max(zmax, rz);
                int w = xmax - xmin + 1, h = zmax - zmin + 1;
                if (front >= 48 && Math.min(w, h) >= 6 && Math.max(w, h) >= 14) return true;
                for (int k = 0; k < 4; k++) {
                    int ax = rx + DX[k], az = rz + DZ[k];
                    if (ax < 0 || az < 0 || ax >= SIDE || az >= SIDE) continue;
                    int cell = az * SIDE + ax;
                    if (seen[cell] == generation || water[z - SUPPORT + az][x - SUPPORT + ax] != level) continue;
                    seen[cell] = generation; queue[end++] = cell;
                }
            }
            return false;
        }
    }
}
