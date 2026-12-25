package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;

import java.util.EnumSet;

/** Candidate frequencies on identical climate samples, before soil and tree clearance. */
public final class CanopyPolicyTest {
    public static void main(String[] args) {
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
