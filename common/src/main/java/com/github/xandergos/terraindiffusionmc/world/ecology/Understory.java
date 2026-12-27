package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology.Weights;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.clamp01;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.coldGroundcoverAcceptance;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.decorationSeed;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.wetlandBankPlantChance;

/** Small plant colonies within the existing climate and soil matrix. No biome cutoffs. */
final class Understory {
    private Understory() {}

    /** World-space clumps, smaller than the surrounding soil patches even in large worlds. */
    static float patch(long seed, int x, int z) {
        return smooth(.41F, .74F, .65F * broadPatch(seed ^ 0x5455465453L, x, z, 7)
                + .35F * broadPatch(seed ^ 0x47524F555053L, x, z, 23));
    }

    static GroundcoverKind colony(Sample climate, Weights wet, float elevation, long seed, int x, int z) {
        return colony(climate, wet, elevation, seed, x, z, false);
    }

    static GroundcoverKind colony(Sample climate, Weights wet, float elevation, long seed, int x, int z,
                                  boolean independent) {
        float t = climate.temperature();
        float growth = coldGroundcoverAcceptance(t) * smooth(-6, 0, t)
                * (1 - smooth(.30F, .78F, climate.slope()));
        if (growth <= 0) return GroundcoverKind.NONE;
        float density = growth * patch(seed, x, z);
        float roll = (decorationSeed(seed, x, z, 0x464C4F5241L) >>> 40) * 0x1.0p-24F;
        if (roll >= density) return GroundcoverKind.NONE;
        roll /= density;

        // Reed beds continue onto moist soil as tall sedges. Actual cane and lily
        // pads have independent water and survival checks in the wetland feature.
        if ((roll -= .64F * wet.reedMarsh()) < 0) return GroundcoverKind.TALL_GRASS;
        if ((roll -= .34F * wet.freshwaterSwamp() + .16F * wet.riparian()) < 0)
            return GroundcoverKind.FERN;
        float dryLand = 1 - wet.total();
        if (roll >= dryLand) return GroundcoverKind.NONE;
        roll /= dryLand;

        float moisture = climate.moisture();
        float cover = climate.treeCover();
        float warm = smooth(14, 22, t);
        float cool = 1 - smooth(3, 10, t);
        float mild = (1 - cool) * (1 - warm);
        float open = 1 - smooth(.08F, .68F, cover);
        // The dry steppe retains open ground. Warm grasslands have taller
        // stands, while the cooler meadow carries drifts of wildflowers.
        float meadow = open * mild * smooth(.46F, .60F, moisture);
        if ((roll -= .23F * meadow) < 0) return GroundcoverKind.FLOWER;
        if ((roll -= .14F * meadow + .43F * warm * open * smooth(.27F, .42F, moisture)) < 0)
            return GroundcoverKind.TALL_GRASS;
        if ((roll -= .035F * warm * (1 - smooth(.18F, .39F, moisture))) < 0)
            return GroundcoverKind.DEAD_BUSH;

        // Damp temperate lowland rainforest has a carpet of moss and high
        // ferns. The mountain floor grades into shorter ferns and berry scrub.
        float montane = smooth(480, 940, elevation);
        if (independent && wet.total() < .05f && climate.wetness() < .17f && climate.marineInfluence() < .12f)
            montane = CanopyPolicy.mountainShare(climate, montane);
        float woodland = smooth(.42F, .96F, moisture) * (.25F + .75F * cover);
        float rainforest = woodland * mild * smooth(1.22F, 1.54F, moisture) * (1 - montane);
        if ((roll -= .44F * rainforest + .09F * cool * woodland) < 0) return GroundcoverKind.MOSS;
        if ((roll -= .25F * rainforest + .19F * warm * woodland) < 0) return GroundcoverKind.TALL_FERN;
        if ((roll -= .10F * (cool + mild * montane) * woodland) < 0) return GroundcoverKind.BERRY_BUSH;
        if (roll < .14F * woodland + .15F * cool * smooth(.34F, .58F, moisture)) return GroundcoverKind.FERN;
        return GroundcoverKind.NONE;
    }

    static float bankChance(Weights wet, float temperature, float slope, float patch, boolean lily) {
        // The shared bank model favours open reeds. Only the gaps between reed
        // stands are available to floating leaves, even in a dense patch.
        float openMarsh = lily ? .25F * wet.reedMarsh() : wet.reedMarsh();
        float base = wetlandBankPlantChance(openMarsh, wet.freshwaterSwamp(), wet.mangrove(),
                wet.riparian(), temperature, slope);
        if (lily) return clamp01(base * (.16F + patch * (.54F + 1.45F * wet.freshwaterSwamp())));
        return clamp01(base * (.40F + patch * (1.60F + 1.55F * wet.reedMarsh())));
    }
}
