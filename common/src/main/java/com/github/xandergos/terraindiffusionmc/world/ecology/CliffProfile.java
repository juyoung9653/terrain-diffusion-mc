package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

/** Local relief on the unmodified terrain, independent of chunk decoration order.
 * Grades use metres per horizontal metre. The source position is relative to this column. */
public record CliffProfile(float fall, float rise, float step, int sourceX, int sourceZ, int sourceY,
                           float shoulder, float runout) {
    public CliffProfile(float fall, float rise, float step, int sourceX, int sourceZ, int sourceY,
                        float shoulder) {
        this(fall, rise, step, sourceX, sourceZ, sourceY, shoulder, 0);
    }

    public CliffProfile(float fall, float rise, float step, int sourceX, int sourceZ, int sourceY) {
        this(fall, rise, step, sourceX, sourceZ, sourceY, fall);
    }

    static final CliffProfile FLAT = new CliffProfile(0, 0, 0, 0, 0, 0);
    private static final float WALL_GRADE = .95f;

    static CliffProfile at(short[][] heights, int x, int z, float metresPerBlock, int scale) {
        return at(heights, x, z, metresPerBlock, scale, false);
    }

    static CliffProfile at(short[][] heights, int x, int z, float metresPerBlock, int scale, boolean traced) {
        int centre = heights[z][x];
        float fall = 0, rise = 0, step = 0, shoulder = 0;
        int sx = 0, sz = 0, sy = 0;
        int span = Math.min(12, 4 + 2 * scale);
        // At reference tile boundaries use available samples only. Never request
        // another terrain tile or read a neighbour's mutable landscape decorations.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dz == 0) continue;
            int length = span;
            if (dx != 0) length = Math.min(length, dx < 0 ? x : heights[z].length - 1 - x);
            if (dz != 0) length = Math.min(length, dz < 0 ? z : heights.length - 1 - z);
            if (length == 0) continue;
            float run = metresPerBlock * (dz == 0 || dx == 0 ? 1 : 1.414214f);
            step = Math.max(step, (centre - heights[z + dz][x + dx]) / run);
            int half = Math.max(1, length / 2);
            shoulder = Math.max(shoulder, (centre - heights[z + dz * half][x + dx * half]) / (half * run));
            int end = heights[z + dz * length][x + dx * length];
            float grade = (end - centre) / (length * run);
            fall = Math.max(fall, -grade);
            // A missing downslope sample is not a flat apron at a tile boundary.
            if (length >= 3 && grade > rise && x - dx >= 0 && x - dx < heights[z].length
                    && z - dz >= 0 && z - dz < heights.length) {
                rise = grade;
                sx = dx * length;
                sz = dz * length;
                sy = 62 + (int) Math.floor(end / metresPerBlock);
            }
        }
        // Trace the selected ray back to the first rock step only on possible aprons.
        // A fixed end-to-end span alone cannot distinguish the foot from the fringe.
        float runout = 0;
        if (traced && rise > .76f && rise - fall > .36f && fall < .72f && step < .88f) {
            int dx = Integer.signum(sx), dz = Integer.signum(sz);
            float run = metresPerBlock * (dz == 0 || dx == 0 ? 1 : 1.414214f);
            int previous = centre;
            int length = Math.max(Math.abs(sx), Math.abs(sz));
            for (int i = 1; i <= length; i++) {
                int next = heights[z + i * dz][x + i * dx];
                if (next - previous >= .76f * run) break;
                runout = Math.min(1f, i * (run / metresPerBlock) / span);
                previous = next;
            }
        }
        return new CliffProfile(fall, rise, step, sx, sz, sy, shoulder, runout);
    }

    boolean exposed(float slope, float hardness, float patch) {
        // High local drops expose the face even where twin slopes cancel at a narrow crest.
        float grade = Math.max(slope, Math.max(.88f * fall, .77f * step));
        float threshold = .93f - .39f * hardness + .20f * (patch - .5f);
        return grade >= threshold;
    }

    /** Opposing halves of a folded bed both support its soil mantle. A single exposed
     * lamina still determines the visible stone, but cannot strip a whole contour. */
    static float bedStrength(long seed, int x, int z, float elevation) {
        float layer = RealisticTerrain.layerCoordinate(seed, x, z, elevation);
        return .5f * (RealisticTerrain.hardness(seed, x, z, layer)
                + RealisticTerrain.hardness(seed, x, z, layer + .5f));
    }

    /** Independent dry land. A steep wall or a sharp step sheds its soil. On gentler
     * slopes, sustained downslope grade drives removal while concave feet collect fines.
     * Positive depth keeps soil on a covered bench even when a thin layer rounds to zero. */
    int weatheredDepth(float slope, float temperature, float moisture, float strength,
                       float patch, int soilDepth) {
        if (slope >= WALL_GRADE || step >= 1.20f || fall >= 1.10f) return 0;
        float weathering = Math.clamp((moisture - .25f) / 1.15f, 0, 1)
                * (.3f + .7f * Math.clamp((temperature + 8) / 20, 0, 1));
        float convexity = Math.clamp(fall - rise, -.3f, .3f);
        float threshold = .615f + .12f * weathering + .14f * (.5f - strength) + .26f * (patch - .5f);
        // A level bench above a distant drop still retains soil. A local step can cut it back.
        float breakover = Math.max(slope + .30f, .8f * step);
        float sustained = .4f * shoulder + .6f * fall + .25f * convexity;
        if (Math.min(breakover, sustained) >= threshold) return 0;
        return Math.max(1, soilDepth);
    }

    /** A proposed alpine stone cap may retain a thin mineral soil where thaw and water
     * permit it. Never used to cover existing exposed bedrock or a glacial cap. */
    static boolean retainsSoil(int biome, float slope, float temperature, float moisture, float patch) {
        if (biome == 19 || slope >= WALL_GRADE) return false;
        float thaw = Math.clamp((temperature + 10) / 6, 0, 1);
        float wet = Math.clamp((moisture - .55f) / .70f, 0, 1);
        return 1 - patch < thaw * wet;
    }

    boolean talus(float patch) {
        // Shed material only below a steep source where the grade eases appreciably.
        // A uniform plane or the cliff wall itself should never collect a scree fan.
        return rise > .76f + .34f * patch && rise - fall > .36f + .18f * patch
                && fall < .72f && step < .88f;
    }
}
