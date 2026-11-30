package com.github.xandergos.terraindiffusionmc.pipeline;

public final class RegionalElevationTest {
    public static void main(String[] args) {
        long seed = -1635832351298970580L;
        for (int scale = 1; scale <= 6; scale++) {
            float resolution = 16f / scale;
            float[] mountains = field(1650, resolution, -61, -94, 64, 41);
            float[] defaultGround = ElevationDetail.interior(mountains, 66, 43, -61, -94, resolution, 16, seed);
            float[] installed = ElevationDetail.interior(mountains, 66, 43, -61, -94, resolution, 16);
            if (scale == 1) {
                for (int z = 0; z < 64; z++) System.arraycopy(mountains, (z + 1) * 43 + 1, installed, z * 41, 41);
            }
            require(java.util.Arrays.equals(defaultGround, installed), "installed elevation differs at scale " + scale);
            require(java.util.Arrays.equals(defaultGround, ElevationDetail.interior(mountains, 66, 43, -61, -94,
                    resolution, 16, seed, false, true)), "ocean-only option changed land at scale " + scale);
            float[] whole = ElevationDetail.interior(mountains, 66, 43, -61, -94, resolution, 16, seed, true, false);
            require(java.util.Arrays.equals(whole, ElevationDetail.interior(mountains, 66, 43, -61, -94,
                    resolution, 16, seed, true, true)), "bathymetry option changed experimental mountain detail");
            float[] crop = ElevationDetail.interior(field(1650, resolution, -52, -87, 26, 22),
                    28, 24, -52, -87, resolution, 16, seed, true, false);
            float[] other = ElevationDetail.interior(mountains, 66, 43, -61, -94, resolution, 16,
                    seed ^ (1L << 45), true, false);
            int differences = 0;
            for (int z = 0; z < 26; z++) for (int x = 0; x < 22; x++) {
                int i = (z + 9) * 41 + x + 7;
                require(whole[i] == crop[z * 22 + x], "tile seam at scale " + scale);
                if (whole[i] != other[i]) differences++;
            }
            require(differences > 400, "mountain detail ignored seed");
            float[] floor = new float[258 * 258];
            java.util.Arrays.fill(floor, -4700);
            for (float value : ElevationDetail.interior(floor, 258, 258, -26, -37, resolution, 16, seed))
                require(value == -4700, "default deep floor differs from the model");
            float lo = 0, hi = 0;
            for (int offset = -1024; offset <= 1024; offset += 256) {
                float[] samples = ElevationDetail.interior(floor, 258, 258, offset * scale, -456 * scale,
                        resolution, 16, seed, false, true);
                for (float value : samples) {
                    lo = Math.min(lo, value + 4700); hi = Math.max(hi, value + 4700);
                    require(value >= -4895 && value <= -4270, "unbounded ocean relief");
                }
            }
            require(lo < -135 && hi > 375, "no trough/ridge across deep transect");
            java.util.Arrays.fill(floor, -1200);
            for (float v : ElevationDetail.interior(floor, 258, 258, -26, -37, resolution, 16, seed, false, true))
                require(v == -1200, "continental shelf mismatch");
        }
        System.out.println("PASS installed terrain at six scales, regional seed/crop, ocean-only and shallow controls");
    }

    private static float[] field(float base, float m, int z0, int x0, int h, int w) {
        float[] field = new float[(h + 2) * (w + 2)];
        for (int z = 0; z < h + 2; z++) for (int x = 0; x < w + 2; x++)
            field[z * (w + 2) + x] = base + m * (.86f * (x0 + x + 72) + .42f * (z0 + z + 28));
        return field;
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
