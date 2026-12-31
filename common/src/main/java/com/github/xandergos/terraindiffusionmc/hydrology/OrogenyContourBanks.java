package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.BitSet;
import java.util.function.IntUnaryOperator;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/**
 * Route the original channel, fit water levels, then grade only its dry shoulders.
 */
public final class OrogenyContourBanks {
    private static final int SEA = 62;
    private static final int MAX_CUT = 4;
    private static final int MAX_FILL = 2;
    private static final int RIM = 5;
    private static final int RECOVERY_STEPS = 12;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    private OrogenyContourBanks() {}

    public static void fitRiver(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        if (tile.banksFitted) return;
        OrogenyValleyRoute.refine(tile, heightmap, groundY);
        OrogenyPlainPolicy.fit(tile, heightmap, groundY);
        new Reach(tile, heightmap, groundY).apply();
        tile.banksFitted = true;
    }

    private static final class Reach {
        final OrogenyWaterTile t;
        final int w, h;
        final short[] raw, head;
        short[] top;
        final BitSet wet, shore, dry, strip;

        Reach(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
            this.t = tile;
            w = tile.width;
            h = tile.height;
            int size = w * h;
            raw = new short[size];
            top = new short[size];
            head = new short[size];
            wet = new BitSet(size);
            shore = new BitSet(size);
            dry = new BitSet(size);
            strip = new BitSet(size);
            for (int z = 0; z < h; z++) for (int x = 0; x < w; x++) {
                int i = z * w + x;
                int water = head[i] = tile.waterY[z][x];
                if (protectedAt(x, z)) continue;
                if (water != NONE) {
                    if (water > SEA && tile.surfaceY[z][x] != NONE && tile.surfaceY[z][x] < water)
                        wet.set(i);
                } else {
                    int ground = groundY.applyAsInt(heightmap[z][x]);
                    if (ground <= SEA || ground > Short.MAX_VALUE) continue;
                    raw[i] = top[i] = (short) ground;
                    dry.set(i);
                }
            }
        }

        boolean protectedAt(int x, int z) {
            return t.isLake[z][x] || t.nearMouth[z][x];
        }

        int adjacent(int i, int d) {
            int x = i % w + DX[d], z = i / w + DZ[d];
            return x >= 0 && x < w && z >= 0 && z < h ? z * w + x : -1;
        }

        // A higher source on its own can run across a lower source, but does
        // not make that lower column a new source. Two faces at the next Y can
        // regenerate water where the block below is already a source. Update
        // one layer at a time, synchronously, without crossing dry ridges.
        void recoverSources() {
            BitSet front = (BitSet) wet.clone();
            BitSet rise = new BitSet(w * h);
            for (int step = 0; step < RECOVERY_STEPS; step++) {
                rise.clear();
                for (int i = front.nextSetBit(0); i >= 0; i = front.nextSetBit(i + 1)) {
                    int faces = 0;
                    for (int d = 0; d < 4; d++) {
                        int j = adjacent(i, d);
                        if (j < 0 || !wet.get(j) || head[j] <= head[i] || t.surfaceY[j / w][j % w] > head[i]) continue;
                        if (++faces == 2) {
                            rise.set(i);
                            break;
                        }
                    }
                }
                if (rise.isEmpty()) break;
                front.clear();
                for (int i = rise.nextSetBit(0); i >= 0; i = rise.nextSetBit(i + 1)) {
                    head[i]++;
                    front.set(i);
                    for (int d = 0; d < 4; d++) {
                        int j = adjacent(i, d);
                        if (j >= 0 && wet.get(j)) front.set(j);
                    }
                }
            }
        }

        void findContacts() {
            for (int i = dry.nextSetBit(0); i >= 0; i = dry.nextSetBit(i + 1)) {
                int water = NONE;
                boolean keep = false;
                for (int d = 0; d < 4; d++) {
                    int j = adjacent(i, d);
                    if (j < 0) continue;
                    if (wet.get(j)) water = Math.max(water, head[j]);
                    else if (protectedAt(j % w, j / w) || head[j] != NONE) keep = true;
                }
                // Leave protected areas and exceptional cliffs with the previous
                // terrain and sealing rules, rather than cutting away a hillside.
                if (keep || water != NONE && (water - raw[i] > MAX_FILL || raw[i] - water > MAX_CUT + 1)) {
                    dry.clear(i);
                } else if (water != NONE) {
                    shore.set(i);
                    top[i] = (short) Math.clamp((int) raw[i], water, water + 1);
                }
            }
        }

        // Follow just the contiguous local cross-section. A separate nearby
        // river on the same row must not affect this bend's centerline.
        int section(int axis, int near, boolean eastWest) {
            int size = eastWest ? h : w;
            int stride = eastWest ? w : 1, start = eastWest ? axis : axis * w;
            int found = -1;
            for (int d = 0; d <= 5 && found < 0; d++) {
                if (near - d >= 0 && wet.get(start + (near - d) * stride)) found = near - d;
                else if (near + d < size && wet.get(start + (near + d) * stride)) found = near + d;
            }
            if (found < 0) return -1;
            int a = found, b = found;
            while (a > 0 && a > found - 12 && wet.get(start + (a - 1) * stride)) a--;
            while (b + 1 < size && b < found + 12 && wet.get(start + (b + 1) * stride)) b++;
            return a + b;
        }

        double bend(int i) {
            int x = i % w, z = i / w;
            int alongX = 0, alongZ = 0;
            for (int d = 0; d < 4; d++) {
                int j = adjacent(i, d);
                if (j < 0 || !wet.get(j)) continue;
                alongX += Math.abs(t.downstreamX[j / w][j % w]);
                alongZ += Math.abs(t.downstreamZ[j / w][j % w]);
            }
            boolean eastWest = alongX >= alongZ;
            int axis = eastWest ? x : z, cross = eastWest ? z : x;
            int a = Math.max(axis - 4, 0), b = Math.min(axis + 4, (eastWest ? w : h) - 1);
            if (axis == a || axis == b) return 0;
            int center = section(axis, cross, eastWest);
            int left = section(a, cross, eastWest), right = section(b, cross, eastWest);
            if (center < 0 || left < 0 || right < 0) return 0;
            double turn = (right - center) / (2.0 * (b - axis)) - (center - left) / (2.0 * (axis - a));
            return Math.clamp(turn * Math.signum(2 * cross - center), -1, 1);
        }

        void roundShoulders() {
            for (int i = shore.nextSetBit(0); i >= 0; i = shore.nextSetBit(i + 1)) {
                int delta = top[i] - raw[i];
                double radius = delta == 0 ? 0 : Math.min(RIM, Math.abs(delta) + .4 + .65 * bend(i));
                int x = i % w, z = i / w;
                for (int dz = -RIM; dz <= RIM; dz++) for (int dx = -RIM; dx <= RIM; dx++) {
                    int xx = x + dx, zz = z + dz;
                    if (xx < 0 || xx >= w || zz < 0 || zz >= h || dx * dx + dz * dz > RIM * RIM) continue;
                    int j = zz * w + xx;
                    if (!dry.get(j) || shore.get(j)) continue;
                    strip.set(j);
                    if (radius == 0) continue;
                    double u = Math.hypot(dx, dz) / radius;
                    if (u >= 1) continue;
                    double fade = 1 - u * u * (3 - 2 * u);
                    int v = (int) Math.round(raw[j] + delta * fade);
                    if (delta > 0) v = Math.max(raw[j], Math.min(top[i], v));
                    else v = Math.min(raw[j], Math.max(top[i], v));
                    // Opposing banks at a meander may affect the same dry column.
                    // Resolve equal magnitudes toward the higher, safer surface.
                    int edit = Math.abs(v - raw[j]), prior = Math.abs(top[j] - raw[j]);
                    if (edit > prior || edit == prior && v > top[j]) top[j] = (short) v;
                }
            }
        }

        void grade() {
            // A pass may carry a change one cell, never down a whole row.
            // Both buffers keep the fixed shore and untouched cells intact.
            short[] next = top.clone();
            for (int pass = 0; pass < RIM; pass++) {
                boolean moved = false;
                for (int j = strip.nextSetBit(0); j >= 0; j = strip.nextSetBit(j + 1)) {
                    int low = Short.MIN_VALUE, high = Short.MAX_VALUE;
                    for (int d = 0; d < 4; d++) {
                        int i = adjacent(j, d);
                        if (i < 0 || top[i] == raw[i]) continue;
                        int step = Math.max(1, Math.abs(raw[i] - raw[j]));
                        if (top[i] > raw[i]) low = Math.max(low, top[i] - step);
                        else high = Math.min(high, top[i] + step);
                    }
                    next[j] = (short) (low <= high ? Math.clamp((int) top[j], low, high)
                            : Math.clamp((int) raw[j], high, low));
                    moved |= next[j] != top[j];
                }
                if (!moved) break;
                short[] swap = top;
                top = next;
                next = swap;
            }
        }

        void apply() {
            if (wet.isEmpty()) return;
            recoverSources();
            findContacts();
            if (shore.isEmpty()) return;
            roundShoulders();
            grade();
            for (int i = shore.nextSetBit(0); i >= 0; i = shore.nextSetBit(i + 1))
                t.surfaceY[i / w][i % w] = top[i];
            // Undo previous dry grading only in the fitted strip. Keep untouched
            // dry cells unmarked when they never had a terrain override.
            for (int i = strip.nextSetBit(0); i >= 0; i = strip.nextSetBit(i + 1)) {
                int z = i / w, x = i % w;
                if (top[i] != raw[i] || t.surfaceY[z][x] != NONE) t.surfaceY[z][x] = top[i];
            }
        }
    }
}
