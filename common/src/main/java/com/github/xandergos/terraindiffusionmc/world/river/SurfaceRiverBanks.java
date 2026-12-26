package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureRiverView;
import java.util.Arrays;
import java.util.LinkedHashMap;

/** Nearest planned wet block, including local cut limits, variable widths and junctions. */
final class SurfaceRiverBanks {
    @FunctionalInterface
    interface Lookup { SurfaceRiverAtlas.Core at(int x, int z); }

    private static final int RADIUS = 128, SIDE = RADIUS / 8 + 1, LIMIT = 1024;
    private static final int[][] ORDERS = new int[256][];
    static {
        for (int i = 0; i < ORDERS.length; i++) ORDERS[i] = order(i & 15, i >> 4);
    }
    private final LinkedHashMap<Long, long[]> wet = new LinkedHashMap<>(LIMIT, .75f, true);
    private final Lookup lookup;

    SurfaceRiverBanks(Lookup lookup) { this.lookup = lookup; }

    private long[] mask(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        synchronized (wet) {
            long[] found = wet.get(key);
            if (found != null) return found;
        }
        // Lookup may defer this attempt. Never hold the cache lock or insert a dry
        // sentinel while a plan is unavailable.
        var core = lookup.at(cx << 4, cz << 4);
        long[] bits = new long[4];
        if (core.plan().touchesChunk(cx, cz)) {
            for (int i = 0; i < 256; i++) {
                var column = core.column((cx << 4) + (i & 15), (cz << 4) + (i >> 4));
                if (column.active() && column.waterY() > column.groundY()) bits[i >> 6] |= 1L << (i & 63);
            }
        }
        synchronized (wet) {
            wet.put(key, bits);
            if (wet.size() > LIMIT) wet.pollFirstEntry();
        }
        return bits;
    }

    private static int[] order(int x, int z) {
        int minX = (x - RADIUS) >> 4, minZ = (z - RADIUS) >> 4;
        int[] order = new int[SIDE * SIDE];
        int count = 0;
        for (int i = 0; i < order.length; i++) {
            int x0 = (minX + i % SIDE) << 4, z0 = (minZ + i / SIDE) << 4;
            int dx = x - Math.clamp(x, x0, x0 + 15), dz = z - Math.clamp(z, z0, z0 + 15);
            int d = dx * dx + dz * dz;
            if (d <= RADIUS * RADIUS) order[count++] = (d << 9) | i;
        }
        Arrays.sort(order, 0, count);
        return Arrays.copyOf(order, count);
    }

    StructureRiverView.Bank nearest(int x, int z) {
        int[] order = ORDERS[((z & 15) << 4) | (x & 15)];
        int minX = (x - RADIUS) >> 4, minZ = (z - RADIUS) >> 4;
        int best = RADIUS * RADIUS, tie = Integer.MAX_VALUE, bx = 0, bz = 0;
        for (int k = 0; k < order.length && (order[k] >> 9) <= best; k++) {
            int i = order[k] & 511, cx = minX + i % SIDE, cz = minZ + i / SIDE;
            long[] bits = mask(cx, cz);
            for (int part = 0; part < bits.length; part++) for (long word = bits[part]; word != 0; word &= word - 1) {
                int local = 64 * part + Long.numberOfTrailingZeros(word);
                int px = (cx << 4) + (local & 15), pz = (cz << 4) + (local >> 4);
                int d = (x - px) * (x - px) + (z - pz) * (z - pz);
                int index = (i << 8) | local; // retain the original chunk/column traversal for equal distances
                if (d > best || d == best && index >= tie) continue;
                best = d;
                tie = index;
                bx = px;
                bz = pz;
            }
        }
        if (tie == Integer.MAX_VALUE) return StructureRiverView.NO_BANK;
        return new StructureRiverView.Bank(Math.sqrt(best), lookup.at(bx, bz).column(bx, bz).waterY());
    }
}
