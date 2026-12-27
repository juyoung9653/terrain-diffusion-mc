package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;

import static com.github.xandergos.terraindiffusionmc.world.ecology.CoastalSubstrate.*;

public final class CoastalSubstrateTest {
    public static void main(String[] args) {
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
        System.out.println("CoastalSubstrateTest: PASS");
    }

    private static boolean isRock(Material material) {
        return material == Material.STONE || material == Material.ANDESITE;
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
