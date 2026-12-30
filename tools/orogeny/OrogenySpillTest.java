package com.github.xandergos.terraindiffusionmc.hydrology;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Static channel geometry before fluid ticks. An open face is not an observed spill. */
public final class OrogenySpillTest {
    private static final int WATER = 80, BED = 77, HALO = 32;

    private record Reach(OrogenyWaterTile tile, short[][] heights) {
        void lower() { OrogenySpillPolicy.lowerSources(tile, heights, h -> h); }

        int ground(int x, int z) {
            short bed = tile.surfaceY[z][x];
            return bed == NONE ? heights[z][x] : bed;
        }
    }

    // A straight river runs south through Z=-1/0. Its west edge uses explicit bank
    // blocks and its east edge uses the input heightmap. Both have equal height.
    private static Reach reach(int width, int drop, int firstZ, int length) {
        int radius = width / 2;
        var t = new OrogenyWaterTile(-radius - HALO, firstZ - HALO, width + 2 * HALO, length + 2 * HALO);
        short[][] heights = new short[t.height][t.width];
        for (int z = 0; z < t.height; z++) {
            java.util.Arrays.fill(heights[z], (short) (WATER - drop));
            heights[z][HALO - 1] = WATER + 1;
            t.surfaceY[z][HALO - 1] = (short) (WATER - drop);
            for (int x = HALO; x < HALO + width; x++) {
                t.surfaceY[z][x] = BED;
                t.waterY[z][x] = WATER;
                t.downstreamZ[z][x] = 1;
            }
        }
        return new Reach(t, heights);
    }

    // Count every source-block face exposed to air over the original dry bank.
    // Water-to-water interfaces and gaps above another river column are separate.
    private static int outside(Reach r, int x, int z) {
        int faces = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (Math.abs(dx) + Math.abs(dz) != 1 || r.tile.waterY[z + dz][x + dx] != NONE) continue;
            int blocked = Math.max(r.ground(x, z), r.ground(x + dx, z + dz));
            faces += Math.max(0, r.tile.waterY[z][x] - blocked);
        }
        return faces;
    }

    private static void compare(int width, int drop) {
        var a = reach(width, drop, -16, 32);
        var b = reach(width, drop, -16, 32);
        b.lower();
        int moved = 0, outsideA = 0, outsideB = 0, inwardGaps = 0;
        int unsealedA = 0, unsealedB = 0;
        for (int z = HALO; z < HALO + 32; z++) {
            for (int x = HALO - 1; x <= HALO + width; x++) {
                boolean wet = a.tile.waterY[z][x] != NONE;
                boolean edge = x == HALO || x == HALO + width - 1;
                int delta = edge && drop > 0 ? 1 : 0;
                check(a.ground(x, z) - b.ground(x, z) == delta, "bed or bank changed incorrectly");
                check(a.tile.waterY[z][x] - b.tile.waterY[z][x] == delta, "water level");
                check(b.tile.loweredSources[z][x] == (delta == 1), "lowered flag");
                check(b.tile.originalWaterY(b.tile.minX + x, b.tile.minZ + z) == a.tile.waterY[z][x], "original");
                if (!wet) continue;
                check(b.tile.waterY[z][x] - b.ground(x, z) == WATER - BED, "depth");
                moved += delta;
                int before = outside(a, x, z), after = outside(b, x, z);
                outsideA += before;
                outsideB += after;
                // For this straight reach every dry flank has exactly one wet neighbour.
                // Model only the final seal rule of OrogenyRiverWaterPlacer: it fills
                // exposed air beside unchanged columns and skips lowered ones.
                if (a.tile.loweredSources[z][x]) unsealedA += before;
                if (b.tile.loweredSources[z][x]) unsealedB += after;
                if (delta == 1 && (b.tile.waterY[z][x - 1] == WATER || b.tile.waterY[z][x + 1] == WATER))
                    inwardGaps++;
            }
        }
        check(moved == (drop == 0 ? 0 : 32 * Math.min(width, 2)), "moved columns");
        check(outsideA == 64 * drop && outsideB == 64 * Math.max(0, drop - 1), "open faces");
        check(unsealedA == 0 && unsealedB == (drop == 2 ? 64 : 0), "remaining after modeled seal");
        check(inwardGaps == (width > 1 && drop > 0 ? 64 : 0), "refill opportunities");
        System.out.printf("width=%d drop=%d moved=%d raw=%d->%d modeledUnsealed=%d->%d higherWetNeighbors=%d%n",
                width, drop, moved, outsideA, outsideB, unsealedA, unsealedB, inwardGaps);
    }

    private static Reach patterned(int first, int length, boolean mirror) {
        var r = reach(3, 0, first, length);
        var t = r.tile;
        for (int z = 0; z < t.height; z++) {
            int world = t.minZ + z;
            int k = mirror ? -1 - world : world;
            t.surfaceY[z][HALO - 1] = (short) (WATER - Math.floorMod(k, 3));
            r.heights[z][HALO + 3] = (short) (WATER - Math.floorMod(k + 1, 3));
            if (mirror) for (int x = HALO; x < HALO + 3; x++) t.downstreamZ[z][x] = -1;
        }
        r.lower();
        return r;
    }

    private static void seamAndOrder() {
        var whole = patterned(-16, 32, false).tile;
        var mirrored = patterned(-16, 32, true).tile;
        // Generate the downstream chunk first, both with independent halos.
        var south = patterned(0, 16, false).tile;
        var north = patterned(-16, 16, false).tile;
        for (int z = -16; z < 16; z++) for (int x = HALO; x < HALO + 3; x++) {
            var chunk = z < 0 ? north : south;
            int a = z - whole.minZ, b = z - chunk.minZ, c = -1 - z - mirrored.minZ;
            check(whole.waterY[a][x] == chunk.waterY[b][x] && whole.surfaceY[a][x] == chunk.surfaceY[b][x]
                    && whole.loweredSources[a][x] == chunk.loweredSources[b][x], "chunk seam");
            check(whole.waterY[a][x] == mirrored.waterY[c][x] && whole.surfaceY[a][x] == mirrored.surfaceY[c][x]
                    && whole.loweredSources[a][x] == mirrored.loweredSources[c][x], "reverse scan");
        }
    }

    private static void exclusions() {
        var r = reach(1, 1, 0, 8);
        var t = r.tile;
        t.nearMouth[HALO][HALO] = true;
        t.isLake[HALO + 1][HALO] = true;
        t.coastalLink[HALO + 2][HALO] = true;
        t.downstreamZ[HALO + 3][HALO] = 0;
        t.surfaceY[HALO + 4][HALO - 1] = r.heights[HALO + 4][HALO + 1] = 61;
        r.lower();
        for (int z = HALO; z < HALO + 5; z++)
            check(t.waterY[z][HALO] == WATER && t.surfaceY[z][HALO] == BED
                    && !t.loweredSources[z][HALO], "excluded cell " + z);
        check(t.loweredSources[HALO + 5][HALO], "control cell");
    }

    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        for (int width : new int[]{1, 3, 17}) for (int drop = 0; drop <= 2; drop++) compare(width, drop);
        exclusions();
        seamAndOrder();
        System.out.println("Orogeny spill geometry passed");
    }
}
