package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;

import java.util.EnumSet;

/** Candidate frequencies on identical climate samples, before soil and tree clearance. */
public final class CanopyPolicyTest {
    public static void main(String[] args) {
        windPruning();
        floodedSoil();
        Sample mild = new Sample(1, .9f, 13, 1.20f, .03f);
        Sample wet = new Sample(13, .9f, 13, 1.60f, .03f);
        Sample open = new Sample(2, .32f, 13, .75f, .03f);
        Sample cold = new Sample(4, .90f, 2, 1.25f, .03f);
        Sample frost = new Sample(16, .32f, -4, .8f, .03f);
        Sample hot = new Sample(9, .90f, 28, 1.5f, .03f);
        Sample bank = new Sample(23, .90f, 28, 1.5f, .03f, .30f, 0);
        Sample swamp = new Sample(21, .75f, 25, 1.35f, .03f, .65f, 0);
        Sample marsh = new Sample(20, .30f, 15, 1.05f, .03f, .95f, 0);
        Sample savanna = new Sample(7, .15f, 24, .56f, .03f);
        Sample seasonal = new Sample(10, .45f, 26, .80f, .03f);
        Sample fringe = new Sample(10, .45f, 24, .72f, .03f, 0, .35f);

        require(share(mild, 100, Form.OAK, Form.SPREADING_OAK, Form.BIRCH) > .75f, "deciduous lowland");
        require(share(mild, 950, Form.PINE, Form.SPRUCE) > .60f, "mountain conifers");
        require(share(wet, 100, Form.GIANT_SPRUCE) > .15f && share(mild, 100, Form.GIANT_SPRUCE) == 0, "rainforest");
        require(share(cold, 100, Form.SPRUCE, Form.PINE) > .75f, "taiga");
        require(share(frost, 100, Form.SHORT_SPRUCE) > .80f, "low snowy crowns");
        require(share(open, 100, Form.SPREADING_OAK) > .30f, "open crowns");
        require(share(savanna, 100, Form.ACACIA) > .50f, "dry acacia belt");
        require(share(seasonal, 100, Form.OPEN_JUNGLE) > .65f, "seasonal canopy");
        require(share(hot, 100, Form.GIANT_JUNGLE) > .15f, "tall rainforest canopy");
        require(share(bank, 100, Form.SPREADING_OAK) > .40f, "streamside crowns");
        require(share(swamp, 100, Form.GIANT_JUNGLE) == 0, "no giants in wet cores");
        require(CanopyPolicy.swampOak(WetlandEcology.weights(swamp)) > .75f, "floodplain oaks");
        require(density(marsh, 1) < .04f, "marsh clearings");
        require(density(open, .9f) > density(open, .1f) * 3, "woodland openings");
        require(density(mild, .1f) > .95f && density(savanna, .9f) > .45f, "forest and acacia controls");
        require(density(new Sample(15, .04f, 15, .45f, 0), .8f) == 0, "steppe");
        for (int i = 0; i < 1000; i++) {
            float m = i * .002f;
            Sample a = new Sample(1, m * .5f, 13, m, .12f);
            Sample b = new Sample(13, m * .5f, 13, m, .12f);
            Sample next = new Sample(13, m * .5f + .001f, 13, m + .002f, .12f);
            require(density(a, .5f) == density(b, .5f), "label changed density");
            require(Math.abs(density(a, .5f) - density(next, .5f)) < .01f, "density seam");
            var weights = WetlandEcology.weights(a);
            float draw = i / 1000f;
            require(CanopyPolicy.dryForm(a, weights, 100, false, draw)
                    == CanopyPolicy.dryForm(b, weights, 100, false, draw), "label changed form");
            require(CanopyPolicy.dryForm(fringe, WetlandEcology.weights(fringe), 100, true, draw)
                    != Form.ACACIA, "coastal acacia");
        }
    }

    private static void windPruning() {
        // The x, z and trunk height of all 34 exact matches in cliff-v5-a. Hold relief flat
        // here to isolate the regional wind field before testing the slope response.
        long seed = 8984794872968810960L;
        int[][] sites = {
                {-7503,-2714,4}, {-7497,-2697,4}, {-7491,-2689,5}, {-7496,-2662,5}, {-7498,-2644,4},
                {-7500,-2632,5}, {-7475,-2646,5}, {-7475,-2634,3}, {-7484,-2630,3}, {-7472,-2727,4},
                {-7472,-2723,5}, {-7465,-2701,4}, {-7463,-2675,4}, {-7458,-2669,3}, {-7467,-2643,5},
                {-7463,-2643,4}, {-7468,-2626,3}, {-7448,-2735,5}, {-7446,-2682,4}, {-7449,-2667,4},
                {-7430,-2691,3}, {-7433,-2678,5}, {-7432,-2638,5}, {-7409,-2648,4}, {-7405,-2701,3},
                {1569,139,3}, {1577,161,4}, {1586,185,3}, {1612,114,3}, {1615,154,5}, {1604,175,5},
                {1610,214,4}, {1634,129,5}, {1652,201,3}
        };
        int east = 0, shorter = 0;
        for (var site : sites) {
            int x = site[0], z = site[1], height = site[2];
            var crown = CanopyPolicy.spruceCrown(seed, x, z, 1, 0, 0);
            require(crown.equals(CanopyPolicy.spruceCrown(seed, x, z, 1, 0, 0)), "unstable crown");
            if (crown.east() == 1) east++;
            int previous = connectedLeaves(CanopyPolicy.Crown.LEGACY, height);
            require(previous == height * 7 - 5, "legacy crown changed");
            int count = connectedLeaves(crown, height);
            if (count < previous) shorter++;
            require(count >= previous - height + 2 && count <= previous, "lost inner leaves");
            require(CanopyPolicy.spruceCrown(seed, x, z, 1, 1, 0).east() == 1, "east slope");
        }
        require(east > 0 && east < sites.length && shorter > 0 && shorter < sites.length, "uniform wind");
        System.out.printf("Flat controls at %d saved stems: east=%d shorter=%d%n", sites.length, east, shorter);
    }

    private static int connectedLeaves(CanopyPolicy.Crown crown, int height) {
        int[][][] cells = new int[7][7][height + 3];
        for (int y = 0; y < height; y++) cells[3][3][y] = 1;
        int count = 0;
        for (int y = 1; y <= height + 1; y++)
            for (int dx = -1; dx <= 2; dx++) for (int dz = -1; dz <= 1; dz++) {
                int d = crown.leaf(dx, dz, height - y);
                if (d == 0) continue;
                int x = 3 + crown.x(dx, dz), z = 3 + crown.z(dx, dz);
                require(cells[x][z][y] == 0, "leaf overlap");
                cells[x][z][y] = d + 1;
                count++;
            }
        for (int x = 1; x <= 5; x++) for (int z = 1; z <= 5; z++)
            for (int y = 1; y <= height + 1; y++) {
                int d = cells[x][z][y] - 1;
                if (d > 0) require(cells[x-1][z][y] == d || cells[x+1][z][y] == d
                        || cells[x][z-1][y] == d || cells[x][z+1][y] == d
                        || cells[x][z][y-1] == d || cells[x][z][y+1] == d, "detached leaf");
            }
        return count;
    }

    private static void floodedSoil() {
        require(CanopyPolicy.wetlandTrees("ecology/mangrove_swamp")
                && CanopyPolicy.wetlandTrees("ecology/freshwater_swamp")
                && !CanopyPolicy.wetlandTrees("ecology/temperate_forest"), "wetland habitats");
        // W = still water, F = flowing, D = natural soil, R = rock. Scan down from the waterline.
        for (String column : new String[]{"D", "WD", "WWD", "WWWD", "FD", "WFD", "WR", "WWR"}) {
            int depth = CanopyPolicy.rootingDepth(i -> column.charAt(i) == 'W', i -> column.charAt(i) == 'D');
            require(depth == (column.equals("WD") ? 1 : column.equals("WWD") ? 2 : 0), column);
        }
        var swamp = new WetlandEcology.Weights(0, 1, 0, 0);
        var mangrove = new WetlandEcology.Weights(0, 0, 1, 0);
        require(CanopyPolicy.wetlandForm(mangrove, .5f) == Form.MANGROVE, "mangrove");
        require(CanopyPolicy.wetlandForm(swamp, .5f) == Form.SWAMP_OAK, "swamp oak");
        require(CanopyPolicy.wetlandForm(swamp, .99f) == null
                && CanopyPolicy.wetlandForm(mangrove, .99f) == null, "dry fallback in water");
    }

    private static float density(Sample sample, float patch) {
        return CanopyPolicy.establishment(sample, WetlandEcology.weights(sample), 100, patch);
    }

    private static float share(Sample sample, int elevation, Form first, Form... others) {
        EnumSet<Form> forms = EnumSet.of(first, others);
        var wet = WetlandEcology.weights(sample);
        int found = 0;
        for (int i = 0; i < 1024; i++) {
            if (forms.contains(CanopyPolicy.dryForm(sample, wet, elevation, false, i / 1024f))) found++;
        }
        return found / 1024f;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
