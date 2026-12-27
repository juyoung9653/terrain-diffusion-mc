package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.SurfaceMaterial;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/**
 * Independent land only. The climate placement concept (temperature, groundwater,
 * forest density and fuzzy range edges) is documented by TerraFirmaCraft 1.21.x:
 * https://terrafirmacraft.github.io/Documentation/1.21.x/worldgen/placement-modifiers/#climate
 * TD-specific ranges, hydrology, stand competition and species decisions.
 */
record StandClimate(float winter, float cloud, float scrub, float meadow, float wind,
                    float survival, float clearing, float patch) {
    private static float band(float a, float b, float c, float d, float value) {
        return smooth(a, b, value) * (1 - smooth(c, d, value));
    }

    static StandClimate at(Sample s, float metres, Hillslope slope, long seed, int x, int z, int scale) {
        // Shores, wetlands, polar deserts and the frozen summit keep their own rules.
        if (s.biomeId() <= 0 || s.biomeId() == 11 || s.biomeId() >= 17 || metres <= 30
                || s.marineInfluence() >= .12f || s.wetness() >= .17f) return null;
        float t = s.temperature(), cover = s.treeCover();
        // Same effective-rainfall conversion as underground generation. The depth
        // is a drainage proxy, not a request to generate a neighbouring water tile.
        float rain = s.moisture() * (500 + 20 * Math.max(0, t));
        float depth = RealisticTerrain.waterTableDepthMeters(seed, Math.floorDiv(x, scale),
                Math.floorDiv(z, scale), metres, s.slope(), t, rain);
        float inland = smooth(30, 120, metres) * (1 - smooth(.02f, .12f, s.marineInfluence()))
                * (1 - smooth(.04f, .17f, s.wetness()));
        float wood = smooth(.16f, .66f, cover);
        float open = 1 - smooth(.14f, .62f, cover);
        float damp = 1 - smooth(14, 34, depth);
        float slopeRain = smooth(.04f, .35f, -slope.eastDrop());
        float wind = smooth(350, 2200, metres) * (.18f + .82f * slopeRain);
        // Local temperature already includes the lapse rate. Wind exposure
        // raises the minimum temperature for establishment on a high crest.
        float dryWind = wind * (1 - smooth(.48f, 1.15f, s.moisture()));
        float survival = smooth(-11, -5, t - 3.5f * wind - dryWind);
        float winter = inland * wood * band(-11, -7, -1, 5, t) * (1 - smooth(26, 46, depth));
        // Warm, moisture-poor air needs more uplift before condensation. This is a
        // climate suitability proxy, not a measured dew point or a second lapse rate.
        float lift = 150 * smooth(1, 16, t) + 700 * (1 - smooth(.75f, 1.65f, s.moisture()));
        float cloud = inland * wood * band(-2, 4, 14, 21, t) * smooth(430, 1100, metres - lift)
                * Math.min(1, damp + .32f * slopeRain * smooth(1, 1.7f, s.moisture()));
        float scrub = inland * open * band(7, 17, 33, 39, t) * smooth(26, 36, depth)
                * band(.24f, .36f, .60f, .81f, s.moisture()) * (1 - smooth(.22f, .52f, s.slope()));
        float meadow = inland * band(1, 6, 17, 23, t) * band(10, 18, 34, 43, depth)
                * (1 - smooth(.62f, .84f, cover));
        float patch = broadPatch(seed ^ 0x47524f5645424544L, x, z, 11 * scale);
        float clearing = inland * wood * smooth(.67f, .90f, patch);
        return new StandClimate(winter, cloud, scrub, meadow, wind,
                1 - inland * (1 - survival), clearing, patch);
    }

    float treeChance(float original) {
        return original * survival * (1 - .85f * clearing) * (1 - .45f * scrub);
    }

    // Draw from the same 32 attempts as trees. At most one plant per attempt.
    float scrubChance() {
        return .037f * scrub * smooth(.22f, .72f, patch);
    }

    Form tree(Form original, float age, float roll) {
        if (original.wetland()) return original;
        if (roll < winter) {
            float form = roll / winter;
            if (form < .12f + .65f * wind + .12f * (1 - age)) return Form.SHORT_SPRUCE;
            return form < .66f ? Form.PINE : Form.SPRUCE;
        }
        if ((roll -= winter) < cloud) {
            float form = roll / cloud;
            if (form < .19f && age > .59f && wind < .35f) return Form.GIANT_SPRUCE;
            return form < .46f ? Form.BIRCH : form < .76f ? Form.SPRUCE : Form.SPREADING_OAK;
        }
        if ((roll -= cloud) < meadow) return age < .5f ? Form.BIRCH : Form.SPREADING_OAK;
        return original;
    }

    SurfaceMaterial soil(SurfaceMaterial original) {
        if (original != SurfaceMaterial.GRASS || clearing > .5f) return original;
        float litter = .77f * winter + .49f * cloud;
        if (patch < .52f * litter) return SurfaceMaterial.PODZOL;
        if (patch < .34f * scrub) return SurfaceMaterial.COARSE_DIRT;
        return original;
    }

    GroundcoverKind understory(GroundcoverKind original, float draw) {
        if (original == GroundcoverKind.NONE) return original;
        if (draw < .65f * cloud) return patch < .54f ? GroundcoverKind.MOSS : GroundcoverKind.TALL_FERN;
        if (draw < .45f * winter) return patch < .42f ? GroundcoverKind.BERRY_BUSH : GroundcoverKind.FERN;
        if (draw < .48f * scrub) return GroundcoverKind.DEAD_BUSH;
        if (draw < .72f * meadow) return patch < .50f ? GroundcoverKind.FLOWER : GroundcoverKind.TALL_GRASS;
        return original;
    }
}
