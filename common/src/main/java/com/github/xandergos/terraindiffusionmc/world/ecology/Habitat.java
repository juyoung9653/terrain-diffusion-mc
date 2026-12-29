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
}
