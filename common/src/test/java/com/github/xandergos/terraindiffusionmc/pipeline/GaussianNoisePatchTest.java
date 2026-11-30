package com.github.xandergos.terraindiffusionmc.pipeline;

import java.security.MessageDigest;
import java.util.HexFormat;

public final class GaussianNoisePatchTest {
    public static void main(String[] args) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (long seed : new long[]{0L, -1635832351298970580L}) {
            for (int tile : new int[]{64, 256}) {
                int[][] windows = {{0, 0, tile, tile, 1}, {-tile, tile, tile, tile, 5},
                        {-tile/2, -tile/2, tile, tile, 6}, {tile-2, -tile-3, 7, 10, 4},
                        {-2*tile+7, tile+5, 11, 13, 2}};
                for (int[] window : windows) {
                    float[] flat = GaussianNoisePatch.generateFlat(seed, window[0], window[1],
                            window[2], window[3], window[4], tile, tile);
                    float[][][] rows = GaussianNoisePatch.generate(seed, window[0], window[1],
                            window[2], window[3], window[4], tile, tile);
                    int offset = 0;
                    for (float[][] channel : rows) for (float[] row : channel) for (float sample : row) {
                        int bits = Float.floatToRawIntBits(flat[offset++]);
                        if (bits != Float.floatToRawIntBits(sample)) throw new AssertionError("channel/row order changed");
                        for (int shift = 0; shift < 32; shift += 8) digest.update((byte)(bits >>> shift));
                    }
                    if (offset != flat.length) throw new AssertionError("patch shape changed");
                }
            }
        }
        // Digest of the same 1,673,432 floats emitted by the original non-flat implementation.
        String expected = "ebaed5830b24e74f71c64e64d9534d9acdd656241b70c695a76fec340963ac65";
        if (!HexFormat.of().formatHex(digest.digest()).equals(expected)) throw new AssertionError("seeded noise changed");
        System.out.println("GaussianNoisePatchTest: PASS");
    }
}
