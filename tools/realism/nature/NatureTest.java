package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.client.AtmosphereMath;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import com.github.xandergos.terraindiffusionmc.world.ecology.Habitat.Fauna;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.SurfaceMaterial;

public final class NatureTest {
    private static void forestEdges() {
        // Hold the six-point stencil fixed, replacing only the missing neighbour measurements.
        for (int n = 0; n <= 6; n++) {
            assert ForestFloor.shade(n, 6, .8f, true) == n / 6f;
            for (int m = Math.max(n, 4); m <= 6; m++) assert ForestFloor.shade(n, m, .8f, false) == (float) n / m;
        }
        for (float cover : new float[]{.26f, .5f, .80f, .95f}) {
            float light = ForestFloor.shade(0, 4, cover, true);
            float dark = ForestFloor.shade(4, 4, cover, true);
            assert light > 0 && light <= 2f / 6 && dark >= 4f / 6 && dark < 1;
        }
        long seed = 8984794872968810960L;
        var cool = new Sample(14, .8f, 6.25f, 1.3f, .12f);
        var frost = new Sample(12, .85f, -4, 1.3f, .12f);
        int birch = 0, spruce = 0, oak = 0;
        for (int x = 1568; x < 1632; x++) for (int z = 112; z < 176; z++) {
            float age = Habitat.maturity(seed, x, z, 1);
            var tree = ForestFloor.recruit(cool, 1150, Hillslope.FLAT, age, seed, x, z, 1);
            assert tree == ForestFloor.recruit(cool, 1150, Hillslope.FLAT, age, seed, x, z, 1);
            switch (tree) {
                case BIRCH -> birch++;
                case SPRUCE, SHORT_SPRUCE, GIANT_SPRUCE, PINE -> spruce++;
                case OAK, SPREADING_OAK -> oak++;
                default -> throw new AssertionError(tree);
            }
            var winter = ForestFloor.recruit(frost, 1150, Hillslope.FLAT, age, seed, x, z, 1);
            assert winter == Form.SPRUCE || winter == Form.SHORT_SPRUCE || winter == Form.PINE || winter == Form.GIANT_SPRUCE;
        }
        assert birch > 0 && spruce > 0 && oak > 0;
        System.out.printf("Cool stand candidates per 4096: birch=%d spruce=%d oak=%d%n", birch, spruce, oak);
    }

    private static void forestFloor() {
        Sample forest = new Sample(13, .9f, 12, 1.42f, .12f);
        var grass = GroundcoverKind.GRASS;
        int flowers = 0, edgeFerns = 0, moss = 0, young = 0, snags = 0, logs = 0;
        for (int i = 0; i < 10000; i++) {
            float draw = (i + .5f) / 10000;
            var sun = ForestFloor.colony(grass, forest, 0, 0, .4f, draw);
            var edge = ForestFloor.colony(grass, forest, .5f, 0, .4f, draw);
            var shade = ForestFloor.colony(grass, forest, 1, 0, .4f, draw);
            if (sun == GroundcoverKind.FLOWER) flowers++;
            if (edge == GroundcoverKind.TALL_FERN) edgeFerns++;
            if (shade == GroundcoverKind.MOSS) moss++;
            assert shade != GroundcoverKind.FLOWER && sun != GroundcoverKind.MOSS;
            assert ForestFloor.colony(GroundcoverKind.NONE, forest, 1, 0, .4f, draw) == GroundcoverKind.NONE;
            var open = ForestFloor.wood(forest, .2f, .4f, 0, draw);
            var closed = ForestFloor.wood(forest, 1, .95f, 0, draw);
            if (open == ForestFloor.Wood.YOUNG) young++;
            if (closed == ForestFloor.Wood.SNAG) snags++;
            if (closed == ForestFloor.Wood.NURSE_LOG) logs++;
            assert open == ForestFloor.Wood.YOUNG || open == ForestFloor.Wood.NONE;
            assert closed != ForestFloor.Wood.YOUNG;
            assert ForestFloor.wood(forest, 0, 0, 1, draw) == ForestFloor.Wood.NONE;
            float tree = ForestFloor.treeRecovery(1, draw), herb = ForestFloor.herbRecovery(1, draw);
            assert tree >= 0 && tree < herb && herb <= 1;
            assert ForestFloor.treeRecovery(0, draw) == 1 && ForestFloor.herbRecovery(0, draw) == 1;
        }
        assert flowers > 1000 && edgeFerns > 2000 && moss > 3000;
        assert young > 0 && snags > 0 && logs > 0;
        assert ForestFloor.bankFactor(1, 0, true) == 1 && ForestFloor.bankFactor(3, 0, true) == 0;
        assert ForestFloor.bankFactor(1, .36, true) == 0 && ForestFloor.bankFactor(1, .36, false) > 0;
        assert ForestFloor.bankFactor(1, .95, false) == 0 && ForestFloor.bankFactor(1, Double.NaN, false) == 0;
        for (int d = 1; d < 4; d++) {
            assert ForestFloor.bankFactor(d, .1, false) > ForestFloor.bankFactor(d + 1, .1, false);
            assert ForestFloor.bankFactor(d, .2, false) > ForestFloor.bankFactor(d, .4, false);
        }
        // Same climate and height. Only the windward gradient supplies the additional mist.
        Sample mist = new Sample(13, .90f, 9, 1.35f, .41f);
        var windward = StandClimate.at(mist, 1500, new Hillslope(-.41f, 0), 37, 19, 27, 1);
        var oldFlat = StandClimate.at(mist, 1500, Hillslope.FLAT, 37, 19, 27, 1);
        assert windward.cloud() > oldFlat.cloud();
        float between = .325f * (windward.cloud() + oldFlat.cloud());
        assert windward.understory(grass, between) != oldFlat.understory(grass, between);
        System.out.printf("Forest floor per 10000 candidates: flowers=%d edgeFerns=%d moss=%d young=%d snags=%d logs=%d%n",
                flowers, edgeFerns, moss, young, snags, logs);
    }

    private static float sheltered(StandClimate s, float base) {
        return CanopyPolicy.shelteredChance(base, s.treeChance(base), s.survival(), s.winter(), s.wind(), s.clearing());
    }

    private static Sample slope(float metres, float regional, float rain) {
        return EcologyClassifier.select(19, 27, metres, .12f, false, regional, rain, 1000, true).sample();
    }

    private static float treeChance(Sample s, float metres, Hillslope slope) {
        var wet = WetlandEcology.weights(s);
        if (s.biomeId() >= 17 || s.biomeId() == 11 || s.biomeId() == 0) return 0;
        var stand = StandClimate.at(s, metres, slope, 37, 19, 27, 1);
        float base = CanopyPolicy.baseChance(s, wet, metres, 37, 19, 27, 1)
                * Habitat.density(Habitat.maturity(37, 19, 27, 1), s)
                * CanopyPolicy.alpineFactor(s, metres, stand != null);
        return stand == null ? base : sheltered(stand, base);
    }

    private static void regionalForest() {
        var exposed = new Hillslope(-.4f, 0);
        var lee = new Hillslope(.3f, 0);
        var mild = slope(3000, 24, 1600);
        var cold = slope(3000, 4.5f, 1600);
        var dry = slope(3000, 24, 320);
        assert mild.temperature() > 10 && cold.temperature() < -5;
        assert mild.temperature() == EcologyClassifier.independentTemperature(3000, 24, 1600, 1000);
        assert treeChance(mild, 3000, lee) > treeChance(cold, 3000, lee);
        assert treeChance(mild, 3000, lee) > treeChance(dry, 3000, lee);
        assert treeChance(cold, 3000, lee) > treeChance(cold, 3000, exposed);
        assert treeChance(slope(800, -12, 1100), 800, lee) == 0;
        assert treeChance(slope(3700, 25, 1500), 3700, lee) > 0;
        float previous = 1;
        for (int h=1000; h<=4000; h+=20) {
            Sample s = slope(h, 4.5f, 1600);
            float next = treeChance(s, h, exposed);
            assert next <= previous+.000001f : h + " " + previous + " " + next;
            previous=next;
        }
        assert previous == 0;
        var moist = new Sample(14, .8f, 9, 1.8f, .14f);
        var drier = new Sample(14, .8f, 9, 1.0f, .14f);
        assert StandClimate.at(moist, 930, exposed, 37, 19, 27, 1).cloud()
                > StandClimate.at(drier, 930, exposed, 37, 19, 27, 1).cloud();
        var sparse = new Sample(16, .09f, -5, .9f, .30f);
        assert CanopyPolicy.alpineFactor(sparse, 3000, true) == 1;
        assert CanopyPolicy.alpineFactor(sparse, 3000, false)
                == FeatureEcologyMath.alpineTreeEstablishment(3000, -5, .09f);
        var wet = WetlandEcology.weights(mild);
        int newPines = 0, oldPines = 0;
        for (int k=0;k<2048;k++) {
            float r = k/2048f;
            assert CanopyPolicy.dryForm(mild, wet, 300, false, r, true)
                    == CanopyPolicy.dryForm(mild, wet, 300, false, r);
            if (CanopyPolicy.dryForm(mild, wet, 3000, false, r, true) == Form.PINE) newPines++;
            if (CanopyPolicy.dryForm(mild, wet, 3000, false, r, false) == Form.PINE) oldPines++;
        }
        assert newPines < oldPines;
        System.out.printf(java.util.Locale.ROOT,
                "PASS regional 3000m warm/cold %.2f/%.2f C, attempts warm/cold/ridge/dry %.4f/%.4f/%.4f/%.4f, pine %d->%d%n",
                mild.temperature(), cold.temperature(), treeChance(mild,3000,lee), treeChance(cold,3000,lee),
                treeChance(cold,3000,exposed), treeChance(dry,3000,lee), oldPines, newPines);
    }

    private static void independentStands() {
        var ridge = new Hillslope(-.40f, 0);
        var lee = new Hillslope(.40f, 0);
        var frost = new Sample(12, .82f, -7, 1.29f, .35f);
        var mist = new Sample(14, .87f, 8, 1.7f, .21f);
        var sand = new Sample(8, .03f, 23, .41f, .15f);
        var meadow = new Sample(3, .13f, 12, .78f, .10f);
        for (int id : new int[]{0, 11, 17, 18, 19, 20, 21, 22, 23})
            assert StandClimate.at(new Sample(id, .7f, 5, 1, .1f), 1850, ridge, 101, 2, 4, 1) == null;
        assert StandClimate.at(mist, 0, ridge, 101, 2, 4, 1) == null;
        assert StandClimate.at(new Sample(2, .4f, 20, .8f, .1f, .3f, 0), 92, ridge, 101, 2, 4, 1) == null;
        assert StandClimate.at(new Sample(1, .7f, 14, 1, .01f, 0, .3f), 120, ridge, 101, 2, 4, 1) == null;
        int clear = 0, podzol = 0, scrub = 0, pruned = 0, sheltered = 0;
        for (int x=-32; x<32; x++) for (int z=-32; z<32; z++) {
            var exposed = StandClimate.at(frost, 2430, ridge, 101, x, z, 1);
            var protectedSlope = StandClimate.at(frost, 2430, lee, 101, x, z, 1);
            var cloud = StandClimate.at(mist, 1470, ridge, 101, x, z, 1);
            var dry = StandClimate.at(sand, 370, lee, 101, x, z, 1);
            var field = StandClimate.at(meadow, 340, lee, 101, x, z, 1);
            assert exposed.treeChance(.2f) < protectedSlope.treeChance(.2f);
            assert sheltered(exposed, .2f) == exposed.treeChance(.2f);
            assert sheltered(protectedSlope, 0) == 0;
            assert sheltered(protectedSlope, .2f) <= .200001f;
            if (protectedSlope.clearing() == 0) assert sheltered(protectedSlope, .2f) > protectedSlope.treeChance(.2f);
            assert sheltered(cloud, .2f) == cloud.treeChance(.2f);
            assert sheltered(field, .2f) == field.treeChance(.2f);
            assert sheltered(dry, .2f) == dry.treeChance(.2f);
            assert exposed.treeChance(.2f) < StandClimate.at(frost, 410, ridge, 101, x, z, 1).treeChance(.2f);
            assert cloud.cloud() > .85f && cloud.scrubChance() == 0 && dry.cloud() == 0;
            assert field.meadow() > .9f && dry.scrubChance() <= .037f;
            assert protectedSlope.understory(GroundcoverKind.NONE, 0) == GroundcoverKind.NONE;
            assert cloud.tree(Form.MANGROVE, .1f, .3f) == Form.MANGROVE;
            assert cloud.soil(SurfaceMaterial.STONE) == SurfaceMaterial.STONE;
            assert dry.soil(SurfaceMaterial.SAND) == SurfaceMaterial.SAND;
            assert exposed.equals(StandClimate.at(frost, 2430, ridge, 101, x*3, z*3, 3));
            float roll = (FeatureEcologyMath.decorationSeed(101, x, z, 8271) >>> 40) * 0x1.0p-24f;
            if (cloud.treeChance(.2f) < .15f) clear++;
            if (protectedSlope.soil(SurfaceMaterial.GRASS) == SurfaceMaterial.PODZOL) podzol++;
            if (roll < dry.scrubChance()) scrub++;
            if (exposed.tree(Form.SPRUCE, .6f, roll) == Form.SHORT_SPRUCE) pruned++;
            if (protectedSlope.tree(Form.SPRUCE, .6f, roll) == Form.SHORT_SPRUCE) sheltered++;
        }
        assert clear > 0 && clear < 1500 && podzol > 0 && podzol < 3500;
        assert scrub > 0 && scrub < 185 && pruned > 2 * sheltered;
        System.out.printf("PASS independent stands per 4096: clearings=%d litter=%d scrubAttempts=%d pruned=%d/%d%n",
                clear,podzol,scrub,pruned,sheltered);
    }

    public static void main(String[] args) {
        forestEdges();
        forestFloor();
        regionalForest();
        assert CanopyPolicy.shortSpruceHeight(0) == 3 && CanopyPolicy.shortSpruceHeight(.99f) == 5;
        assert CanopyPolicy.shortSpruceLeaf(0, 0, 1) == 0;
        assert CanopyPolicy.shortSpruceLeaf(0, 0, -1) == 2;
        assert CanopyPolicy.shortSpruceLeaf(-1, 1, 2) == 0 && CanopyPolicy.shortSpruceLeaf(1, 1, 2) == 2;
        independentStands();
        var cold = new Sample(18, .06f, -9, .65f, .36f);
        var cliff = new Sample(14, .14f, 4, .72f, .96f);
        var woods = new Sample(1, .85f, 13, 1.26f, .07f);
        var dry = new Sample(11, 0, 27, .10f, .02f);
        var lee = new Hillslope(.45f, .12f);
        var exposed = new Hillslope(-.45f, .12f);
        short[][] plane = new short[17][23];
        for (int z = 0; z < plane.length; z++)
            for (int x = 0; x < plane[z].length; x++) plane[z][x] = (short) (630 - 3 * x + z);
        for (int z = 0; z < plane.length; z++)
            for (int x = 0; x < plane[z].length; x++)
                assert Hillslope.at(plane, x, z, 4).equals(new Hillslope(.75f, -.25f));
        int rocks = 0, erratics = 0, crossing = 0, leeSnow = 0, windSnow = 0, young = 0, old = 0;
        for (int x = -128; x < 128; x++) for (int z = -128; z < 128; z++) {
            int h = lee.debrisHeight(cliff, 93, x, z, false);
            int ice = lee.debrisHeight(cold, 93, x, z, true);
            assert h >= 0 && h <= 4 && ice >= 0 && ice <= 4;
            assert lee.debrisHeight(woods, 93, x, z, false) == 0;
            if (h > 0) rocks++;
            if (ice > 0) erratics++;
            if ((x & 15) == 0 && ice > 0 && lee.debrisHeight(cold, 93, x - 1, z, true) > 0) crossing++;
            int drift = lee.snowLayers(cold, .12f, 93, x, z, 2, false);
            int scoured = exposed.snowLayers(cold, .12f, 93, x, z, 2, false);
            assert drift >= scoured && scoured >= 1 && drift <= 7;
            assert lee.snowLayers(cold, .12f, 93, x, z, 2, true) <= drift;
            assert lee.snowLayers(dry, 0, 93, x, z, 2, false) == 1;
            leeSnow += drift;
            windSnow += scoured;
            float age = Habitat.maturity(-44, x, z, 2);
            assert age >= 0 && age <= 1;
            assert Math.abs(age - Habitat.maturity(-44, x + 1, z, 2)) < .17f;
            if (age < .25f) young++;
            if (age > .75f) old++;
            assert Hillslope.soilDepth(woods, .4f, age) > Hillslope.soilDepth(cliff, .4f, age);
        }
        assert rocks > 200 && rocks < 4000 && erratics > 70 && erratics < 1700 && crossing > 2;
        assert young > 900 && old > 900 && leeSnow > 2 * windSnow;
        assert Habitat.succession(Form.OAK, woods, .1f, .35f) == Form.BIRCH;
        assert Habitat.succession(Form.OAK, woods, .95f, .35f) == Form.SPREADING_OAK;
        assert Habitat.succession(Form.SPRUCE, cliff, .45f, .15f) == Form.SHORT_SPRUCE;
        assert Habitat.succession(Form.MANGROVE, woods, .2f, .2f) == Form.MANGROVE;
        assert Habitat.density(.5f, woods) > Habitat.density(.1f, woods);
        assert Habitat.suitability(Fauna.HORSE, 4, 2, false, false, false) < .1f;
        assert Habitat.suitability(Fauna.HORSE, 0, 0, false, false, false) == 1;
        assert Habitat.suitability(Fauna.AMPHIBIAN, 0, 0, true, false, false) == 1;
        assert Habitat.suitability(Fauna.AMPHIBIAN, 0, 0, false, false, false) < .2f;
        assert Habitat.suitability(Fauna.FOREST, 3, 0, false, false, false)
                > Habitat.suitability(Fauna.FOREST, 0, 0, false, false, false);
        assert AtmosphereMath.mist(woods, 1, 1) > AtmosphereMath.mist(woods, 0, 0);
        assert AtmosphereMath.mist(dry, 1, 1) == 0;
        System.out.printf("PASS 65536 columns, rockfall=%d erratic=%d boundary=%d snow=%d/%d young=%d old=%d%n",
                rocks, erratics, crossing, leeSnow, windSnow, young, old);
    }
}
