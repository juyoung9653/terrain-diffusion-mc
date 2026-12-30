package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.BitSet;
import java.util.function.IntUnaryOperator;

/** Keeps the old one-block experiment and fits new river beds to their dry banks. */
public final class OrogenySpillPolicy {
    private static final int SEA_SURFACE_Y = 62;
    public static final int FITTED_BANK_HALO = 64;
    // Existing bank fit, one complete routing cell and local dry grading.
    public static final int CONTOUR_HALO = FITTED_BANK_HALO + 96 + 32;
    private static final int MAX_CUT = 4;
    private static final int TRANSECT_REACH = 42;
    private static final int STILL_WATER_BUFFER = 7;
    private static final int TAPER_RUN = 7;
    private static final int[] DZ = {-1, 1, 0, 0};
    private static final int[] DX = {0, 0, -1, 1};
    private static final int NO_LIMIT = Integer.MAX_VALUE;

    private OrogenySpillPolicy() {}

    public static void fitContours(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        if (tile.fitsContours()) return;
        fitPlains(tile, heightmap, groundY);
        OrogenyValleyRoute.refine(tile, heightmap, groundY);
        if (tile.transferred != null) overlapDrops(tile);
        OrogenyContourBanks.blend(tile, heightmap, groundY);
    }

    // Two one-deep source blocks on successive steps only meet along an
    // edge. Lower the upper bed by one so they share a full wetted face.
    private static void overlapDrops(OrogenyWaterTile t) {
        for (int i = t.transferred.nextSetBit(0); i >= 0; i = t.transferred.nextSetBit(i + 1)) {
            int z = i / t.width, x = i % t.width, y = t.waterY[z][x];
            if (y <= SEA_SURFACE_Y || t.surfaceY[z][x] != y - 1 || t.isLake[z][x]) continue;
            for (int d = 0; d < 4; d++) {
                int nz = z + DZ[d], nx = x + DX[d];
                if (nz >= 0 && nz < t.height && nx >= 0 && nx < t.width
                        && !t.isLake[nz][nx] && t.waterY[nz][nx] == y - 1) {
                    t.surfaceY[z][x]--;
                    break;
                }
            }
        }
        t.transferred = null;
    }

    public static void fitPlains(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        if (!tile.fitsBanks()) OrogenyPlainPolicy.fit(tile, heightmap, groundY);
    }

    /** Fits the entire reachable cross-section before easing the change into adjacent reaches. */
    public static void fitBanks(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        if (tile.fitsBanks()) return;
        int width = tile.width, height = tile.height, area = width * height;
        tile.bankGroundY = new short[height][width];
        tile.bankDrop = new byte[height][width];
        BitSet river = new BitSet(area);
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            tile.bankGroundY[z][x] = (short) ground(tile, heightmap, groundY, z, x);
            if (tile.waterY[z][x] > SEA_SURFACE_Y && tile.surfaceY[z][x] != OrogenyWaterTile.NONE
                    && !protectedWater(tile, z, x)) river.set(z * width + x);
        }

        int[] limits = new int[area];
        Arrays.fill(limits, NO_LIMIT);
        boolean any = false;
        for (int i = river.nextSetBit(0); i >= 0; i = river.nextSetBit(i + 1)) {
            int z = i / width, x = i % width;
            if (z == 0 || x == 0 || z == height - 1 || x == width - 1) continue;
            if (tile.channelWidth[z][x] > TRANSECT_REACH + 1) continue;
            int water = tile.waterY[z][x];
            int bank = minDryBank(tile, z, x, water);
            if (bank == water) continue;

            int dz = -tile.downstreamX[z][x], dx = tile.downstreamZ[z][x];
            int left = transectReach(river, width, height, z, x, -dz, -dx);
            int right = transectReach(river, width, height, z, x, dz, dx);
            any = true;
            offer(limits, i, bank);
            seedTransect(river, limits, width, z, x, -dz, -dx, left, bank);
            seedTransect(river, limits, width, z, x, dz, dx, right, bank);
        }
        if (!any) return;

        // Each frontier measures exactly one more horizontal water step. Keep a flat buffer long enough
        // that a higher source cannot cross it, then recover one Y for every two further steps.
        int[] frontier = limits.clone(), next = new int[area];
        Arrays.fill(next, NO_LIMIT);
        for (int step = 1; step <= STILL_WATER_BUFFER + TAPER_RUN; step++) {
            int rise = Math.max(0, (step - STILL_WATER_BUFFER + 1) / 2);
            for (int i = river.nextSetBit(0); i >= 0; i = river.nextSetBit(i + 1)) {
                int x = i % width;
                int value = NO_LIMIT;
                if (i >= width) value = Math.min(value, frontier[i - width]);
                if (i + width < area) value = Math.min(value, frontier[i + width]);
                if (x > 0) value = Math.min(value, frontier[i - 1]);
                if (x + 1 < width) value = Math.min(value, frontier[i + 1]);
                next[i] = value;
                if (value != NO_LIMIT) offer(limits, i, value + rise);
            }
            int[] swap = frontier;
            frontier = next;
            next = swap;
        }
        for (int i = river.nextSetBit(0); i >= 0; i = river.nextSetBit(i + 1)) {
            int z = i / width, x = i % width;
            int water = tile.waterY[z][x], bed = tile.surfaceY[z][x];
            if (limits[i] >= water) continue;
            int adjusted = Math.max(Math.max(SEA_SURFACE_Y, water - MAX_CUT), limits[i]);
            int drop = water - adjusted;
            tile.waterY[z][x] = (short) adjusted;
            tile.surfaceY[z][x] = (short) Math.min(bed - drop, adjusted - 1);
            tile.bankDrop[z][x] = (byte) drop;
        }
        gradeDryBanks(tile, river, limits);
    }

    private static void gradeDryBanks(OrogenyWaterTile tile, BitSet river, int[] limits) {
        int width = tile.width;
        Arrays.fill(limits, NO_LIMIT);
        for (int i = river.nextSetBit(0); i >= 0; i = river.nextSetBit(i + 1)) {
            int z = i / width, x = i % width;
            int drop = tile.bankDrop[z][x];
            if (drop == 0) continue;
            int water = tile.waterY[z][x], originalWater = water + drop;
            for (int direction = 0; direction < DX.length; direction++) {
                int previous = originalWater;
                for (int distance = 1; distance <= drop; distance++) {
                    int nz = z + distance * DZ[direction], nx = x + distance * DX[direction];
                    if (nz <= 0 || nz >= tile.height - 1 || nx <= 0 || nx >= width - 1
                            || tile.waterY[nz][nx] != OrogenyWaterTile.NONE || protectedWater(tile, nz, nx)) break;
                    int bank = nativeBankTop(tile, nz, nx);
                    if (bank < originalWater - 1 || bank > originalWater + 1 || Math.abs(bank - previous) > 1) break;
                    int floor = dryBankFloor(tile, nz, nx, water + distance, bank);
                    if (floor >= bank) break;
                    offer(limits, nz * width + nx, floor);
                    previous = bank;
                }
            }
        }
        for (int i = 0; i < limits.length; i++) {
            if (limits[i] != NO_LIMIT) tile.surfaceY[i / width][i % width] = (short) limits[i];
        }
    }

    private static int dryBankFloor(OrogenyWaterTile tile, int z, int x, int floor, int bank) {
        for (int i = 0; i < DX.length; i++) {
            int nz = z + DZ[i], nx = x + DX[i];
            int water = tile.waterY[nz][nx];
            if (protectedWater(tile, nz, nx) || water == SEA_SURFACE_Y) return NO_LIMIT;
            if (water != OrogenyWaterTile.NONE) {
                floor = Math.max(Math.max(floor, water + 1), nearbyWaterTop(tile, nz, nx, bank, false));
            } else if (Math.abs(nativeBankTop(tile, z, x) - nativeBankTop(tile, nz, nx)) > 1) {
                return NO_LIMIT;
            }
        }
        return floor;
    }

    /** Highest dry-side block to seal. A fit removes the need for a lip where native ground is high enough. */
    public static int bankSealTop(OrogenyWaterTile tile, int dryZ, int dryX, int wetZ, int wetX) {
        int water = tile.waterY[wetZ][wetX];
        if (tile.isLake[dryZ][dryX] || tile.loweredSources[wetZ][wetX]) return OrogenyWaterTile.NONE;
        if (!tile.fitsBanks() || water == OrogenyWaterTile.NONE) return water;
        int contour = tile.contourBank(dryZ, dryX);
        if (contour != OrogenyWaterTile.NONE) return Math.max(water, contour);
        int drop = tile.bankDrop[wetZ][wetX];
        int seal = drop > 0 ? nearbyWaterTop(tile, wetZ, wetX, water + drop, false) : water;
        if (tile.plains != null && !tile.plains.isEmpty() && !protectedWater(tile, dryZ, dryX)
                && !protectedWater(tile, wetZ, wetX)) {
            seal = Math.max(seal, nearbyWaterTop(tile, wetZ, wetX, Integer.MAX_VALUE, true));
        }
        return seal;
    }

    /** Plain reaches reserve additional room for the overlapping fronts of high sources. */
    static int nearbyWaterTop(OrogenyWaterTile tile, int z, int x, int limit, boolean plainsOnly) {
        int highest = plainsOnly ? tile.plainWaterTargets[z * tile.width + x] : tile.waterY[z][x];
        if (highest >= limit) return limit;
        int steps = plainsOnly ? OrogenyPlainPolicy.WATER_REACH : STILL_WATER_BUFFER - 1;
        int stride = 2 * steps + 1;
        int center = steps * stride + steps;
        boolean[] visited = new boolean[stride * stride];
        short[] queue = new short[1 + 2 * steps * (steps + 1)];
        visited[center] = true;
        queue[0] = (short) center;
        for (int from = 0, to = 1, depth = 0; depth < steps && from < to; depth++) {
            int next = to;
            for (; from < to; from++) {
                int pos = queue[from];
                int row = z + pos / stride - steps, col = x + pos % stride - steps;
                for (int i = 0; i < DX.length; i++) {
                    int nr = row + DZ[i], nc = col + DX[i];
                    if (nr < 0 || nr >= tile.height || nc < 0 || nc >= tile.width) continue;
                    int water = tile.waterY[nr][nc];
                    int neighbor = pos + DZ[i] * stride + DX[i];
                    if (water == OrogenyWaterTile.NONE || visited[neighbor]
                            || plainsOnly && protectedWater(tile, nr, nc)) continue;
                    int source = plainsOnly ? tile.plainWaterTargets[nr * tile.width + nc] : water;
                    highest = Math.max(highest, source);
                    if (highest >= limit) return limit;
                    visited[neighbor] = true;
                    queue[next++] = (short) neighbor;
                }
            }
            to = next;
        }
        return highest;
    }

    public static int nativeBankTop(OrogenyWaterTile tile, int z, int x) {
        return tile.bankGroundY[z][x];
    }

    private static int minDryBank(OrogenyWaterTile tile, int z, int x, int water) {
        int limit = water;
        limit = Math.min(limit, dryBankLimit(tile, z - 1, x, water));
        limit = Math.min(limit, dryBankLimit(tile, z + 1, x, water));
        limit = Math.min(limit, dryBankLimit(tile, z, x - 1, water));
        return Math.min(limit, dryBankLimit(tile, z, x + 1, water));
    }

    private static int dryBankLimit(OrogenyWaterTile tile, int z, int x, int water) {
        int bank = tile.bankGroundY[z][x];
        return bank >= SEA_SURFACE_Y && bank < water && tile.waterY[z][x] == OrogenyWaterTile.NONE
                && !protectedWater(tile, z, x) ? Math.max(bank, water - MAX_CUT) : water;
    }

    static boolean protectedWater(OrogenyWaterTile tile, int z, int x) {
        return tile.isLake[z][x] || tile.nearMouth[z][x] || tile.coastalLink[z][x];
    }

    private static int transectReach(BitSet river, int width, int height, int z, int x, int dz, int dx) {
        if ((dz | dx) == 0) return 0;
        for (int distance = 1; distance <= TRANSECT_REACH; distance++) {
            int nz = z + dz, nx = x + dx;
            if (nx < 0 || nx >= width || nz < 0 || nz >= height) return distance - 1;
            if (!river.get(nz * width + nx)) return distance - 1;
            if (dz != 0 && dx != 0 && !river.get(z * width + nx) && !river.get(nz * width + x)) return distance - 1;
            z = nz;
            x = nx;
        }
        return TRANSECT_REACH;
    }

    private static void seedTransect(BitSet river, int[] limits, int width, int z, int x,
                                     int dz, int dx, int reach, int bank) {
        for (int step = 0; step < reach; step++) {
            int nz = z + dz, nx = x + dx;
            if (dz != 0 && dx != 0) {
                int horizontal = z * width + nx, vertical = nz * width + x;
                if (river.get(horizontal)) offer(limits, horizontal, bank);
                if (river.get(vertical)) offer(limits, vertical, bank);
            }
            z = nz;
            x = nx;
            offer(limits, z * width + x, bank);
        }
    }

    private static void offer(int[] limits, int i, int value) {
        limits[i] = Math.min(limits[i], value);
    }

    public static void lowerSources(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY) {
        // Classify against the unmodified plan, so the order of lowering cannot affect nearby columns.
        for (int z = 1; z < tile.height - 1; z++) for (int x = 1; x < tile.width - 1; x++) {
            int water = tile.waterY[z][x];
            if (water <= SEA_SURFACE_Y || tile.isLake[z][x] || tile.nearMouth[z][x] || tile.coastalLink[z][x]
                    || (tile.downstreamX[z][x] == 0 && tile.downstreamZ[z][x] == 0)) continue;
            tile.loweredSources[z][x] = lowDryBank(tile, heightmap, groundY, z - 1, x, water)
                    || lowDryBank(tile, heightmap, groundY, z + 1, x, water)
                    || lowDryBank(tile, heightmap, groundY, z, x - 1, water)
                    || lowDryBank(tile, heightmap, groundY, z, x + 1, water);
        }
        for (int z = 1; z < tile.height - 1; z++) for (int x = 1; x < tile.width - 1; x++) {
            if (!tile.loweredSources[z][x]) continue;
            int bed = ground(tile, heightmap, groundY, z, x);
            tile.waterY[z][x]--;
            tile.surfaceY[z][x] = (short) Math.min(bed - 1, tile.waterY[z][x] - 1);
        }
    }

    private static boolean lowDryBank(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY,
                                      int z, int x, int water) {
        int bank = ground(tile, heightmap, groundY, z, x);
        return !tile.isLake[z][x] && tile.waterY[z][x] == OrogenyWaterTile.NONE && bank >= SEA_SURFACE_Y && bank < water;
    }

    private static int ground(OrogenyWaterTile tile, short[][] heightmap, IntUnaryOperator groundY, int z, int x) {
        short surface = tile.surfaceY[z][x];
        return surface == OrogenyWaterTile.NONE ? groundY.applyAsInt(heightmap[z][x]) : surface;
    }
}
