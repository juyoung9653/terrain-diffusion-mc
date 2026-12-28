package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.decorationSeed;

/** Profile 4. Succession is a spatial snapshot at generation, without a growth timer. */
final class ForestFloor {
    private ForestFloor() {}

    static float draw(long seed, int x, int z, long salt) {
        return (decorationSeed(seed, x, z, salt) >>> 40) * 0x1.0p-24f;
    }

    // Missing taps can only be one or two outer neighbours, never the double-weighted centre.
    // Use the local climate estimate instead of reading the next chunk mid-decoration.
    static float shade(int shaded, int measured, float treeCover, boolean estimateEdges) {
        return estimateEdges && measured < 6 ? (shaded + (6 - measured) * treeCover) / 6
                : (float) shaded / measured;
    }

    /** Use the same climate, succession and stand filters as nearby mature trees. */
    static Form recruit(Sample s, float elevation, Hillslope slope, float age,
                        long seed, int x, int z, int scale) {
        var stand = StandClimate.at(s, elevation, slope, seed, x, z, scale);
        var form = CanopyPolicy.dryForm(s, WetlandEcology.weights(s), elevation, false,
                draw(seed, x, z, 0x534545444CL), stand != null);
        form = Habitat.succession(form, s, age, draw(seed, x, z, 0x43524F574EL));
        return stand == null ? form : stand.tree(form, age, draw(seed, x, z, 0x53504543494553L));
    }

    // Bare scars first support low vegetation, then young trees and finally canopy trees.
    static float treeRecovery(float slide, float age) {
        return 1 - smooth(.20f, .85f, slide) * (1 - .85f * smooth(.28f, .95f, age));
    }

    static float herbRecovery(float slide, float age) {
        return 1 - smooth(.20f, .85f, slide) * (.90f - .90f * smooth(.03f, .65f, age));
    }

    static GroundcoverKind colony(GroundcoverKind original, Sample s, float shade, float slide,
                                  float age, float draw) {
        if (original == GroundcoverKind.NONE) return original;
        float recovery = herbRecovery(slide, age);
        if (draw >= recovery) return GroundcoverKind.NONE;
        draw /= recovery;
        if (draw < .75f * (1 - treeRecovery(slide, age)) && s.moisture() > .4f)
            return s.moisture() > .85f && shade > .4f ? GroundcoverKind.FERN : GroundcoverKind.GRASS;
        if (s.treeCover() < .26f || s.moisture() < .55f || s.temperature() < -5) return original;
        float damp = smooth(.55f, 1.20f, s.moisture());
        float warm = smooth(0, 8, s.temperature());
        float interior = smooth(.42f, .90f, shade);
        float gap = 1 - smooth(.06f, .54f, shade);
        float edge = 1 - gap - interior;
        if (draw < .76f * damp * interior)
            return draw < .42f * damp * interior ? GroundcoverKind.MOSS : GroundcoverKind.FERN;
        if (draw < .62f * edge * damp)
            return draw < .20f * edge * damp * warm ? GroundcoverKind.AZALEA : GroundcoverKind.TALL_FERN;
        if (draw < .64f * gap * warm)
            return draw < .24f * gap * warm ? GroundcoverKind.FLOWER : GroundcoverKind.TALL_GRASS;
        return original;
    }

    enum Wood { NONE, YOUNG, SNAG, NURSE_LOG }

    static Wood wood(Sample s, float shade, float age, float slide, float draw) {
        if (s.slope() >= .46f || s.temperature() < -5 || s.treeCover() < .26f || s.moisture() < .55f)
            return Wood.NONE;
        float old = smooth(.55f, .90f, age);
        float humid = smooth(.8f, 1.4f, s.moisture());
        float cover = s.treeCover() * (1 - smooth(.20f, .46f, s.slope()));
        float mature = old * cover * treeRecovery(slide, age);
        if (s.slope() < .19f && (draw -= .014f * mature * humid) < 0) return Wood.NURSE_LOG;
        if ((draw -= .006f * mature) < 0) return Wood.SNAG;
        float light = 1 - smooth(.40f, .90f, shade);
        float recruits = smooth(.08f, .35f, age) * (1 - .83f * old);
        return draw < .042f * cover * light * recruits * herbRecovery(slide, age) ? Wood.YOUNG : Wood.NONE;
    }

    /** Depth in actual water blocks, current in SurfaceRiverCurrents units. */
    static float bankFactor(int depth, double current, boolean floating) {
        if (depth <= 0 || current < 0 || !Double.isFinite(current)) return 0;
        if (floating) {
            if (depth > 2) return 0;
            return (depth == 1 ? 1 : .60f) * (1 - smooth(.08f, .36f, (float) current));
        }
        return (1 - .70f * smooth(1, 4, depth)) * (1 - smooth(.22f, .72f, (float) current));
    }
}
