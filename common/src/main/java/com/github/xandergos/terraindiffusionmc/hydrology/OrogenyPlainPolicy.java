package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.BitSet;
import java.util.function.IntUnaryOperator;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenySpillPolicy.protectedWater;
import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Fits whole plain cross-sections against the host terrain, before either river policy cut it. */
final class OrogenyPlainPolicy {
    private static final int SEA = 62;
    private static final int MAX_WIDTH = 33;
    private static final int MAX_RECOVERY = 4;
    private static final int FILL_LIMIT = 2;
    private static final int HOLLOW_FILL_LIMIT = 3;
    private static final int SHOULDER_REACH = 4;
    private static final int TRANSITION = 3;
    private static final int LEVEL_OBSERVATION = 6;
    static final int WATER_REACH = 12;
    private static final int[] DZ = {-1, 1, 0, 0};
    private static final int[] DX = {0, 0, -1, 1};

    private OrogenyPlainPolicy() {}

    static void fit(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        int width = tile.width, height = tile.height, area = width * height;
        short[][] nativeGround = new short[height][width];
        short[] targets = new short[area];
        Arrays.fill(targets, NONE);
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            nativeGround[z][x] = (short) groundY.applyAsInt(heightmap[z][x]);
        }

        BitSet candidates = new BitSet(area);
        int[] samples = new int[30];
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            if (tile.waterY[z][x] <= SEA || tile.surfaceY[z][x] == NONE || protectedWater(tile, z, x)
                    || tile.channelWidth[z][x] > MAX_WIDTH) continue;
            int target = target(tile, nativeGround, z, x, samples);
            if (target == NONE) continue;
            int key = z * width + x;
            candidates.set(key);
            targets[key] = (short) target;
        }

        easeIntoAdjacentWater(tile, candidates, targets);
        checkShoreline(tile, nativeGround, candidates, targets);
        OrogenySpillPolicy.fitBanks(tile, heightmap, groundY);
        tile.plains = candidates;
        tile.plainWaterTargets = targets;
        for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) {
            int z = i / width, x = i % width;
            int original = tile.waterY[z][x] + tile.bankDrop[z][x];
            int target = Math.max(targets[i], tile.waterY[z][x]);
            int move = target - tile.waterY[z][x];
            tile.surfaceY[z][x] = (short) (tile.surfaceY[z][x] + move);
            tile.waterY[z][x] = (short) target;
            tile.bankDrop[z][x] = (byte) (original - target);
        }
        if (!tile.plains.isEmpty()) finishBanks(tile, nativeGround);
    }

    private static int target(OrogenyWaterTile tile, short[][] ground, int z, int x, int[] samples) {
        int alongZ = tile.downstreamZ[z][x], alongX = tile.downstreamX[z][x];
        if ((alongZ | alongX) == 0 || !flatAlong(tile, ground, z, x, alongZ, alongX)) return NONE;
        int sideZ = -alongX, sideX = alongZ;
        int left = bank(tile, z, x, -sideZ, -sideX);
        int right = bank(tile, z, x, sideZ, sideX);
        if (left == 0 || right == 0 || left + right - 1 > MAX_WIDTH) return NONE;
        int lz = z - left * sideZ, lx = x - left * sideX;
        int rz = z + right * sideZ, rx = x + right * sideX;
        int count = sampleBank(tile, ground, lz, lx, alongZ, alongX, -sideZ, -sideX, samples, 0);
        if (count < 8) return NONE;
        int total = sampleBank(tile, ground, rz, rx, alongZ, alongX, sideZ, sideX, samples, count);
        if (total - count < 8) return NONE;
        Arrays.sort(samples, 0, total);
        int center = ground[z][x];
        boolean matchingEdges = Math.abs(ground[lz][lx] - center) <= 1 && Math.abs(ground[rz][rx] - center) <= 1;
        int upperBank = samples[(total - 1) * 4 / 5];
        if (upperBank > center + 1 || !matchingEdges && upperBank - samples[(total - 1) / 5] > 2) return NONE;
        int median = matchingEdges ? center : samples[total / 2];
        int preferred = median;
        if (!smallHollow(tile, ground, lz, lx, median) || !smallHollow(tile, ground, rz, rx, median)) {
            preferred--;
        }
        if (ground[lz][lx] < preferred) preferred = bankCapacity(tile, ground, lz, lx, -sideZ, -sideX, preferred);
        if (ground[rz][rx] < preferred) preferred = bankCapacity(tile, ground, rz, rx, sideZ, sideX, preferred);
        preferred = Math.min(preferred, center);
        preferred = Math.min(preferred, tile.waterY[z][x] + MAX_RECOVERY);
        if (preferred <= SEA || preferred < median - 2 || Math.abs(ground[z][x] - median) > 3) return NONE;
        return preferred;
    }

    private static boolean flatAlong(OrogenyWaterTile tile, short[][] ground, int z, int x, int dz, int dx) {
        int min = ground[z][x], max = min;
        for (int thorough = -LEVEL_OBSERVATION; thorough <= LEVEL_OBSERVATION; thorough++) {
            int row = z + thorough * dz, col = x + thorough * dx;
            if (!inside(tile, row, col)) return false;
            min = Math.min(min, ground[row][col]);
            max = Math.max(max, ground[row][col]);
            if (max - min > 1) return false;
        }
        return true;
    }

    private static int bank(OrogenyWaterTile tile, int z, int x, int dz, int dx) {
        for (int distance = 1; distance <= MAX_WIDTH; distance++) {
            int nz = z + dz, nx = x + dx;
            if (!inside(tile, nz, nx) || protectedWater(tile, nz, nx)) return 0;
            if (tile.waterY[nz][nx] == NONE) return distance;
            if (tile.waterY[nz][nx] <= SEA || tile.channelWidth[nz][nx] > MAX_WIDTH) return 0;
            if (dz != 0 && dx != 0 && tile.waterY[z][nx] == NONE && tile.waterY[nz][x] == NONE) return 0;
            z = nz;
            x = nx;
        }
        return 0;
    }

    private static int sampleBank(OrogenyWaterTile tile, short[][] ground, int z, int x,
                                  int alongZ, int alongX, int sideZ, int sideX, int[] samples, int count) {
        for (int along = -2; along <= 2; along++) for (int out = 0; out <= FILL_LIMIT; out++) {
            int row = z + along * alongZ + out * sideZ;
            int col = x + along * alongX + out * sideX;
            if (usableBank(tile, ground, row, col)) samples[count++] = ground[row][col];
        }
        return count;
    }

    private static int bankCapacity(OrogenyWaterTile tile, short[][] ground, int z, int x, int dz, int dx, int target) {
        if (!usableBank(tile, ground, z, x)) return NONE;
        int hollowTarget = Math.min(target, ground[z][x] + HOLLOW_FILL_LIMIT);
        if (boundedHollow(tile, ground, z, x, hollowTarget)) return hollowTarget;
        int result = Math.min(target, ground[z][x] + FILL_LIMIT);
        for (int distance = 1; distance <= FILL_LIMIT; distance++) {
            int row = z + distance * dz, col = x + distance * dx;
            if (!usableBank(tile, ground, row, col)) return Math.min(result, ground[z][x]);
            result = Math.min(result, ground[row][col] + distance);
        }
        return result;
    }

    private static boolean smallHollow(OrogenyWaterTile tile, short[][] ground, int z, int x, int median) {
        if (!usableBank(tile, ground, z, x)) return false;
        if (ground[z][x] >= median) return true;
        // Close a narrow notch between the original shoulders without lowering an entire cross-section.
        if (highBank(tile, ground, z - 1, x, median) && highBank(tile, ground, z + 1, x, median)
                || highBank(tile, ground, z, x - 1, median) && highBank(tile, ground, z, x + 1, median)) return true;
        for (int top = z - 1; top <= z; top++) for (int left = x - 1; left <= x; left++) {
            if (hollowFitsSquare(tile, ground, top, left, median)) return true;
        }
        return false;
    }

    private static boolean hollowFitsSquare(OrogenyWaterTile tile, short[][] ground, int z, int x, int median) {
        for (int row = z; row <= z + 1; row++) for (int col = x; col <= x + 1; col++) {
            if (!usableBank(tile, ground, row, col) || ground[row][col] >= median) continue;
            for (int side = 0; side < DX.length; side++) {
                int nr = row + DZ[side], nc = col + DX[side];
                if (nr >= z && nr <= z + 1 && nc >= x && nc <= x + 1) continue;
                if (usableBank(tile, ground, nr, nc) && ground[nr][nc] < median) return false;
            }
        }
        return true;
    }

    private static boolean highBank(OrogenyWaterTile tile, short[][] ground, int z, int x, int top) {
        return usableBank(tile, ground, z, x) && ground[z][x] >= top;
    }

    private static boolean boundedHollow(OrogenyWaterTile tile, short[][] ground, int z, int x, int top) {
        if (!smallHollow(tile, ground, z, x, top)) return false;
        for (int side = 0; side < DX.length; side++) {
            int row = z + DZ[side], col = x + DX[side];
            if (usableBank(tile, ground, row, col) && ground[row][col] - ground[z][x] > HOLLOW_FILL_LIMIT) return false;
        }
        return true;
    }

    private static void easeIntoAdjacentWater(OrogenyWaterTile tile, BitSet candidates, short[] targets) {
        if (candidates.isEmpty()) return;
        int width = tile.width;
        short[] previous = targets.clone();
        for (int pass = 0; pass < TRANSITION; pass++) {
            for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) {
                int z = i / width, x = i % width, top = previous[i];
                for (int side = 0; side < DX.length; side++) {
                    int nz = z + DZ[side], nx = x + DX[side];
                    if (!inside(tile, nz, nx) || tile.waterY[nz][nx] == NONE) continue;
                    int next = previous[nz * width + nx];
                    if (next == NONE) next = tile.waterY[nz][nx];
                    top = Math.min(top, next + 1);
                }
                targets[i] = (short) top;
            }
            System.arraycopy(targets, 0, previous, 0, targets.length);
        }
    }

    private static void checkShoreline(OrogenyWaterTile tile, short[][] ground, BitSet candidates, short[] targets) {
        int diameter = 2 * WATER_REACH + 1, width = tile.width;
        boolean[] seen = new boolean[diameter * diameter];
        int[] queue = new int[1 + 2 * WATER_REACH * (WATER_REACH + 1)];
        for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) {
            int z = i / width, x = i % width, crown = targets[i];
            int lower = Math.max(SEA + 1, Math.max(crown - 1, Math.max(tile.waterY[z][x] - 2, ground[z][x] - 2)));
            while (crown >= lower && !supportsWater(tile, ground, z, x, crown, diameter, seen, queue)) crown--;
            if (crown >= lower) {
                targets[i] = (short) crown;
                continue;
            }
            candidates.clear(i);
            targets[i] = NONE;
        }
    }

    private static boolean supportsWater(OrogenyWaterTile tile, short[][] ground, int z, int x, int top,
                                         int diameter, boolean[] seen, int[] queue) {
        Arrays.fill(seen, false);
        int center = WATER_REACH * diameter + WATER_REACH;
        queue[0] = center;
        seen[center] = true;
        for (int from = 0, to = 1, depth = 0; depth <= WATER_REACH && from < to; depth++) {
            int next = to;
            for (; from < to; from++) {
                int row = z + queue[from] / diameter - WATER_REACH;
                int col = x + queue[from] % diameter - WATER_REACH;
                for (int side = 0; side < DX.length; side++) {
                    int nr = row + DZ[side], nc = col + DX[side];
                    if (!inside(tile, nr, nc) || protectedWater(tile, nr, nc)) return false;
                    if (tile.waterY[nr][nc] == NONE) {
                        if (!supportsBank(tile, ground, nr, nc, top)) return false;
                        continue;
                    }
                    if (depth == WATER_REACH) continue;
                    int position = queue[from] + DZ[side] * diameter + DX[side];
                    if (seen[position]) continue;
                    seen[position] = true;
                    queue[next++] = position;
                }
            }
            to = next;
        }
        return true;
    }

    private static boolean supportsBank(OrogenyWaterTile tile, short[][] ground, int z, int x, int top) {
        int raise = top - ground[z][x];
        if (raise <= 0) return true;
        if (raise > HOLLOW_FILL_LIMIT) return false;
        if (boundedHollow(tile, ground, z, x, top)) return true;
        if (raise != 1) return false;
        for (int side = 0; side < DX.length; side++) {
            int nr = z + DZ[side], nc = x + DX[side];
            if (!usableBank(tile, ground, nr, nc)) continue;
            if (ground[nr][nc] < top - 1 || ground[nr][nc] - ground[z][x] > HOLLOW_FILL_LIMIT) return false;
        }
        return true;
    }

    private static void finishBanks(OrogenyWaterTile tile, short[][] ground) {
        int width = tile.width;
        short[] front = new short[width * tile.height];
        Arrays.fill(front, NONE);
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < width; x++) {
            if (tile.waterY[z][x] <= SEA || protectedWater(tile, z, x)) continue;
            for (int side = 0; side < DX.length; side++) {
                int nz = z + DZ[side], nx = x + DX[side];
                if (!usableBank(tile, ground, nz, nx)) continue;
                int crest = OrogenySpillPolicy.nearbyWaterTop(tile, z, x, Integer.MAX_VALUE, true);
                if (crest == NONE) break;
                front[z * width + x] = (short) (crest + 1);
                break;
            }
        }
        short[] next = new short[front.length];
        for (int step = 1; step <= SHOULDER_REACH; step++) {
            Arrays.fill(next, NONE);
            for (int i = 0; i < front.length; i++) {
                if (front[i] == NONE) continue;
                int z = i / width, x = i % width;
                for (int side = 0; side < DX.length; side++) {
                    int nz = z + DZ[side], nx = x + DX[side];
                    if (!usableBank(tile, ground, nz, nx)) continue;
                    int crest = front[i] - 1;
                    if (!supportsBank(tile, ground, nz, nx, crest)) continue;
                    int key = nz * width + nx;
                    next[key] = (short) Math.max(next[key], crest);
                    int restored = Math.max(crest, Math.min(ground[nz][nx], dryRestoreCeiling(tile, nz, nx)));
                    int planned = tile.surfaceY[nz][nx] == NONE ? ground[nz][nx] : tile.surfaceY[nz][nx];
                    if (planned < restored) {
                        tile.surfaceY[nz][nx] = (short) restored;
                    }
                }
            }
            short[] swap = front;
            front = next;
            next = swap;
        }
    }

    /** Retain the old slope where restoring the raw ground would leave a ledge beside lower water. */
    private static int dryRestoreCeiling(OrogenyWaterTile tile, int z, int x) {
        int ceiling = Integer.MAX_VALUE;
        for (int dz = -SHOULDER_REACH; dz <= SHOULDER_REACH; dz++) {
            int reach = SHOULDER_REACH - Math.abs(dz);
            for (int dx = -reach; dx <= reach; dx++) {
                int row = z + dz, col = x + dx;
                if (!inside(tile, row, col) || protectedWater(tile, row, col)) continue;
                int water = tile.waterY[row][col];
                if (water != NONE) ceiling = Math.min(ceiling, water + Math.abs(dz) + Math.abs(dx));
            }
        }
        return ceiling;
    }

    private static boolean usableBank(OrogenyWaterTile tile, short[][] ground, int z, int x) {
        return inside(tile, z, x) && ground[z][x] > SEA && tile.waterY[z][x] == NONE && !protectedWater(tile, z, x);
    }

    private static boolean inside(OrogenyWaterTile tile, int z, int x) {
        return z >= 0 && z < tile.height && x >= 0 && x < tile.width;
    }
}
