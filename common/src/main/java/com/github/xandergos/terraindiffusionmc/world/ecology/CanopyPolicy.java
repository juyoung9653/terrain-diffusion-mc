package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology.Weights;

import java.util.function.IntPredicate;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;

/** Continuous stand structure on top of the regional grove and climate fields.
 * Elevation is the native height in metres. No neighbouring samples or biome labels are needed. */
final class CanopyPolicy {
    enum Form {
        OAK, SPREADING_OAK, BIRCH, SPRUCE, SHORT_SPRUCE, PINE, GIANT_SPRUCE,
        ACACIA, JUNGLE, OPEN_JUNGLE, GIANT_JUNGLE, SWAMP_OAK, MANGROVE;

        boolean wetland() { return this == SWAMP_OAK || this == MANGROVE; }
        boolean giant() { return this == GIANT_SPRUCE || this == GIANT_JUNGLE; }
    }

    private CanopyPolicy() { }

    static float baseChance(Sample s, Weights wet, float elevation, long seed, int x, int z, int scale) {
        float chance = FeatureEcologyMath.treePlacementChance(s.treeCover(), seed, x, z, scale);
        float patch = FeatureEcologyMath.broadPatch(seed ^ 0x43414E4F5059L, x, z, Math.max(24, 12 * scale));
        return chance * establishment(s, wet, elevation, patch);
    }

    /** Cover and establishment already account for cold. Keep the extra loss on windy ridges
     * and in gaps, but let sheltered winter stands approach their original climate limit. */
    static float shelteredChance(float original, float limited, float survival, float winter,
                                 float wind, float clearing) {
        float shelter = winter * (1 - smooth(.18f, .85f, wind)) * (1 - clearing);
        return limited + original * (1 - survival) * shelter;
    }

    static int shortSpruceHeight(float variant) {
        return 3 + (int) (3 * variant);
    }

    /** Local +X is the long side. Rotate the clearance footprint and leaves together. */
    record Crown(int east, int south, int reach) {
        static final Crown LEGACY = new Crown(1, 0, 3);

        int x(int dx, int dz) { return east * dx - south * dz; }
        int z(int dx, int dz) { return south * dx + east * dz; }

        int leaf(int dx, int dz, int fromTop) {
            // Only shorten the outermost tips. Every inner connection stays intact.
            if (dx == 2 && fromTop > reach + 1) return 0;
            return shortSpruceLeaf(dx, dz, fromTop);
        }
    }

    static Crown spruceCrown(long seed, int x, int z, int scale, float eastDrop, float southDrop) {
        // Adjacent trees share a prevailing west wind, deflected by local relief.
        float east = .48f + .85f * Math.clamp(eastDrop, -1, 1);
        float south = 2.4f * (FeatureEcologyMath.broadPatch(seed ^ 0x57494E444CL, x, z, 36 * scale) - .5f)
                + .85f * Math.clamp(southDrop, -1, 1);
        int reach = (int) (FeatureEcologyMath.decorationSeed(seed, x, z, 0x54495053L) >>> 62);
        return Math.abs(east) >= Math.abs(south) ? new Crown(east >= 0 ? 1 : -1, 0, reach)
                : new Crown(0, south >= 0 ? 1 : -1, reach);
    }

    /** Zero skips the cell. Positive distances connect every leaf to the west-pruned trunk. */
    static int shortSpruceLeaf(int dx, int dz, int fromTop) {
        int radial = Math.abs(dx) + Math.abs(dz);
        if (radial == 0 && fromTop > 0 || fromTop < 0 && radial > 0 || fromTop == 0 && radial > 1
                || fromTop == 1 && (dx < 0 || radial > 1)
                || fromTop >= 2 && (radial > 2 || dx < 0 && dz != 0)) return 0;
        return radial + Math.max(0, 1 - fromTop);
    }

    static float establishment(Sample s, Weights wet, float elevation, float patch) {
        // Within the larger regional groves, break open woodland into small copses and clearings.
        // Keep the dry acacia belt despite its naturally low cover.
        float forest = smooth(.28f, .75f, s.treeCover());
        float savanna = smooth(16, 21, s.temperature()) * smooth(.43f, .56f, s.moisture())
                * (1 - smooth(.65f, .82f, s.moisture()));
        float open = Math.max(savanna, smooth(.08f, .30f, s.treeCover()))
                * (.13f + .65f * smooth(.22f, .72f, patch));
        float density = open + (1 - open) * forest;
        float exposure = smooth(500, 1100, elevation) * smooth(.04f, .50f, s.slope());
        density *= 1 - .50f * exposure;
        density *= coldFactor(s.temperature());
        // Humid floodplains retain wooded margins, while seasonal basins open up for reeds.
        float wooded = smooth(.08f, .43f, wet.freshwaterSwamp() + wet.mangrove() + wet.riparian());
        return (density + (1 - density) * wooded) * (1 - .98f * smooth(.10f, .45f, wet.reedMarsh()));
    }

    static float coldFactor(float temperature) {
        return 1 - .80f * smooth(6, 11, -temperature);
    }

    static float swampOak(Weights wet) {
        return .92f * smooth(.08f, .62f, wet.freshwaterSwamp()) + .08f * wet.riparian();
    }

    static boolean wetlandTrees(String biome) {
        return switch (biome) {
            case "ecology/mangrove_swamp", "ecology/freshwater_swamp",
                    "ecology/riparian_forest", "ecology/reed_marsh" -> true;
            default -> false;
        };
    }

    /** Depth from the surface water cell, with the first non-source cell as the only possible bed. */
    static int rootingDepth(IntPredicate sourceWater, IntPredicate naturalSoil) {
        int depth = 0;
        while (sourceWater.test(depth)) {
            if (++depth > 2) return 0;
        }
        return depth > 0 && naturalSoil.test(depth) ? depth : 0;
    }

    static Form wetlandForm(Weights wet, float roll) {
        float mangrove = FeatureEcologyMath.clamp01(.88F * wet.mangrove());
        if (roll < mangrove) return Form.MANGROVE;
        if (roll < Math.min(1.0F, mangrove + (1.0F - mangrove) * swampOak(wet))) return Form.SWAMP_OAK;
        return null;
    }

    /** Independent stands already include local temperature, water stress and exposure.
     * Keep the old sparse-canopy altitude penalty only for sites outside that model. */
    static float alpineFactor(Sample s, float elevation, boolean hasStand) {
        return hasStand ? 1 : FeatureEcologyMath.alpineTreeEstablishment(elevation, s.temperature(), s.treeCover());
    }

    /** Warm, moist slopes keep a larger share of lowland species. Temperature is local,
     * so this blend must not apply another lapse rate. */
    static float mountainShare(Sample s, float heightBlend) {
        return heightBlend * (1 - smooth(8, 21, s.temperature()) * smooth(.48f, .94f, s.moisture()));
    }

    /** Subdivide a single uniform draw so changing form never requires a second random stream. */
    static Form dryForm(Sample s, Weights wet, float elevation, boolean coastal, float draw) {
        return dryForm(s, wet, elevation, coastal, draw, false);
    }

    static Form dryForm(Sample s, Weights wet, float elevation, boolean coastal, float draw, boolean hasStand) {
        float t = s.temperature(), m = s.moisture();
        float mountain = smooth(450, 900, elevation);
        float lowland = 1 - (hasStand ? mountainShare(s, mountain) : mountain);
        float mild = smooth(3, 8, t);
        float rainy = (1 - mountain) * mild * (1 - smooth(16, 22, t)) * smooth(1.26f, 1.57f, m);
        float tropical = smooth(20, 25, t) * smooth(.58f, .80f, m);
        float riparian = mild * smooth(.08f, .26f, wet.riparian());
        float sheltered = (1 - smooth(.10f, .36f, s.slope())) * (1 - smooth(.05f, .42f, wet.total()))
                * smooth(.57f, .85f, s.treeCover());

        // Most mild lowlands are deciduous. Very wet coastal ranges favour large spruce,
        // upland slopes favour narrow pines, and warm stream banks carry spreading crowns.
        var base = FeatureEcologyMath.speciesWeights(t, m);
        float temperate = lowland * mild * (1 - rainy);
        float spruce = base.spruce() * (1 - .92f * temperate) * (1 - .85f * riparian) + 2 * rainy;
        float pine = base.pine() * (1 - .88f * temperate) * (1 - .85f * riparian)
                * (1 + 2.5f * (1 - lowland) * mild);
        float oak = base.oak() * (1 - .60f * rainy) + 2 * riparian;
        float birch = base.birch() * (1 - .65f * rainy);
        float acacia = base.acacia() * (1 - .95f * tropical);
        float jungle = (base.jungle() + tropical) * (1 - .78f * riparian);
        if (coastal) {
            jungle += acacia;
            acacia = 0;
        }

        // Keep an upper-end float draw inside the last nonzero interval even after subtraction.
        double roll = draw * ((double) spruce + pine + oak + birch + acacia + jungle);
        float shortCrown = (1 - mild) * (1 - smooth(.24f, .72f, s.treeCover()));
        if (roll < spruce) {
            if (roll < spruce * .38f * rainy * sheltered) return Form.GIANT_SPRUCE;
            return roll < spruce * shortCrown ? Form.SHORT_SPRUCE : Form.SPRUCE;
        }
        roll -= spruce;
        if (roll < pine) return roll < pine * shortCrown ? Form.SHORT_SPRUCE : Form.PINE;
        roll -= pine;
        if (roll < oak) {
            float spread = Math.max(riparian, 1 - smooth(.28f, .73f, s.treeCover()));
            return roll < oak * (.12f + .65f * spread) ? Form.SPREADING_OAK : Form.OAK;
        }
        if ((roll -= oak) < birch) return Form.BIRCH;
        if ((roll -= birch) < acacia) return Form.ACACIA;
        roll -= acacia;
        if (roll < jungle * .24f * tropical * sheltered) return Form.GIANT_JUNGLE;
        float openCrown = Math.max(riparian, 1 - smooth(.48f, .80f, s.treeCover()));
        return roll < jungle * openCrown ? Form.OPEN_JUNGLE : Form.JUNGLE;
    }
}
