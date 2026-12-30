package com.github.xandergos.terraindiffusionmc.hydrology;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Checks fitted beds and dry banks with identical uncarved input terrain and independent halos. */
public final class BankFitTest {
    private static final short WATER = 80, BED = 77, PLAIN = 81;
    private static final int HALO = OrogenySpillPolicy.FITTED_BANK_HALO;

    private record Reach(OrogenyWaterTile tile, short[][] ground) {
        int x(int worldX) { return worldX - tile.minX; }
        int z(int worldZ) { return worldZ - tile.minZ; }
        int ground(int worldX, int worldZ) {
            short surface = tile.surfaceY[z(worldZ)][x(worldX)];
            return surface == NONE ? ground[z(worldZ)][x(worldX)] : surface;
        }
        int water(int worldX, int worldZ) { return tile.waterY[z(worldZ)][x(worldX)]; }
        int seal(int dryX, int worldZ, int wetX) {
            return OrogenySpillPolicy.bankSealTop(tile, z(worldZ), x(dryX), z(worldZ), x(wetX));
        }
        void fit() { OrogenySpillPolicy.fitBanks(tile, ground, value -> value); }
        void plains() { OrogenySpillPolicy.fitPlains(tile, ground, value -> value); }
    }

    private static Reach reach(int channelWidth, int left, int north, int width, int height, int bankDrop) {
        var tile = new OrogenyWaterTile(left - HALO, north - HALO, width + 2 * HALO, height + 2 * HALO);
        var ground = new short[tile.height][tile.width];
        int west = -(channelWidth / 2), east = west + channelWidth - 1;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            int worldX = tile.minX + x, worldZ = tile.minZ + z;
            ground[z][x] = PLAIN;
            if (worldX == west - 1 && worldZ == 0) ground[z][x] = (short) (WATER - bankDrop);
            if (worldX < west || worldX > east) continue;
            tile.surfaceY[z][x] = BED;
            tile.waterY[z][x] = WATER;
            tile.downstreamZ[z][x] = 1;
            tile.channelWidth[z][x] = channelWidth;
        }
        return new Reach(tile, ground);
    }

    private static void channelAndBanks(int width) {
        int west = -(width / 2), east = west + width - 1;
        var r = reach(width, -16, -16, 32, 32, 4);
        check(r.seal(west - 1, 0, west) == WATER, "original containment");
        r.fit();
        r.fit();
        for (int x = west; x <= east; x++) {
            check(r.water(x, 0) == 76 && r.ground(x, 0) == 73, "full transect, matching depth");
            check(r.tile.originalWaterY(x, 0) == WATER, "original surface survives fitting");
        }
        for (int distance = 1; distance <= 7; distance++) {
            check(r.water(west, distance) == 76 && r.water(west, -distance) == 76, "seven-block flat buffer");
        }
        check(r.water(west, 8) == 77 && r.water(west, 12) == 79 && r.water(west, 15) == WATER,
                "gradual return to original water");
        check(r.ground(west - 1, 0) == 76 && r.seal(west - 1, 0, west) == 76, "no raised low bank");
        for (int distance = 1; distance <= 4; distance++) {
            check(r.ground(east + distance, 0) == r.water(east, 0) + distance, "sloped dry bank");
            check(r.ground[r.z(0)][r.x(east + distance)] == PLAIN, "immutable source terrain");
        }
        check(r.ground(east + 5, 0) == PLAIN && r.ground(east + 1, 16) == PLAIN, "undisturbed plain");
    }

    private static void protectedAndDeep() {
        var deep = reach(3, -16, -16, 32, 32, 6);
        deep.ground[deep.z(0)][deep.x(2)] = PLAIN + 5;
        deep.fit();
        check(deep.water(-1, 0) == 76 && deep.seal(-2, 0, -1) == 76 && deep.ground(-2, 0) == 74,
                "deep cut limited to four blocks; residual containment only");
        check(deep.ground(2, 0) == PLAIN + 5, "existing cliff not graded");

        var protectedReach = reach(3, -16, -16, 32, 32, 4);
        var tile = protectedReach.tile;
        int row = protectedReach.z(0), west = protectedReach.x(-1), middle = protectedReach.x(0);
        tile.nearMouth[row][west] = true;
        tile.isLake[row][middle] = true;
        tile.coastalLink[row][middle + 1] = true;
        protectedReach.fit();
        for (int x = -1; x <= 1; x++) check(protectedReach.water(x, 0) == WATER, "protected water height");
        check(protectedReach.seal(-2, 0, -1) == WATER, "existing mouth containment");
        check(protectedReach.ground(2, 0) == PLAIN, "coast bank unchanged");

        var wide = reach(33, -32, -16, 64, 32, 4);
        wide.fit();
        check(wide.water(-16, 0) == 76 && wide.water(0, 0) == 76 && wide.water(16, 0) == 76,
                "wide channel remains fitted across its full width");
        check(wide.seal(-17, 7, -16) == 79 && wide.ground(17, 7) == 79,
                "higher approach water keeps the old seal or crest at the buffer edge");

        var tooWide = reach(45, -32, -16, 64, 32, 4);
        tooWide.fit();
        check(tooWide.water(-22, 0) == WATER && tooWide.water(22, 0) == WATER
                && tooWide.seal(-23, 0, -22) == WATER, "unbounded fitting falls back to the original reach");
    }

    private static void sameHalo() {
        for (int width : new int[]{3, 17, 29}) {
            var whole = reach(width, -16, -16, 32, 32, 4);
            whole.fit();
            for (int z0 : new int[]{-16, 0}) for (int x0 : new int[]{-16, 0}) {
                var chunk = reach(width, x0, z0, 16, 16, 4);
                chunk.fit();
                for (int z = z0; z < z0 + 16; z++) for (int x = x0; x < x0 + 16; x++) {
                    check(whole.water(x, z) == chunk.water(x, z) && whole.ground(x, z) == chunk.ground(x, z),
                            "same geometry with independent fitted-bank halos");
                }
            }
        }
    }

    private static void separateWaterways() {
        var r = reach(3, -16, -16, 32, 32, 4);
        for (int x : new int[]{-4, 4}) {
            int column = r.x(x);
            for (int z = 0; z < r.tile.height; z++) {
                r.tile.waterY[z][column] = WATER;
                r.tile.surfaceY[z][column] = BED;
                r.tile.downstreamZ[z][column] = 1;
                r.tile.channelWidth[z][column] = 1;
            }
        }
        r.fit();
        check(r.seal(-2, 0, -1) == 76, "separate stream does not raise the seal");
        check(r.ground(2, 0) == 77 && r.ground(3, 0) == PLAIN, "grade follows its own stream and keeps the divider");
        check(r.water(-4, 0) == WATER && r.water(4, 0) == WATER, "independent streams retain their water");
    }

    private static Reach flatPlain(int width, int left, int north, int spanX, int spanZ, int donorCut, boolean lowSide) {
        var r = reach(width, left, north, spanX, spanZ, 0);
        int west = -(width / 2), east = west + width - 1;
        for (int z = 0; z < r.tile.height; z++) for (int x = 0; x < r.tile.width; x++) {
            int worldX = r.tile.minX + x, worldZ = r.tile.minZ + z;
            r.ground[z][x] = WATER;
            if (worldX >= west && worldX <= east) {
                r.tile.waterY[z][x] = (short) (WATER - donorCut);
                r.tile.surfaceY[z][x] = (short) (BED - donorCut);
            } else if (donorCut > 0 && (worldX == west - 1 || worldX == east + 1)) {
                r.tile.surfaceY[z][x] = (short) (WATER - donorCut);
            }
            if (lowSide && worldX < west && worldX >= west - 4) r.ground[z][x] = WATER - 2;
            if (!lowSide && worldX == west - 1 && worldZ == 0) r.ground[z][x] = WATER - 2;
        }
        return r;
    }

    private static void plainFitting() {
        var restored = flatPlain(3, -16, -16, 32, 32, 3, false);
        restored.plains();
        for (int x = -1; x <= 1; x++) {
            check(restored.water(x, 0) == WATER && restored.ground(x, 0) == BED, "overcut channel recovered");
            check(restored.tile.originalWaterY(x, 0) == WATER - 3, "original donor water level after recovery");
            check(restored.tile.bankDrop(restored.z(0), restored.x(x)) == -3, "signed adjustment");
        }
        check(restored.ground(-2, 0) == WATER && restored.ground(2, 0) == WATER, "isolated hole and old dry bank restored");
        check(restored.ground[restored.z(0)][restored.x(-2)] == WATER - 2, "host ground still immutable");

        var broad = flatPlain(25, -32, -16, 64, 32, 0, true);
        broad.plains();
        check(broad.water(0, 0) == WATER - 1 && broad.water(-12, 0) == WATER - 1
                && broad.water(12, 0) == WATER - 1, "wide plain keeps the water one below the high bank");
        check(broad.ground(-13, 0) == WATER - 1 && broad.ground(-14, 0) == WATER - 2
                && broad.ground(13, 0) == WATER, "only the low shore needs a one-block shoulder");
        check(broad.seal(-13, 0, -12) <= broad.ground(-13, 0), "no extra wall above the shoulder");

        for (int depth : new int[]{2, 3, 4}) {
            var notch = flatPlain(33, -32, -16, 64, 32, 0, false);
            for (int x = -17; x >= -23; x--) notch.ground[notch.z(0)][notch.x(x)] = (short) (WATER - depth);
            notch.plains();
            int expectedWater = depth <= 3 ? WATER : WATER - depth;
            for (int x = -16; x <= 16; x++) check(notch.water(x, 0) == expectedWater, "same water across a narrow notch");
            for (int distance = 0; distance <= depth; distance++) {
                int expectedBank = depth <= 3 ? WATER - distance : WATER - depth;
                int actualBank = notch.ground(-17 - distance, 0);
                check(actualBank == expectedBank, "notch depth " + depth + ", distance " + distance
                        + ": expected " + expectedBank + " but got " + actualBank);
            }
        }
    }

    private static void samePlainHalo() {
        for (boolean lowSide : new boolean[]{false, true}) {
            var whole = flatPlain(25, -16, -16, 32, 32, 2, lowSide);
            whole.plains();
            for (int z0 : new int[]{-16, 0}) for (int x0 : new int[]{-16, 0}) {
                var chunk = flatPlain(25, x0, z0, 16, 16, 2, lowSide);
                chunk.plains();
                for (int z = z0; z < z0 + 16; z++) for (int x = x0; x < x0 + 16; x++) {
                    check(whole.water(x, z) == chunk.water(x, z) && whole.ground(x, z) == chunk.ground(x, z),
                            "same flat reach with independent 64-block halos");
                    check(whole.tile.plainsAdjusted(whole.z(z), whole.x(x))
                            == chunk.tile.plainsAdjusted(chunk.z(z), chunk.x(x)), "same selected plain reach");
                }
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        for (int width : new int[]{1, 3, 17}) channelAndBanks(width);
        protectedAndDeep();
        sameHalo();
        separateWaterways();
        plainFitting();
        samePlainHalo();
        System.out.println("Fitted Orogeny banks passed");
    }
}
