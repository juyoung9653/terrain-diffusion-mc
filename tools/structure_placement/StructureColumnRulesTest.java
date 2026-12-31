package com.github.xandergos.terraindiffusionmc.world.structure;

/** Compare the shortcut with descending block scans in the supported TD noise column. */
public final class StructureColumnRulesTest {
    private static final int AIR = 0, STONE = 1, FLUID = 2;
    private static int heights, windows, deferred;

    private static int block(int y, int top, int level, boolean river) {
        if (top - y > 0) return STONE;
        if (y < 63 || (!river && level > 63 && y >= level - 3 && y < level)) return FLUID;
        return AIR;
    }

    private static void compare(StructureColumnRules rules, int top, int level, boolean river) {
        var pair = rules.heights(top, level);
        if (pair == null) {
            if (top > rules.minY() && top <= rules.maxY() && top != 0 && level <= Math.max(63, top))
                throw new AssertionError("Unexpected native scan for top=" + top + " level=" + level);
            deferred++;
            return;
        }
        if (top <= rules.minY() || top > rules.maxY() || top == 0 || (level > 63 && level > top))
            throw new AssertionError("Unsafe shortcut for top=" + top + " level=" + level);
        int surface = rules.minY() - 1, floor = surface;
        for (int y = rules.maxY() - 1; y >= rules.minY(); y--) {
            int state = block(y, top, level, river);
            if (state != AIR && surface < rules.minY()) surface = y;
            if (state == STONE) {
                floor = y;
                break;
            }
        }
        if (pair.oceanFloor() != floor || pair.worldSurface() != surface)
            throw new AssertionError("Height mismatch for top=" + top + " level=" + level);
        heights++;
        for (int cut : new int[] {0, 1, 4, 32, 128}) {
            for (int fill : new int[] {0, 1, 4, 32}) {
                int low = floor - cut - 1, high = floor + fill;
                boolean safe = floor == surface && low >= rules.minY() && high < rules.maxY();
                for (int y = low; safe && y <= high; y++)
                    safe = block(y, top, level, river) == (y <= floor ? STONE : AIR);
                if (rules.drySupport(floor, surface, cut, fill) != safe)
                    throw new AssertionError("Support mismatch for top=" + top + " cut=" + cut + " fill=" + fill);
                windows++;
            }
        }
    }

    public static void main(String[] args) {
        for (int max : new int[] {320, 1968}) {
            var rules = new StructureColumnRules(-64, max);
            for (int top = -65; top <= max + 1; top++) {
                for (int level : new int[] {0, 62, 63, 64, top - 1, top, top + 1, top + 3, max + 1}) {
                    compare(rules, top, level, false);
                    compare(rules, top, level, true);
                }
            }
            if (rules.drySupport(61, 61, 0, 0) || rules.drySupport(62, 62, Integer.MAX_VALUE, 0)
                    || rules.drySupport(62, 62, 0, Integer.MAX_VALUE))
                throw new AssertionError("Invalid support range");
        }
        System.out.println("PASS StructureColumnRulesTest heights=" + heights
                + " supportWindows=" + windows + " nativeFallbacks=" + deferred);
    }
}
