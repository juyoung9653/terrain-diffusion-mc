package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.HashSet;
import java.util.Set;

public final class ShoreClassifierTest {
    public static void main(String[] args) {
        independentShore();
        for (int profile = 3; profile <= 6; profile++) {
            for (float t : new float[]{-2, -1.5f, -1, 0, 2}) {
                var site = EcologyClassifier.select(0, 0, 0, .04f, t, 360, 0,
                        1, .5f, .04f, 0, 0, 0, true, 0, profile);
                boolean snow = profile == 6 ? t <= -1.5f : t < 0;
                require(site.terrainBiomeId() == (snow ? ShoreClassifier.SNOWY_BEACH : ShoreClassifier.BEACH),
                        "shore climate profile=" + profile + " temperature=" + t);
                require(ShoreClassifier.selectForProfile(0, 0, 0, .4f, t, .72f, 1, .5f, .4f, true, profile)
                        == ShoreClassifier.STONY_SHORE, "rock has priority over climate");
            }
        }
        require(select(20, .05f, 20, .7f, 3, .5f, .05f) == ShoreClassifier.BEACH, "flat warm sand");
        require(select(20, .05f, -5, .7f, 3, .5f, .05f) == ShoreClassifier.SNOWY_BEACH, "cold sand");
        require(select(20, .4f, 20, .7f, 3, .5f, .2f) == ShoreClassifier.STONY_SHORE, "rocky coast");
        short gravel = (short) (TerralithBiomeClassifier.biomeNames()
                .indexOf("terralith:gravel_beach") + 1);
        require(gravel > 0, "gravel biome is in the palette");
        require(select(20, .1f, 10, .7f, 3, .5f, .16f) == ShoreClassifier.BEACH,
                "rolling shore without coarse substrate stays sandy");
        require(select(20, .05f, 8, .7f, 3, .55f, .05f) == ShoreClassifier.BEACH,
                "cool flat shore is not automatically gravel");
        require(select(20, .05f, -5, .7f, 3, .55f, .24f) == ShoreClassifier.SNOWY_BEACH,
                "snow takes precedence over coarse substrate");
        require(select(20, .4f, -5, .7f, 3, .55f, .4f) == ShoreClassifier.STONY_SHORE,
                "rock takes precedence over snow");
        require(select(20, .05f, 20, 1.4f, 3, .3125f, .05f) == 0, "sheltered wet vegetated bank");
        require(select(20, .05f, 20, .7f, 3, 0, .05f) == 0, "small pond has no beach rim");
        require(select(20, .05f, 20, .7f, 24, .5f, .05f) == 0, "no universal 24-block strip");
        require(select(80, .05f, 20, .7f, 1, .5f, .05f) == 0, "no beach high on inland hillside");
        require(select(-1, .05f, 20, .7f, 0, .5f, .05f) == 0, "ocean handled separately");
        var coast = EcologyClassifier.select(0, 0, 20, .1f, 10, 490, 20, 3, .5f, .16f);
        require(coast.terrainBiomeId() == ShoreClassifier.select(0, 0, 20, .1f,
                coast.sample().temperature(), coast.sample().moisture(), 3, .5f, .16f),
                "ecology passes its local shore measurements to the classifier");
        require(EcologyClassifier.select(0, 0, 20, .1f, 10, 490, 20, 3, 0, .16f)
                .terrainBiomeId() == 0, "inland water does not override ecological land");
        int transitions = 0;
        Set<Short> types = new HashSet<>();
        Set<Integer> widths = new HashSet<>();
        short previous = 0;
        for (int x = -8192; x <= 8192; x++) {
            short type = ShoreClassifier.select(x, -257, 10, .05f, 15, .7f, 1, .5f, .24f);
            types.add(type);
            if (x > -8192 && previous != type) transitions++;
            previous = type;
            int width = 0;
            for (int distance = 1; distance <= 24; distance++)
                if (ShoreClassifier.select(x, -257, 10, .05f, 15, .7f, distance, .5f, .24f) != 0) width++;
            widths.add(width);
            require(width > 0 && width < 20, "bounded narrow beach apron");
        }
        require(types.contains(ShoreClassifier.BEACH) && types.contains(gravel), "broad sand/gravel regions");
        require(transitions > 0 && transitions < 100, "no per-column material speckle: " + transitions);
        require(widths.size() >= 3, "variable shore width: " + widths);
        System.out.println("ShoreClassifierTest: PASS (16385-column transect, " + transitions
                + " substrate transitions, widths=" + widths + ")");
    }

    private static void independentShore() {
        var waters = new HashSet<Short>();
        for (int depth : new int[]{1, 200, 201, 2500})
            for (float temperature : new float[]{-9, 1, 10, 19, 26}) {
                var water = EcologyClassifier.select(-173, 291, -depth, .35f, temperature, 500, 0,
                        0, 1, .5f, 0, 0, .5f, true);
                short id = water.terrainBiomeId();
                require(ShoreClassifier.isIndependentOcean(id) && water.sample().biomeId() == 0,
                        "marine cell must retain a dedicated ocean label");
                require((id <= ShoreClassifier.DEEP_FROZEN) == (depth > 200), "shelf depth");
                require(EcologyShowcaseProfile.retainsTerrainBiome(id), "marine showcase identity");
                waters.add(id);
            }
        require(waters.size() == 9 && ShoreClassifier.ocean(-201, 28) == ShoreClassifier.DEEP_LUKEWARM,
                "all nine vanilla oceans, no deep coral shelf");
        var ids = new HashSet<Short>();
        int changes = 0;
        short previous = 0;
        for (int x = -8192; x <= 8192; x++) {
            short exposed = ShoreClassifier.selectForProfile(x, -257, 10, .20f, 15, .7f, 1, .5f, .20f, true);
            ids.add(exposed);
            if (x != -8192 && previous != exposed) changes++;
            previous = exposed;
            for (int distance = 1; distance < 25; distance++) {
                float relief = (x & 7) * .05f, temperature = x % 4 == 0 ? -5 : 12;
                float moisture = (x & 16) != 0 ? 1.3f : .7f;
                short legacy = ShoreClassifier.select(x, -7, 10, .1f, temperature, moisture, distance, .5f, relief);
                short modern = ShoreClassifier.selectForProfile(x, -7, 10, .1f, temperature, moisture, distance, .5f, relief, true);
                require((legacy == 0) == (modern == 0), "do not move wetland/land boundaries");
                require(modern <= 0 && modern >= ShoreClassifier.SHINGLE, "outside TD shore codes");
                require(legacy == ShoreClassifier.selectForProfile(x, -7, 10, .1f, temperature, moisture,
                        distance, .5f, relief, false), "legacy coast output");
            }
        }
        require(ids.equals(Set.of(ShoreClassifier.BEACH, ShoreClassifier.SHINGLE))
                && changes > 0 && changes < 100, "coherent shingle and sand");
        require(ShoreClassifier.selectForProfile(0, 0, 2, .2f, 15, .7f, 1, .30f, .2f, true)
                == ShoreClassifier.BEACH, "sheltered cove");
        System.out.println("Independent shores: 9 oceans, " + changes + " substrate transitions");
    }

    private static short select(float elevation, float slope, float temperature, float moisture,
                                float distance, float open, float relief) {
        return ShoreClassifier.select(0, 0, elevation, slope, temperature, moisture, distance, open, relief);
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
