package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.BitSet;

/** Fit the water level to low banks while keeping Orogeny's entire bed submerged. */
final class OrogenySpillPolicy {
    private static final int SEA_SURFACE_Y = 62;
    private static final int MAX_CUT = 4;
    private static final int TRANSECT_REACH = 42;
    private static final int STILL_WATER_BUFFER = 7;
    private static final int TAPER_RUN = 7;
    private static final int NO_LIMIT = Integer.MAX_VALUE;

    private OrogenySpillPolicy() {}

    static void fitLevel(OrogenyWaterTile tile, short[][] ground, short[] targets) {
        int width = tile.width, height = tile.height, area = width * height;
        BitSet river = new BitSet(area);
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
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
            int bank = minDryBank(tile, ground, z, x, water);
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
            int water = tile.waterY[z][x];
            if (limits[i] >= water) continue;
            int adjusted = Math.max(Math.max(SEA_SURFACE_Y, water - MAX_CUT), limits[i]);
            targets[i] = (short) Math.max(targets[i], adjusted);
        }
    }

    private static int minDryBank(OrogenyWaterTile tile, short[][] ground, int z, int x, int water) {
        int limit = water;
        limit = Math.min(limit, dryBankLimit(tile, ground, z - 1, x, water));
        limit = Math.min(limit, dryBankLimit(tile, ground, z + 1, x, water));
        limit = Math.min(limit, dryBankLimit(tile, ground, z, x - 1, water));
        return Math.min(limit, dryBankLimit(tile, ground, z, x + 1, water));
    }

    private static int dryBankLimit(OrogenyWaterTile tile, short[][] ground, int z, int x, int water) {
        int bank = ground[z][x];
        return bank >= SEA_SURFACE_Y && bank < water && tile.waterY[z][x] == OrogenyWaterTile.NONE
                && !protectedWater(tile, z, x) ? Math.max(bank, water - MAX_CUT) : water;
    }

    static boolean protectedWater(OrogenyWaterTile tile, int z, int x) {
        return tile.isLake[z][x] || tile.nearMouth[z][x];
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
}
