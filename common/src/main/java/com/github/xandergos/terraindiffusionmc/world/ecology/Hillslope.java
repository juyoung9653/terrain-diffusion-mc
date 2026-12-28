package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.decorationSeed;

/** Physical gradients from the immutable terrain tile, before trees, snow or structures. */
public record Hillslope(float eastDrop, float southDrop) {
    static final Hillslope FLAT = new Hillslope(0, 0);

    static Hillslope at(short[][] heights, int x, int z, float metresPerBlock) {
        // Clip the secant at tile edges. A one-sided sample still recovers a planar slope
        // without asking the terrain pipeline to generate the next reference tile.
        int west = Math.max(0, x - 3), east = Math.min(heights[z].length - 1, x + 3);
        int north = Math.max(0, z - 3), south = Math.min(heights.length - 1, z + 3);
        return new Hillslope((heights[z][west] - heights[z][east]) / (Math.max(1, east - west) * metresPerBlock),
                (heights[north][x] - heights[south][x]) / (Math.max(1, south - north) * metresPerBlock));
    }

    /** Prevailing westerlies scour the west face and deposit snow beyond the crest. */
    public int snowLayers(Sample s, float retention, long seed, int x, int z, int scale, boolean canopy) {
        float cold = smooth(1, 8, -s.temperature());
        float roll = broadPatch(seed ^ 0x445249465453L, x, z, 6 + scale);
        float lane = broadPatch(seed ^ 0x57494E44L, x, 3 * z + x / 3, 15 + 3 * scale);
        float lee = Math.clamp(2.2f * eastDrop, -1, 1);
        float mass = 1.25f + 2.4f * (roll - .5f) + 2 * lane + 2.2f * lee + 2 * retention;
        mass *= (1 - smooth(.50f, 1.25f, s.slope())) * (canopy ? .45f : 1);
        return 1 + Math.clamp(Math.round(mass * cold), 0, 6);
    }

    static int soilDepth(Sample s, float hardness, float patch) {
        float frost = smooth(0, 9, -s.temperature());
        float growth = smooth(.25f, 1.4f, s.moisture()) * (1 - .7f * frost);
        float supply = 2.1f + 1.65f * growth + 1.5f * patch - .8f * hardness;
        float erosion = smooth(.12f, 1.30f, s.slope());
        return Math.clamp(Math.round(supply * (1 - erosion) - hardness * erosion), 0, 5);
    }

    /** A jittered boulder, its angular shoulder and a smaller downslope fragment.
     * Each column reconstructs its own part of the shape, including across chunk boundaries. */
    int debrisHeight(Sample s, long seed, int x, int z, boolean erratic) {
        return debris(s, seed, x, z, erratic, -1).height();
    }

    record Boulder(int height, int centreX, int centreZ) {
        static final Boulder NONE = new Boulder(0, 0, 0);
    }

    /** The previous profile uses a negative sorting value and retains its original distribution. */
    Boulder debris(Sample s, long seed, int x, int z, boolean erratic, float sorting) {
        boolean traced = sorting >= 0;
        if (!erratic && ((!traced && s.slope() < .17f) || s.slope() > 1.4f)) return Boulder.NONE;
        // New erratics use a power-of-two grid with room inside each cell for the
        // entire stone. All parts can follow a common path on the immutable tile.
        int span = erratic ? (traced ? 32 : 23) : 13;
        long bits = decorationSeed(seed, Math.floorDiv(x, span), Math.floorDiv(z, span), 0x54414C5553L);
        float rate = erratic ? .27f : .53f * smooth(.17f, .56f, s.slope()) * (1 - .6f * s.treeCover());
        if (traced) rate = erratic ? .55f : (.15f + .57f * sorting) * (1 - .6f * s.treeCover());
        if ((bits >>> 40) * 0x1.0p-24f >= rate) return Boulder.NONE;
        int dx = Math.floorMod(x, span) - 4 - (int) ((bits & 255) % (span - 8));
        int dz = Math.floorMod(z, span) - 4 - (int) (((bits >>> 8) & 255) % (span - 8));
        if (Math.abs(dx) > 4 || Math.abs(dz) > 4) return Boulder.NONE;
        float size = ((bits >>> 16) & 255) / 255f;
        float radius = erratic ? 1.65f + size : .8f + .95f * size;
        if (traced && !erratic) radius = .72f + .88f * size + 1.20f * sorting;
        float skew = ((bits >>> 24) & 255) / 425f - .30f;
        float cross = dz + dx * skew;
        float shape = radius * radius - dx * dx - 1.22f * cross * cross;
        if (shape > 0) {
            float facet = ((bits >>> 32) & 1) == 1 ? dx : -dz;
            int height = Math.clamp(Math.round((float) Math.sqrt(shape) + .26f * facet + (erratic ? .6f : 0)), 1, 4);
            return new Boulder(height, x - dx, z - dz);
        }
        if (erratic) return Boulder.NONE;
        float run = Math.max(Math.abs(eastDrop), Math.abs(southDrop));
        if (run < .09f) return Boulder.NONE;
        float rx = dx - 3 * eastDrop / run, rz = dz - 3 * southDrop / run;
        return rx * rx + rz * rz < .8f ? new Boulder(1, x - dx, z - dz) : Boulder.NONE;
    }
}
