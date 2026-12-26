package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;

/** Height and site rules shared by real starts and speculative assembly. */
final class SurfaceRiverStructureRules {
    private static final int BANK_RESERVE = 24;
    private static final int NEAR_BANK = 128;
    private static final int FREEBOARD = 2;
    private static final int BANK_DETAIL = 2;
    // The river supports its liner up to twice the world scale below the seal, at most 12 blocks.
    private static final int LINER_ANCHOR = 12;

    private SurfaceRiverStructureRules() { }

    static int bottom(RiverGeometry.Column column) {
        return column.sealY() - LINER_ANCHOR;
    }

    static int top(RiverGeometry.Column column) {
        int grade = wet(column) ? column.waterY() : column.groundY() + BANK_DETAIL;
        return Math.max(column.originalGroundY(), grade);
    }

    static boolean wet(RiverGeometry.Column column) {
        return column.active() && column.waterY() > column.groundY();
    }

    static boolean intersects(RiverGeometry.Column column, int minY, int maxY, boolean followsTerrain) {
        return column.active() && (followsTerrain || (minY <= top(column) && maxY >= bottom(column)));
    }

    static boolean stableBankGrade(RiverGeometry.Column bank, int adjacentGrade, int distance) {
        return !wet(bank) && PlacementGeometry.slope(bank.groundY(), adjacentGrade, distance)
                && PlacementGeometry.slope(bank.groundY() + BANK_DETAIL, adjacentGrade, distance);
    }

    static int landingHeight(int nativeFreeY, int seaLevel, int maxFill, StructureRiverView.Bank bank) {
        if (nativeFreeY <= seaLevel || bank.distance() < 2 || bank.distance() > BANK_RESERVE)
            return nativeFreeY;
        int raise = bank.waterY() + FREEBOARD + 1 - nativeFreeY;
        return raise > 0 && raise <= Math.min(maxFill, FREEBOARD) ? nativeFreeY + raise : nativeFreeY;
    }

    /** Close water loses to dry land; a broad, dry river terrace wins over either. */
    static int villageBand(StructureRiverView rivers, int x, int z) {
        var bank = rivers.bank(x, z);
        if (bank.distance() < BANK_RESERVE) return 2;
        if (bank.distance() > NEAR_BANK) return 1;
        int center = rivers.ground(x, z);
        int west = rivers.ground(x - 12, z), east = rivers.ground(x + 12, z);
        int north = rivers.ground(x, z - 12), south = rivers.ground(x, z + 12);
        int min = Math.min(center, Math.min(Math.min(west, east), Math.min(north, south)));
        int max = Math.max(center, Math.max(Math.max(west, east), Math.max(north, south)));
        return min >= bank.waterY() + FREEBOARD && max - min <= 5 ? 0 : 1;
    }
}
