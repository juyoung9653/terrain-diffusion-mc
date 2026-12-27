package com.github.xandergos.terraindiffusionmc.world;

import java.util.HashSet;
import java.util.Set;
import static com.github.xandergos.terraindiffusionmc.world.TerrainFindSearch.*;
import static com.github.xandergos.terraindiffusionmc.world.TerrainFindSearch.Kind.*;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

public final class TerrainFindTest {
    public static void main(String[] args) {
        var area = new Area(-100, -200, 100, -150, 500, -500, 500);
        assert area.contains(-20, -140) && !area.contains(-20, -139);
        assert !area.contains(-151, -200) && area.contains(-150, -200);
        var edge = new Area(29_999_000, 0, 16_384, -29_999_984, 29_999_983, -100, 100);
        assert !edge.contains(-29_999_000, 0) && !edge.contains(29_999_984, 0);
        assert edge.contains(29_999_983, 0);

        Heights peak = (x, z) -> 170 - Math.max(Math.abs(x), Math.abs(z));
        Heights crest = (x, z) -> 170 - Math.abs(z);
        Heights trough = (x, z) -> 105 + Math.abs(x);
        Heights wall = (x, z) -> x < 3 ? 140 : 115;
        Heights flat = (x, z) -> 92;
        Heights shore = (x, z) -> z < 0 ? 66 : 59;
        for (int scale : new int[]{1, 2, 6}) {
            assert shape(PEAK, peak, 0, 0, scale) > 0 && shape(PEAK, crest, 0, 0, scale) == 0;
            assert shape(RIDGE, crest, 0, 0, scale) > 0 && shape(RIDGE, trough, 0, 0, scale) == 0;
            assert shape(VALLEY, trough, 0, 0, scale) > 0 && shape(VALLEY, crest, 0, 0, scale) == 0;
            assert shape(CLIFF, wall, 0, 0, scale) > 0 && shape(CLIFF, flat, 0, 0, scale) == 0;
            assert shape(PLAIN, flat, 0, 0, scale) > 0 && shape(PLAIN, peak, 0, 0, scale) == 0;
            assert shape(COAST, shore, -1, -1, scale) > 0 && shape(COAST, shore, -1, 0, scale) == 0;
            assert shape(COAST, wall, 0, 0, scale) == 0;
            assert shape(PLAIN, (x, z) -> z > 0 ? UNKNOWN : 92, 0, 0, scale) == 0;
        }

        // Signed square-root channels, measured at the centre of a negative cell.
        float[] raw = new float[7 * 9];
        for (int i = 0; i < 9; i++) {
            raw[i] = -20;
            raw[9 + i] = -40;
            raw[6 * 9 + i] = 2;
        }
        assert coarse(raw, -2, -2, 3, 3, 16, -8, -8, 0) == -100;
        assert coarse(raw, -2, -2, 3, 3, 16, -8, -8, 1) == -400;
        raw[6 * 9 + 4] = 0;
        assert Float.isNaN(coarse(raw, -2, -2, 3, 3, 16, -8, -8, 0));
        assert hint(ICE_CAVE, 350, 100, -8, 700) > hint(ICE_CAVE, 350, 100, 18, 700);
        assert hint(SALT_CAVE, 350, 100, 12, 200) > hint(SALT_CAVE, 350, 100, 12, 1600);
        assert hint(GLOW_CAVE, 350, 100, 12, 200) < hint(GLOW_CAVE, 350, 100, 12, 1600);
        assert broadCandidate(COAST, 20, -50) && !broadCandidate(COAST, 600, 500);
        assert !broadCandidate(PEAK, 1000, 997);
        var minerals = new HashSet<Integer>();
        for (Kind k : Kind.values()) {
            if (k.cave() || k == LAKE) assert !broadCandidate(k, 1000, 75);
            if (k.mineral != 0) minerals.add(k.mineral);
        }
        assert minerals.equals(Set.of(ICE, GLOW, SALT, GYPSUM, SULFUR));
        System.out.println("PASS terrain shapes, negative cells, radius, border, five cave types and fallback exclusions");
    }
}
