package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/** Patches of regeneration, closed canopy and older woods, fixed at generation time. */
final class Habitat {
    private Habitat() {}

    static float maturity(long seed, int x, int z, int scale) {
        float stand = broadPatch(seed ^ 0x5354414E44414745L, x, z, 15 * scale);
        float gap = broadPatch(seed ^ 0x434C454152L, x, z, 6 + scale);
        return smooth(.19f, .80f, .74f * stand + .26f * gap);
    }

    static float density(float age, Sample s) {
        // Recently disturbed patches have more light. The survivors in old stands spread wider.
        float cover = smooth(.2f, .7f, s.treeCover());
        return 1 + cover * (.29f - 1.10f * (1 - smooth(.02f, .38f, age)) - .39f * smooth(.62f, .95f, age));
    }

    static Form succession(Form form, Sample s, float age, float roll) {
        if (form.wetland()) return form;
        if (s.temperature() < 6 && (form == Form.PINE || form == Form.SPRUCE || form == Form.GIANT_SPRUCE)) {
            float wind = smooth(.22f, .95f, s.slope()) * (1 - .75f * s.treeCover());
            if (roll < wind || age < .16f) return Form.SHORT_SPRUCE;
            if (age > .79f && s.treeCover() > .72f && s.slope() < .25f && roll < .23f) return Form.GIANT_SPRUCE;
        }
        if (age < .30f) {
            if (form == Form.GIANT_JUNGLE || form == Form.JUNGLE) return Form.OPEN_JUNGLE;
            if (form == Form.GIANT_SPRUCE) return Form.SPRUCE;
            if ((form == Form.OAK || form == Form.SPREADING_OAK) && s.temperature() < 18 && roll < .65f)
                return Form.BIRCH;
        }
        if (age > .72f && form == Form.OAK && roll < .72f) return Form.SPREADING_OAK;
        if (age > .80f && form == Form.JUNGLE && s.slope() < .22f && s.treeCover() > .70f && roll < .38f)
            return Form.GIANT_JUNGLE;
        return form;
    }

    enum Fauna { GRAZER, HORSE, FOREST, AMPHIBIAN, POLAR, BURROWER }

    /** Inputs are observed at the actual spawn attempt. No runtime model or tile lookup. */
    static float suitability(Fauna fauna, int shade, int drops, boolean water, boolean wetSoil, boolean snow) {
        float open = 1 - .25f * shade;
        float footing = 1 - smooth(1, 4, drops);
        return switch (fauna) {
            case GRAZER -> footing * (.38f + .62f * open) * (wetSoil ? .28f : 1);
            case HORSE -> footing * (.08f + .92f * open * open) * (wetSoil ? .12f : 1);
            case FOREST -> (.34f + .66f * (1 - open)) * (.65f + .35f * footing);
            case AMPHIBIAN -> water || wetSoil ? 1 : .18f;
            case POLAR -> snow || water ? 1 : .04f;
            case BURROWER -> (.42f + .58f * open) * (wetSoil ? .16f : 1);
        };
    }
}
