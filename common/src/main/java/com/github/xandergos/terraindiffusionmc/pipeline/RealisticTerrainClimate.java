package com.github.xandergos.terraindiffusionmc.pipeline;

import static com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.*;

/** Regional priors in coarse model cells, one cell per 256 native pixels. */
final class RealisticTerrainClimate {
    private RealisticTerrainClimate() {}

    /** Signed convergence and the strength of the mountain belt at this contact. */
    record Plate(float crust, float convergence, float belt) {
        float relief(float meters) {
            // Start from the full WorldClim/ETOPO quantile. Reducing the input
            // noise here erases most of its mountainous tail before inference.
            if (meters < -250) {
                float spreading = smooth(.025f, .40f, -convergence);
                return meters + smooth(250, 2300, -meters) * (460 * spreading - 440 * belt);
            }
            float land = smooth(80, 750, meters);
            float shoulder = .72f + .28f * smooth(450, 1400, meters);
            return meters + 1050 * belt * land * shoulder * (1 - smooth(3900, 6600, meters));
        }
    }

    /**
     * The covariance of velocity with position gives a local strain tensor.
     * Compression along the dominant axis marks long, warped collision fronts.
     * Its trace discounts shear and divergence. Compact weights allow a broad
     * hinterland and smoothly blend triple junctions without picking a winner.
     */
    static Plate plate(long seed, int x, int z) {
        double u = (x + 6.5 * noise(seed ^ 81, x, z, 19)) / 37;
        double v = (z + 6.5 * noise(seed ^ 82, x, z, 19)) / 37;
        int cx = (int) Math.floor(u), cz = (int) Math.floor(v);
        float sum = 0, px = 0, pz = 0, vx = 0, vz = 0, crust = 0;
        float xx = 0, xz = 0, zz = 0;
        for (int j = cz - 2; j <= cz + 2; j++) for (int i = cx - 2; i <= cx + 2; i++) {
            float dx = (float) (i + .5 - u) + .28f * random(seed ^ 911, i, j);
            float dz = (float) (j + .5 - v) + .28f * random(seed ^ 912, i, j);
            float weight = 1 - (dx * dx + dz * dz) / 1.56f;
            if (weight <= 0) continue;
            weight *= weight;
            weight *= weight;
            float speedX = random(seed ^ 913, i, j), speedZ = random(seed ^ 914, i, j);
            sum += weight;
            px += weight * dx;
            pz += weight * dz;
            vx += weight * speedX;
            vz += weight * speedZ;
            xx += weight * dx * speedX;
            xz += weight * (dx * speedZ + dz * speedX);
            zz += weight * dz * speedZ;
            crust += weight * random(seed ^ 915, i, j);
        }
        xx = (px * vx / sum - xx) / sum;
        zz = (pz * vz / sum - zz) / sum;
        xz = ((px * vz + pz * vx) / sum - xz) / sum;
        float trace = xx + zz;
        float principal = .5f * (trace + (float) Math.sqrt((xx - zz) * (xx - zz) + xz * xz));
        float compression = Math.max(0, .60f * trace + .40f * principal);
        float strength = compression * compression / (compression * compression + .19f * .19f);
        float continent = crust / sum;
        return new Plate(continent, trace, strength * (.90f + .10f * continent));
    }

    /** Apply to unweighted, denormalized coarse output after converting channel
     * 1 to the actual fifth percentile. Both heights use signed square roots.
     * Broad uplift spares valley floors, so it increases local relief as well
     * as absolute height. Only the added elevation needs a lapse correction. */
    static void uplift(long seed, int x, int z, float[] coarse, int k, int plane) {
        float root = coarse[k];
        float low = Math.min(root, coarse[plane + k]);
        coarse[plane + k] = low;
        if (root <= 0 || low <= 0) return;
        float mean = root * root, floor = low * low;
        float inland = smooth(130, 740, mean) * smooth(8, 150, floor);
        float range = smooth(160, 800, mean - floor);
        float taper = 1 - smooth(3900, 6400, mean);
        if (inland == 0 || taper == 0) return;
        float belt = plate(seed, x, z).belt;
        float wet = smooth(160, 550, coarse[4 * plane + k]);
        float foothills = wet + (1 - wet) * range;
        float lift = inland * taper * (range * 95 + belt * (170 * foothills + 180 * range));
        if (lift <= 0) return;
        coarse[k] = (float) Math.sqrt(mean + lift);
        coarse[plane + k] = (float) Math.sqrt(floor + lift * (.22f - .12f * range));
        coarse[2 * plane + k] -= .0048f * lift;
    }

    /** Fetch and relief are computed from the same physical prior as the model,
     * including six upwind cells even along the left edge of a conditioning tile. */
    static final int FETCH = 6;

    static void condition(long seed, int x, int z, float[] elevation, int index, float[][] fields, int k) {
        float local = Math.max(0, elevation[index]);
        float crest = 0, maritime = 0;
        for (int s = 1; s <= FETCH; s++) {
            float upwind = elevation[index - s], weight = (FETCH + 1 - s) / (float) FETCH;
            crest = Math.max(crest, (upwind - local) * weight);
            maritime += weight * (1 - smooth(-200, 60, upwind)) / 3.5f;
        }
        float ascent = local - Math.max(0, elevation[index - 2]);
        float windward = smooth(0, 1350, ascent), lee = smooth(120, 1600, crest);
        float latitude = (float) Math.sin((z + 9 * noise(seed ^ 87, x, z, 26)) * .033
                + 3.14 * random(seed ^ 88, 0, 0));
        float polar = latitude * latitude;
        float target = 28 - 29 * polar;
        fields[0][k] = elevation[index];
        fields[1][k] += .20f * (target - fields[1][k]) + maritime * (polar - .45f) * 4;
        fields[2][k] += 95 * (.42f - maritime) + 68 * polar;
        fields[3][k] = Math.clamp(fields[3][k] * (.9f + .30f * maritime + .50f * windward - .51f * lee),
                0f, 6500f);
        fields[4][k] *= 1.08f + .11f * lee - .22f * maritime;
    }
}
