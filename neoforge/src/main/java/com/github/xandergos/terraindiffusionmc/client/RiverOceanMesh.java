package com.github.xandergos.terraindiffusionmc.client;

import java.util.Arrays;
import java.util.Map;

/** One scratch grid per Physics ocean processor. No Minecraft or shader dependencies. */
public final class RiverOceanMesh {
    public interface Surface {
        boolean terrainDiffusion$hasWater(int x, int z);
        void terrainDiffusion$refresh(int x, int z);
    }

    private short[] flow = new short[0];
    private int width, height;
    public int samples;
    public double before, after;
    public float maxBefore, maxAfter;

    static int pack(int waterY, double dx, double dz) {
        return (waterY << 16) | (((int) Math.round(dx * 127) & 255) << 8) | ((int) Math.round(dz * 127) & 255);
    }

    /** Physics samples its CPU height, normal, immersion and camera offsets from this same byte texture. */
    public boolean prepare(Map<Long, int[]> chunks, Surface surface, int y, byte[] texture,
                           int w, int h, int minX, int minZ) {
        samples = 0;
        before = after = maxBefore = maxAfter = 0;
        if (chunks.isEmpty() || w < 2 || h < 2 || (long) w * h > Integer.MAX_VALUE
                || (texture.length != 1 && texture.length != w * h)) return false;
        width = w;
        height = h;
        boolean active = false;
        for (var entry : chunks.entrySet()) {
            long key = entry.getKey();
            int x0 = (int) key << 4, z0 = (int) (key >>> 32) << 4;
            if (x0 + 15 < minX || z0 + 15 < minZ || x0 >= minX + w || z0 >= minZ + h) continue;
            int[] cells = entry.getValue();
            for (int i = 0; i < cells.length; i++) {
                int cell = cells[i];
                if (cell == 0 || cell >> 16 != y) continue;
                int x = x0 + (i & 15), z = z0 + (i >> 4);
                int dx = x - minX, dz = z - minZ;
                if (dx < 0 || dx >= w || dz < 0 || dz >= h || !surface.terrainDiffusion$hasWater(x, z)) continue;
                if (!active) {
                    if (flow.length < w * h) flow = new short[w * h];
                    else Arrays.fill(flow, 0, w * h, (short) 0);
                    active = true;
                }
                flow[dz * w + dx] = (short) cell;
            }
        }
        if (!active) return false;

        // Every corner belongs to four columns. Leave the entire unmarked side of a seam untouched.
        // Traverse backwards so each average reads only the original four cells, even across chunks.
        for (int z = h - 1; z >= 1; z--) {
            for (int i = z * w + w - 1; i > z * w; i--) {
                if (flow[i] == 0) continue;
                int vector = corner(flow[i], flow[i - 1], flow[i - w], flow[i - w - 1]);
                flow[i] = (short) vector;
                if (vector != 0 && texture.length != 1) {
                    texture[i] = (byte) Math.round(255 * factor((texture[i] & 255) / 255f, vector));
                }
            }
            flow[z * w] = 0;
        }
        Arrays.fill(flow, 0, w, (short) 0);
        return true;
    }

    static int corner(short a, short b, short c, short d) {
        if (a == 0 || b == 0 || c == 0 || d == 0) return 0;
        int dx = Math.round(((a >> 8) + (b >> 8) + (c >> 8) + (d >> 8)) * .25f);
        int dz = Math.round(((byte) a + (byte) b + (byte) c + (byte) d) * .25f);
        return ((dx & 255) << 8) | (dz & 255);
    }

    static float factor(float original, int vector) {
        if (original < 0 || vector == 0) return original;
        int dx = (byte) (vector >> 8), dz = (byte) vector;
        int speed2 = dx * dx + dz * dz;
        // The final estuary tapers to 2/127. Ease back into the unmodified ocean there.
        if (speed2 < 14 * 14) {
            if (speed2 <= 3 * 3) return original;
            float t = ((float) Math.sqrt(speed2) - 3) / 11;
            float faded = original * (1 - t * t * (3 - 2 * t));
            return faded < .001f ? 0 : faded;
        }
        // v188k's next positive native value is >= 1/127. Encode before interpolation.
        // A shader without the decoder simply sees a sub-millipercent ocean amplitude.
        return (65536 + (vector ^ 0x8080)) * 0x1.0p-27f;
    }

    public float vertex(float original, int x, int z) {
        if (original < 0 || x < 0 || z < 0 || x >= width || z >= height) return original;
        int vector = flow[z * width + x] & 65535;
        if (vector == 0) return original;
        float value = factor(original, vector);
        samples++;
        before += original;
        after += value;
        maxBefore = Math.max(maxBefore, original);
        maxAfter = Math.max(maxAfter, value);
        return value;
    }
}
