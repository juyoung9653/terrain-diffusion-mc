package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.HashSet;
import java.util.Set;

public final class RegionalLandformsTest {
    private static final long SEED = -1635832351298970580L;

    public static void main(String[] args) {
        for (int scale = 1; scale <= 6; scale++) checkScale(scale);
        System.out.println("PASS regional chambers, lithologic passages, roof, crop ownership, seeded scree/strata and real-water coastal topology at six scales");
    }

    private static void checkScale(int scale) {
        var model = new RegionalLandforms(SEED, scale, 63, 1);
        var other = new RegionalLandforms(SEED ^ (1L << 43), scale, 63, 1);
        RegionalLandforms.Terrain mountain = terrain(0, true);
        Set<RegionalLandforms.Shape> mountains = new HashSet<>();
        for (int z = -736; z < 416; z += 16) for (int x = -736; x < 416; x += 16)
            mountains.addAll(model.shapes(mountain, x, z, true, false));
        require(mountains.stream().anyMatch(s -> s.kind() == RegionalLandforms.Kind.PASSAGE), "no lithologic tunnels");
        require(mountains.stream().anyMatch(s -> s.kind() == RegionalLandforms.Kind.MOUNTAIN), "no noise chambers");
        int crossed = 0;
        for (var s : mountains) {
            require(s.contains(s.x(), s.y(), s.z(), 235), "room/tunnel has no center");
            require(!s.contains(s.x(), s.y(), s.z(), s.y() + s.roof() - 1), "cut through mountain roof");
            require(!s.contains(s.x() + 75, s.y(), s.z(), 235), "unbounded chamber");
            int x0 = Math.floorDiv(s.x(), 16) * 16, z0 = Math.floorDiv(s.z(), 16) * 16;
            require(!other.shapes(mountain, x0, z0, true, false).contains(s), "world seed repeats owner");
            if (s.kind() == RegionalLandforms.Kind.PASSAGE) {
                int ax = s.x() + (int) Math.round(s.dx() * s.length() * .59);
                int az = s.z() + (int) Math.round(s.dz() * s.length() * .59);
                require(s.contains(ax, s.y(), az, 235), "connector misses rock-selected room");
            }
            for (int z = s.z() - 36; z <= s.z() + 36; z += 3) for (int x = s.x() - 36; x <= s.x() + 36; x += 3) {
                if (!s.contains(x, s.y(), z, 235)) continue;
                int cx = Math.floorDiv(x, 16) * 16, cz = Math.floorDiv(z, 16) * 16;
                if (cx == x0 && cz == z0) continue;
                require(model.shapes(mountain, cx, cz, true, false).contains(s), "adjacent chunk missed owner");
                crossed++;
            }
        }
        require(crossed > 0, "no negative-coordinate seam samples");
        int caves = 0, arches = 0, dryShore = 0, talus = 0, bands = 0;
        for (int z = -960; z < 960; z += 16) for (int x = -16; x < 64; x += 16) {
            for (var s : model.shapes(terrain(1, true), x, z, false, true)) {
                require(s.kind() == RegionalLandforms.Kind.SEA_CAVE, "one-sided cliff was treated as arch");
                caves++;
            }
            for (var s : model.shapes(terrain(2, true), x, z, false, true)) {
                require(s.kind() == RegionalLandforms.Kind.SEA_ARCH, "headland with two visible mouths lost connection");
                require(s.contains(s.x(), 65, s.z(), 88), "sealed arch");
                require(!s.contains(s.x(), 62, s.z(), 88), "punctured submerged floor");
                require(!s.contains(s.x(), 65, s.z(), 68), "thin bridge");
                require(!s.contains(s.x() - (int) s.dz() * (s.width() + 2), 65,
                        s.z() + (int) s.dx() * (s.width() + 2), 88), "erased bearing");
                arches++;
            }
            dryShore += model.shapes(terrain(2, false), x, z, false, true).size();
            require(!model.talus(x, z, 2, 0), "flatland scree");
            if (model.talus(x, z, 7, 1)) talus++;
            for (int y = 95; y < 125; y++) if (model.band(x, y, z) != 0) bands++;
        }
        require(caves > 0 && arches > 0 && dryShore == 0 && talus > 0 && bands > 0,
                "missing examples at scale " + scale + ": caves=" + caves + " arches=" + arches + " dry=" + dryShore);
    }

    private static RegionalLandforms.Terrain terrain(int form, boolean ocean) {
        return new RegionalLandforms.Terrain() {
            public int ground(int x, int z) {
                return switch (form) {
                    case 1 -> x >= 27 ? 88 : 45;
                    case 2 -> Math.abs(x - 27) <= 5 ? 88 : 45;
                    default -> 235;
                };
            }
            public boolean oceanWater(int x, int z) { return ocean && ground(x, z) < 62; }
        };
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
