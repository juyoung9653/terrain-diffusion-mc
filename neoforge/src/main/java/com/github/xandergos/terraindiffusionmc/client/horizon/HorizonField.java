package com.github.xandergos.terraindiffusionmc.client.horizon;

import java.util.concurrent.CancellationException;
import static com.github.xandergos.terraindiffusionmc.client.horizon.HorizonMesh.*;

/**
 * Snapshot of the sparse terrain and the model's coarse prior. Only missing pixels are
 * adjusted near the boundary: taper the measured height error out over six lattice steps.
 * This keeps a missing high-resolution tile from forming a wall around a known valley.
 */
final class HorizonField implements Terrain {
    private static final int STEP = 16, TAPER = 6;
    private static final int HALF = RANGE + 64;
    private static final int SIDE = 2 * HALF / STEP + 1;
    private final Sample[] grid = new Sample[SIDE * SIDE];
    private final int left, top;
    private final Terrain confirmed;
    int known, estimated;

    HorizonField(int eyeX, int eyeZ, Terrain confirmed, Terrain forecast) {
        this.confirmed = confirmed;
        left = (eyeX & ~63) - HALF;
        top = (eyeZ & ~63) - HALF;
        int[] errors = forecast == null ? null : new int[grid.length];
        boolean[] fixed = new boolean[grid.length];
        for (int row = 0; row < SIDE; row++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int z = top + row * STEP;
            for (int col = 0; col < SIDE; col++) {
                int i = row * SIDE + col, x = left + col * STEP;
                Sample exact = confirmed.at(x, z);
                Sample prior = forecast == null ? null : forecast.at(x, z);
                if (exact != null) {
                    fixed[i] = true;
                    if (prior != null) errors[i] = Math.max(63, exact.y()) - Math.max(63, prior.y());
                    grid[i] = exact;
                    known++;
                } else if (prior != null) {
                    grid[i] = prior;
                    estimated++;
                }
            }
        }
        if (known == 0 || estimated == 0) return;
        for (int row = 0; row < SIDE; row++) for (int col = 0; col < SIDE; col++) {
            int i = row * SIDE + col;
            Sample prior = grid[i];
            if (fixed[i] || prior == null) continue;
            float total = 0, sum = 0;
            for (int dir = 0; dir < 4; dir++) {
                int delta = switch (dir) { case 0 -> -1; case 1 -> 1; case 2 -> -SIDE; default -> SIDE; };
                int limit = switch (dir) { case 0 -> col; case 1 -> SIDE-1-col; case 2 -> row; default -> SIDE-1-row; };
                for (int d = 1; d <= Math.min(limit, TAPER); d++) {
                    int j = i + d * delta;
                    if (!fixed[j]) continue;
                    float weight = 1f / (d * d);
                    sum += errors[j] * weight * (TAPER + 1 - d) / (TAPER + 1);
                    total += weight;
                    break;
                }
            }
            if (total != 0) {
                int height = Math.max(63, prior.y()) + Math.round(sum / total);
                grid[i] = new Sample(height, prior.trees(), prior.temperature());
            }
        }
    }

    @Override public Sample at(int x, int z) {
        int dx = x - left, dz = z - top;
        int edge = (SIDE-1)*STEP;
        if (dx < 0 || dz < 0 || dx > edge || dz > edge) return confirmed.at(x, z);
        int i = dz / STEP * SIDE + dx / STEP;
        if ((dx % STEP | dz % STEP) == 0) return grid[i];
        // Only fine-cell centres and the occasional non-aligned structure need this path.
        Sample centre = confirmed.at(x, z);
        if (centre != null || dx == edge || dz == edge) return centre;
        Sample a = grid[i], b = grid[i+1], c = grid[i+SIDE], d = grid[i+SIDE+1];
        if (a == null || b == null || c == null || d == null) return null;
        float tx = (dx % STEP)/(float)STEP, tz = (dz % STEP)/(float)STEP;
        int y = Math.round((1-tz) * (a.y() + (b.y()-a.y())*tx) + tz * (c.y() + (d.y()-c.y())*tx));
        return new Sample(y, (a.trees()+b.trees()+c.trees()+d.trees())*.25f,
                (a.temperature()+b.temperature()+c.temperature()+d.temperature())*.25f);
    }

    /** Coarse means are signed square roots, accumulated with channel 6 as weight. */
    static final class Prior {
        private final int originX, originZ, stride, width, height;
        private final float[] metres;

        Prior(float[] weighted, int originX, int originZ, int width, int height, int stride) {
            int plane = width * height;
            if (stride <= 0 || width < 2 || height < 2 || weighted.length != 7 * plane)
                throw new IllegalArgumentException("Invalid horizon overview");
            this.originX = originX;
            this.originZ = originZ;
            this.width = width;
            this.height = height;
            this.stride = stride;
            metres = new float[plane];
            for (int i = 0; i < plane; i++) {
                float w = weighted[i+6*plane], value = w > 1e-6f ? weighted[i]/w : Float.NaN;
                metres[i] = value * Math.abs(value);
            }
        }

        float at(int x, int z) {
            double u = (x + .5)/stride - .5 - originX, v = (z + .5)/stride - .5 - originZ;
            if (u < 0 || v < 0 || u >= width - 1 || v >= height - 1) return Float.NaN;
            int col = (int)u, row = (int)v, i = row * width + col;
            float tx = (float)(u - col), tz = (float)(v - row);
            float a = metres[i] * (1-tx) + metres[i+1] * tx;
            float b = metres[i+width] * (1-tx) + metres[i+width+1] * tx;
            return a * (1-tz) + b * tz;
        }
    }
}
