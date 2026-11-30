package com.github.xandergos.terraindiffusionmc.pipeline;

/**
 * Deterministic tile-seeded Gaussian noise matching Python world_pipeline.gaussian_noise_patch.
 * Uses portable_rng (PCG64 + Marsaglia polar) and _tile_seed; same algorithm as Python.
 */
public final class GaussianNoisePatch {

    private static final int DEFAULT_TILE_H = 256;
    private static final int DEFAULT_TILE_W = 256;

    /**
     * Returns a (channels, h, w) patch of standard-normal noise.
     *
     * @param baseSeed  world seed (64-bit, matches Python WorldPipeline.seed)
     * @param y0        top pixel row (can be negative)
     * @param x0        left pixel column (can be negative)
     * @param h         output height in pixels
     * @param w         output width in pixels
     * @param channels  number of channels
     * @param tileH     tile height for seeding
     * @param tileW     tile width for seeding
     * @return float array [channels][h][w] with Gaussian values
     */
    public static float[][][] generate(long baseSeed, int y0, int x0, int h, int w,
                                       int channels, int tileH, int tileW) {
        float[][][] out = new float[channels][h][w];
        float[] flat = generateFlat(baseSeed, y0, x0, h, w, channels, tileH, tileW);
        for (int c = 0; c < channels; c++)
            for (int row = 0; row < h; row++)
                System.arraycopy(flat, (c * h + row) * w, out[c][row], 0, w);
        return out;
    }

    /** Channel-major model input with exactly the same seeded stream for each intersecting tile. */
    public static float[] generateFlat(long baseSeed, int y0, int x0, int h, int w,
                                       int channels, int tileH, int tileW) {
        if (tileH <= 0 || tileW <= 0 || h < 0 || w < 0 || channels < 0)
            throw new IllegalArgumentException("Invalid Gaussian patch or tile dimensions");
        float[] out = new float[Math.multiplyExact(channels, Math.multiplyExact(h, w))];
        if (out.length == 0) return out;
        int firstY = Math.floorDiv(y0, tileH), firstX = Math.floorDiv(x0, tileW);
        if (h == tileH && w == tileW && Math.floorMod(y0, tileH) == 0 && Math.floorMod(x0, tileW) == 0) {
            PortableRng.fillStandardNormal(PortableRng.tileSeed(baseSeed, firstY, firstX), out, 0, out.length);
            return out;
        }
        int tileArea = Math.multiplyExact(tileH, tileW);
        float[] tile = new float[Math.multiplyExact(channels, tileArea)];
        long endY = (long)y0 + h, endX = (long)x0 + w;
        for (long ty = firstY; ty * tileH < endY; ty++) {
            long tileY = ty * tileH, top = Math.max(y0, tileY), bottom = Math.min(endY, tileY + tileH);
            for (long tx = firstX; tx * tileW < endX; tx++) {
                long tileX = tx * tileW, left = Math.max(x0, tileX), right = Math.min(endX, tileX + tileW);
                long seed = PortableRng.tileSeed(baseSeed, Math.toIntExact(ty), Math.toIntExact(tx));
                PortableRng.fillStandardNormal(seed, tile, 0, tile.length);
                for (int c = 0; c < channels; c++) {
                    for (long y = top; y < bottom; y++) {
                        int src = c * tileArea + (int)(y - tileY) * tileW + (int)(left - tileX);
                        int dst = (c * h + (int)(y - y0)) * w + (int)(left - x0);
                        System.arraycopy(tile, src, out, dst, (int)(right - left));
                    }
                }
            }
        }
        return out;
    }

    public static float[][][] generate(long baseSeed, int y0, int x0, int h, int w, int channels) {
        return generate(baseSeed, y0, x0, h, w, channels, DEFAULT_TILE_H, DEFAULT_TILE_W);
    }

    /** Generate with tile size matching the requested region (per-tile in pipeline). */
    public static float[][][] generateTileSeeded(long baseSeed, int y0, int x0, int h, int w, int channels) {
        return generate(baseSeed, y0, x0, h, w, channels, h, w);
    }
}
