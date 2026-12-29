package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;

import static com.github.xandergos.terraindiffusionmc.world.ecology.CoastalSubstrate.*;

public final class CoastalSubstrateTest {
    public static void main(String[] args) {
        checkShelfReach();
        require(matchesRiverBed(61, 1, 61, 62), "source water at river mouth");
        require(matchesRiverBed(58, 4, 58, 62), "submerged bar");
        require(!matchesRiverBed(62, 0, 62, 62), "dry beach");
        require(!matchesRiverBed(61, 1, 60, 62), "different bed");
        require(!matchesRiverBed(61, 1, 61, 63), "different water surface");
        int total = 0, bars = 0, coldRock = 0, changes = 0, warmEdge = 0, deepEdge = 0;
        for (long seed : new long[]{0L, -4246927325587241764L}) {
            for (int x = -64; x < 64; x++) for (int z = -64; z < 64; z++) {
                require(independent(ShoreClassifier.SHINGLE, 0, 0, 0, seed, x, z) == Material.GRAVEL, "TD shingle");
                require(independent(ShoreClassifier.BEACH, 1, 0, 0, seed, x, z) == Material.SAND, "TD sand");
                require(independent(ShoreClassifier.WARM, 0, 0, 2, seed, x, z) == Material.SAND, "warm shelf");
                require(independent(ShoreClassifier.COLD, 0, .4f, 1, seed, x, z) == Material.GRAVEL, "shingle fan");
                require(independent(ShoreClassifier.TEMPERATE, .8f, 0, 5, seed, x, z) == Material.KEEP, "depth");
                require(independent(ShoreClassifier.DEEP_COLD, 1, 0, 1, seed, x, z) == Material.KEEP, "deep ocean");
                require(independent((short)0, 1, 0, 0, seed, x, z) == Material.KEEP, "retained inland column");
                require(select(Zone.BEACH, 0, 0, 0, seed, x, z) == Material.KEEP, "plain sand control");
                require(select(Zone.ROCK, 0, 0, 0, seed, x, z) != Material.KEEP, "exposed rock");
                require(select(Zone.SHINGLE, .4F, 0, 0, seed, x, z) == Material.GRAVEL, "gravel beach core");
                require(select(Zone.COLD, .8F, 0, 5, seed, x, z) == Material.KEEP, "depth limit");
                require(select(Zone.TEMPERATE, 0, .32F, 1, seed, x, z) == Material.GRAVEL, "shore supply");

                Material near = select(Zone.TEMPERATE, .12F, 0, 1, seed, x, z);
                Material far = select(Zone.TEMPERATE, .12F, 0, 4, seed, x, z);
                if (isRock(near)) warmEdge++;
                if (isRock(far)) deepEdge++;
                Material plain = select(Zone.TEMPERATE, 0, 0, 3, seed, x, z);
                require(plain == Material.KEEP || plain == Material.GRAVEL, "sand shelf");
                if (plain == Material.GRAVEL) bars++;
                Material cold = select(Zone.COLD, 0, 0, 3, seed, x, z);
                if (isRock(cold)) coldRock++;
                if (isRock(cold) != isRock(select(Zone.COLD, 0, 0, 3, seed, x + 1, z))) changes++;
                total++;
            }
        }
        require(bars > total / 50 && bars < total / 4, "localized gravel bars");
        require(coldRock > total / 5 && coldRock < total / 2, "broken cold-water ledges");
        require(changes < total / 6, "ledges should form contiguous patches");
        require(warmEdge > 2 * deepEdge, "rock must taper away from the waterline");
        int[] dressed = new int[8];
        for (int x = -128; x < 128; x++) for (int z = -128; z < 128; z++) {
            for (int depth = 2; depth <= 7; depth++) {
                if (shelf(ShoreClassifier.TEMPERATE, .35f, .1f, depth, .25f, 91357, x, z) != Material.KEEP)
                    dressed[depth]++;
                require(shelf(ShoreClassifier.DEEP_COLD, .7f, .1f, depth, .8f, 91357, x, z) == Material.KEEP,
                        "no deep ocean repaint");
            }
        }
        require(dressed[2] == 65536 && dressed[3] >= dressed[4] && dressed[4] > dressed[5]
                && dressed[5] > dressed[6] && dressed[6] > 0 && dressed[7] == 0, "graded mineral apron");
        System.out.println("Mineral apron by depth " + java.util.Arrays.toString(dressed));
        System.out.println("CoastalSubstrateTest: PASS");
    }

    private static void checkShelfReach() {
        for (long seed : new long[]{0, 8984794872968810960L}) {
            for (int x = -48; x < 48; x++) for (int z = -48; z < 48; z++) {
                float bank = FeatureEcologyMath.broadPatch(seed ^ 0x5245454642414e4bL, x, z, 13);
                float rock = x < 0 ? 0 : .15f, gravel = z < 0 ? .32f : 0;
                float slope = Math.abs(z) / 72f;
                float reach = 2.4f + 3.2f * bank + .75f * Math.min(1f, (rock + gravel) * 3f)
                        + .65f * Math.min(1f, slope * 2f);
                for (int depth = 0; depth <= 7; depth++) {
                    for (short id = -18; id <= 0; id++) {
                        boolean edge = depth >= 3 && depth <= 6 && id > ShoreClassifier.DEEP_FROZEN && id < 0;
                        Material old = depth < 3 ? independent(id, rock, gravel, depth, seed, x, z)
                                : !edge || depth > reach ? Material.KEEP : independent(id, rock, gravel,
                                Math.clamp(Math.round(4f * depth / reach), 2, 4), seed, x, z);
                        require(shelf(id, rock, gravel, depth, slope, seed, x, z) == old,
                                "reusing the bank must preserve the old material");
                    }
                }
            }
        }
    }

    private static boolean isRock(Material material) {
        return material == Material.STONE || material == Material.ANDESITE;
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
