package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;

/** Holds terrain, seed and sample window constant when comparing candidate communities. */
public final class UnderstoryTest {
    private static final long SEED = -4246927325587241764L;

    public static void main(String[] args) {
        var meadow = new Sample(3, .12F, 13, .61F, .12F);
        var cold = new Sample(6, .12F, 2, .61F, .12F);
        var hot = new Sample(8, .06F, 22, .41F, .12F);
        var steppe = new Sample(15, .06F, 13, .41F, .12F);
        var marsh = new Sample(20, .06F, 16, 1.05F, .04F, .98F, 0);
        var swamp = new Sample(21, .75F, 20, 1.35F, .04F, .6F, 0);
        var rain = new Sample(13, .95F, 13, 1.60F, .12F);
        var high = new Sample(14, .95F, 13, 1.60F, .12F);
        int flowers = 0, ferns = 0, tall = 0, sedges = 0, moss = 0, berries = 0;
        int adjacent = 0, open = 0;
        for (int z = -64; z < 64; z++) for (int x = -64; x < 64; x++) {
            if (plant(meadow, 100, x, z) == GroundcoverKind.FLOWER) flowers++;
            if (plant(cold, 100, x, z) == GroundcoverKind.FERN) ferns++;
            if (plant(hot, 100, x, z) == GroundcoverKind.TALL_GRASS) tall++;
            if (plant(marsh, 100, x, z) == GroundcoverKind.TALL_GRASS) sedges++;
            if (plant(rain, 100, x, z) == GroundcoverKind.MOSS) moss++;
            if (plant(high, 1000, x, z) == GroundcoverKind.BERRY_BUSH) berries++;
            check(plant(steppe, 100, x, z) == GroundcoverKind.NONE, "retain low open steppe");
            check(plant(cold, 100, x, z) != GroundcoverKind.TALL_GRASS, "cold turf stays low");
            check(plant(high, 1000, x, z) != GroundcoverKind.MOSS, "lowland moss tapers out");
            check(plant(rain, 100, x, z) == plant(high, 100, x, z), "label cannot move a colony");
            check(plant(new Sample(19, 0, -9, .8F, .1F), 1000, x, z) == GroundcoverKind.NONE,
                    "no colony on glacial ground");
            check(plant(new Sample(11, 0, 28, .10F, .1F), 100, x, z) != GroundcoverKind.TALL_GRASS,
                    "no grass on arid sand");
            if (Understory.patch(SEED, x, z) > .7F) {
                open++;
                if (Understory.patch(SEED, x + 1, z) > .7F) adjacent++;
            }
        }
        check(flowers > 250 && ferns > 200 && tall > 700 && sedges > tall, "distinct open habitats");
        check(moss > 700 && berries > 120, "rainforest and mountain understory");
        check(open > 500 && adjacent > open * .65F, "connected colony patches");
        var reeds = WetlandEcology.weights(marsh);
        var pads = WetlandEcology.weights(swamp);
        check(Understory.bankChance(reeds, 16, .04F, 1, false)
                > Understory.bankChance(pads, 20, .04F, 1, false), "reeds favour open marsh");
        check(Understory.bankChance(pads, 20, .04F, 1, true)
                > Understory.bankChance(reeds, 16, .04F, 1, true), "lilies favour swamp");
        check(Understory.bankChance(pads, 20, .04F, 0, true)
                > Understory.bankChance(reeds, 16, .04F, 0, true), "lilies also favour swamp between clusters");
        check(Understory.bankChance(reeds, 16, .55F, 1, false) == 0
                && Understory.bankChance(pads, -5, .04F, 1, true) == 0, "no cliff or frozen bank");
    }

    private static GroundcoverKind plant(Sample climate, float elevation, int x, int z) {
        return Understory.colony(climate, WetlandEcology.weights(climate), elevation, SEED, x, z);
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
