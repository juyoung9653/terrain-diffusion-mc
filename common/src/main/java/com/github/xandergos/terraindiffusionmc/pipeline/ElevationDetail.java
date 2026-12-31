package com.github.xandergos.terraindiffusionmc.pipeline;

/** Absolute-coordinate relief for the density floor and its matching water/biome sampler. */
final class ElevationDetail {
    private static final boolean REGIONAL_RELIEF = Boolean.getBoolean("td.worldgen.experimentalRegionalRelief");
    private static final boolean DEEP_OCEAN_RELIEF = Boolean.getBoolean("td.worldgen.experimentalOceanRelief");
    private static final FastNoiseLite COARSE = noise(99999, 1f / 24f, 3, 2f, .5f);
    private static final FastNoiseLite FINE = noise(88888, 1f / 6f, 2, 2f, .6f);
    private static final int[] SOBEL_X = {-1, 0, 1, -2, 0, 2, -1, 0, 1};
    private static final int[] SOBEL_Z = {-1, -2, -1, 0, 0, 0, 1, 2, 1};

    private ElevationDetail() { }

    // Only the two fixed noise fields are position-only. A window's elevation, Sobel
    // gradient and final detail remain window-specific, including their rounding.
    // Keep at most 512 pairs of 64x64 float planes (16 MiB) per gameplay provider.
    static final class NoiseTiles {
        private static final int SIDE = 64, LIMIT = 512;
        private static final ThreadLocal<NoiseTiles> ACTIVE = new ThreadLocal<>();
        private final java.util.LinkedHashMap<Long, float[]> tiles =
                new java.util.LinkedHashMap<>(64, .75f, true);

        <T> T run(java.util.function.Supplier<T> action) {
            NoiseTiles previous = ACTIVE.get();
            ACTIVE.set(this);
            try { return action.get(); }
            finally {
                if (previous == null) ACTIVE.remove();
                else ACTIVE.set(previous);
            }
        }

        synchronized void clear() { tiles.clear(); }

        private float[] tile(int x0, int z0) {
            long key = ((long) x0 << 32) | (z0 & 0xffff_ffffL);
            synchronized (this) {
                float[] hit = tiles.get(key);
                if (hit != null) return hit;
            }
            // Do not serialize the two workers during noise evaluation. The first
            // immutable result can be used by either one if cold reads coincide.
            float[] next = new float[2 * SIDE * SIDE];
            for (int z = 0, k = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
                next[k++] = COARSE.GetNoise(x0 + x, z0 + z);
                next[k++] = FINE.GetNoise(x0 + x, z0 + z);
            }
            synchronized (this) {
                float[] prior = tiles.putIfAbsent(key, next);
                if (prior != null) return prior;
                if (tiles.size() > LIMIT) tiles.pollFirstEntry();
                return next;
            }
        }
    }

    static float[] apply(float[] smooth, float[] padded, int i0, int j0, int height, int width,
                         float metresPerBlock, float nativeResolution) {
        return apply(smooth, padded, i0, j0, height, width, metresPerBlock, nativeResolution, null, false, false);
    }

    static float[] apply(float[] smooth, float[] padded, int i0, int j0, int height, int width,
                         float metresPerBlock, float nativeResolution, long worldSeed) {
        if (!atNativeResolution() && metresPerBlock >= nativeResolution) {
            if ((smooth != null && smooth.length != height * width) || padded.length != (height + 2) * (width + 2))
                throw new IllegalArgumentException("Elevation detail dimensions differ");
            if (smooth != null) return smooth;
            float[] interior = new float[height * width];
            for (int z = 0; z < height; z++)
                System.arraycopy(padded, (z + 1) * (width + 2) + 1, interior, z * width, width);
            return interior;
        }
        return apply(smooth, padded, i0, j0, height, width, metresPerBlock, nativeResolution,
                atNativeResolution() ? new Region(worldSeed) : null, REGIONAL_RELIEF, DEEP_OCEAN_RELIEF);
    }

    static boolean atNativeResolution() {
        return REGIONAL_RELIEF || DEEP_OCEAN_RELIEF;
    }

    private static float[] apply(float[] smooth, float[] padded, int i0, int j0, int height, int width,
                                 float metresPerBlock, float nativeResolution, Region region,
                                 boolean regionalRelief, boolean deepOceanRelief) {
        if ((smooth != null && smooth.length != height * width) || padded.length != (height + 2) * (width + 2))
            throw new IllegalArgumentException("Elevation detail dimensions differ");
        float[] result = new float[height * width];
        boolean upsampled = region == null || metresPerBlock < nativeResolution;
        float scaleRatio = metresPerBlock / nativeResolution;
        float norm = 40f * metresPerBlock / nativeResolution;
        float coarse = 100f * metresPerBlock / nativeResolution;
        float fine = 70f * metresPerBlock / nativeResolution;
        // A band keeps map lookups out of the inner loop and acquires a tile
        // lazily, avoiding work for fully submerged or otherwise skipped patches.
        NoiseTiles tiles = upsampled && !regionalRelief && !deepOceanRelief ? NoiseTiles.ACTIVE.get() : null;
        final int side = NoiseTiles.SIDE, mask = side - 1;
        final int firstX = j0 & ~mask;
        float[][] band = tiles == null ? null : new float[((j0 - firstX + width - 1) / side) + 1][];
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            if (band != null && x == 0 && ((i0 + z) & mask) == 0) java.util.Arrays.fill(band, null);
            int at = z * width + x;
            int center = (z + 1) * (width + 2) + x + 1;
            float ground = smooth == null ? padded[center] : smooth[at];
            result[at] = ground;
            if (ground < 0 && (!deepOceanRelief || ground >= -1800f)) continue;
            if (!upsampled && ground >= 0 && (!regionalRelief || ground <= 820f)) continue;
            float gradient = gradient(padded, width + 2, center);
            int worldX = j0 + x, worldZ = i0 + z;
            if (ground < 0) {
                // A low-frequency ridge on the deep floor fades out before the continental shelf.
                float deep = ease((-ground - 1800f) / 1800f);
                float shelfSlope = 1f - ease((gradient / metresPerBlock - .35f) / 1.25f);
                float plate = region.province.GetNoise(worldX * scaleRatio, worldZ * scaleRatio);
                float ridge = ease(1f - Math.abs(plate) / .24f);
                float trench = ease(1f - Math.abs(plate - .32f) / .16f);
                result[at] += (430f * ridge - 195f * trench) * deep * shelfSlope;
                continue;
            }
            float slope = Math.min(1f, gradient / norm);
            slope = slope * slope * (float) Math.sqrt(slope);
            if (band != null) {
                int column = (worldX - firstX) / side;
                float[] values = band[column];
                if (values == null)
                    band[column] = values = tiles.tile(worldX & ~mask, worldZ & ~mask);
                int k = 2 * ((worldZ & mask) * side + (worldX & mask));
                result[at] = ground + values[k] * coarse * slope + values[k + 1] * fine * slope;
            } else if (upsampled) {
                FastNoiseLite coarseNoise = regionalRelief ? region.coarse : COARSE;
                FastNoiseLite fineNoise = regionalRelief ? region.fine : FINE;
                result[at] = ground + coarseNoise.GetNoise(worldX, worldZ) * coarse * slope
                        + fineNoise.GetNoise(worldX, worldZ) * fine * slope;
            }
            if (regionalRelief && ground > 820f && gradient > .18f * metresPerBlock) {
                float mountain = ease((ground - 820f) / 760f) * ease((gradient / metresPerBlock - .18f) / .95f);
                float nx = worldX * scaleRatio, nz = worldZ * scaleRatio;
                float style = ease(.5f + 1.4f * region.province.GetNoise(nx, nz));
                float folded = 2f * Math.abs(region.rock.GetNoise(nx, nz)) - .62f;
                result[at] += (2f * style - 1f) * folded * mountain * 3.5f * metresPerBlock;
            }
        }
        return result;
    }

    /** Adds detail to the interior of a padded absolute-coordinate field. */
    static float[] interior(float[] padded, int paddedHeight, int paddedWidth, int i0, int j0,
                            float metresPerBlock, float nativeResolution) {
        if (paddedHeight < 3 || paddedWidth < 3 || padded.length != paddedHeight * paddedWidth)
            throw new IllegalArgumentException("Invalid padded elevation field");
        int height = paddedHeight - 2, width = paddedWidth - 2;
        return apply(null, padded, i0 + 1, j0 + 1, height, width, metresPerBlock, nativeResolution);
    }

    static float[] interior(float[] padded, int paddedHeight, int paddedWidth, int i0, int j0,
                            float metresPerBlock, float nativeResolution, long worldSeed) {
        return apply(null, padded, i0 + 1, j0 + 1, paddedHeight - 2, paddedWidth - 2,
                metresPerBlock, nativeResolution, worldSeed);
    }

    static float[] interior(float[] padded, int paddedHeight, int paddedWidth, int i0, int j0,
                            float metresPerBlock, float nativeResolution, long worldSeed,
                            boolean regionalRelief, boolean deepOceanRelief) {
        return apply(null, padded, i0 + 1, j0 + 1, paddedHeight - 2, paddedWidth - 2,
                metresPerBlock, nativeResolution, new Region(worldSeed), regionalRelief, deepOceanRelief);
    }

    private static float ease(float value) {
        float t = Math.clamp(value, 0f, 1f);
        return t * t * (3 - 2 * t);
    }

    private static final class Region {
        final FastNoiseLite province, rock, coarse, fine;

        Region(long seed) {
            province = noise(noiseSeed(seed ^ 0xB585E6471BA1L), 1f / 230f, 2, 2f, .4f);
            rock = noise(noiseSeed(seed ^ 0x6176BD639B21L), 1f / 17f, 2, 2f, .45f);
            coarse = noise(noiseSeed(seed ^ 99999L), 1f / 24f, 3, 2f, .5f);
            fine = noise(noiseSeed(seed ^ 88888L), 1f / 6f, 2, 2f, .6f);
        }

        private static int noiseSeed(long value) {
            value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
            value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
            return (int) (value ^ (value >>> 32));
        }
    }

    private static FastNoiseLite noise(int seed, float frequency, int octaves, float lacunarity, float gain) {
        FastNoiseLite value = new FastNoiseLite(seed);
        value.SetNoiseType(FastNoiseLite.NoiseType.Perlin);
        value.SetFrequency(frequency);
        value.SetFractalType(FastNoiseLite.FractalType.FBm);
        value.SetFractalOctaves(octaves);
        value.SetFractalLacunarity(lacunarity);
        value.SetFractalGain(gain);
        return value;
    }

    private static float gradient(float[] padded, int stride, int center) {
        float dx = 0, dz = 0;
        for (int k = 0; k < 9; k++) {
            float value = padded[center + (k / 3 - 1) * stride + k % 3 - 1];
            dx += value * SOBEL_X[k]; dz += value * SOBEL_Z[k];
        }
        dx /= 8f; dz /= 8f;
        return (float) Math.sqrt(dx * dx + dz * dz);
    }
}
