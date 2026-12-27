package com.github.xandergos.terraindiffusionmc.pipeline;

import static com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.smooth;

/**
 * Express the model's existing drainage divides relative to the local valley
 * datum. The coarse model predicts mean and fifth-percentile heights. Their
 * separation distinguishes a dissected massif from a high, nearly level plain.
 * A positive cubic B-spline keeps the datum smooth across coarse cell boundaries
 * without the overshoot of a cubic interpolant. No additional model windows.
 */
final class MountainRelief {
    private MountainRelief() {}

    static void shape(float[] bed, int x0, int z0, int width, int height,
                      float[] raw, int cx0, int cz0, int cols, int rows, int stride) {
        int plane = cols * rows;
        if (raw.length != 7 * plane || bed.length != width * height || stride <= 0)
            throw new IllegalArgumentException("Invalid mountain grid");
        var xs = new Axis(x0, width, cx0, cols, stride);
        var zs = new Axis(z0, height, cz0, rows, stride);
        float[] mean = new float[plane], relief = new float[plane];
        for (int k = 0; k < plane; k++) {
            float weight = raw[6 * plane + k];
            if (weight <= 1e-6f) continue;
            float a = Math.max(0, raw[k] / weight), b = Math.max(0, raw[plane + k] / weight);
            mean[k] = a * a;
            relief[k] = Math.max(0, mean[k] - b * b);
        }
        float[] m = new float[cols], r = new float[cols];
        for (int z = 0; z < height; z++) {
            for (int c = 0; c < cols; c++) {
                m[c] = zs.at(mean, z, c, cols);
                r[c] = zs.at(relief, z, c, cols);
            }
            for (int x = 0, k = z * width; x < width; x++, k++) {
                float h = bed[k];
                if (h > 30) bed[k] = height(h, xs.at(m, x, 0, 1), xs.at(r, x, 0, 1));
            }
        }
    }

    /** Continuous, increasing transfer at a fixed regional datum, in metres.
     * The forcing fades at both ends: no mountain filter in fertile plains,
     * little further amplification on already extreme walls. The valley
     * reference blends the regional low surface with base level, so that a
     * broad, slowly sloping valley remains below its tributary spurs.
     */
    static float height(float h, float mean, float relief) {
        if (h <= 30) return h;
        float range = smooth(70, 235, relief);
        float t = relief / 640;
        float t2 = t * t;
        float gain = .84f * range / (1 + t2 * t2 * t2);
        float floor = Math.max(0, .68f * (mean - 1.08f * relief));
        float rise = Math.max(0, h - floor);
        float lift = smooth(30, 640, h) * gain * rise * (rise / (rise + 100));
        // Reserve headroom even at scale six. The asymptote avoids a flat cap.
        float y = h + lift;
        if (y <= 7100) return y;
        float excess = y - 7100;
        return 7100 + 2100 * excess / (2100 + excess);
    }

    private static final class Axis {
        private final int[] cell;
        private final float[] weights;
        Axis(int start, int count, int origin, int length, int stride) {
            cell = new int[count];
            weights = new float[count * 4];
            for (int i = 0; i < count; i++) {
                double x = ((double) start + i + .5) / stride - .5;
                int j = (int) Math.floor(x);
                int left = j - 1 - origin;
                if (left < 0 || left + 3 >= length) throw new IllegalArgumentException("Range sample outside halo");
                cell[i] = left;
                float t = (float) (x - j), s = 1 - t;
                weights[4*i] = s*s*s / 6;
                weights[4*i+1] = (4 - 6*t*t + 3*t*t*t) / 6;
                weights[4*i+2] = (4 - 6*s*s + 3*s*s*s) / 6;
                weights[4*i+3] = t*t*t / 6;
            }
        }

        float at(float[] a, int i, int offset, int stride) {
            int k = offset + cell[i] * stride;
            return weights[4*i] * a[k] + weights[4*i+1] * a[k+stride]
                    + weights[4*i+2] * a[k+2*stride] + weights[4*i+3] * a[k+3*stride];
        }
    }
}
