package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.SurfaceMaterial.*;

/** Standalone checks for coordinate-continuous ecological decoration fields. */
public final class FeatureEcologyMathTest {
    public static void main(String[] args) {
        long seed = 91357L;
        checkSoilMoisture(seed);
        checkCoordinateChance(seed);
        checkLandscape();
        checkConnectedSoils();
        checkSharedWater();
        checkWetlandContinuity();
        checkCoastalSedimentField();
        checkPlannedWetlandMargins();
        checkFreshwaterWetlandShoreProfile();
        checkColdMargins(seed);
        checkNativeWetlandGroundcover();
        checkWarmFloorAndLooseCaps();
        for (int x = -192; x <= 192; x++) {
            float value = FeatureEcologyMath.broadPatch(seed, x, x * 3, 48);
            require(value >= 0.0F && value <= 1.0F, "noise must remain normalized");
            float moisture = FeatureEcologyMath.surfaceMoisture(0.0F, seed, x, x * 3, 2);
            require(moisture >= 0.0F && moisture <= 2.0F, "surface moisture must remain in source range");
        }
        checkSpecies(-5.0F, 0.9F, true, false, false, "cold");
        checkSpecies(15.0F, 0.9F, false, false, false, "temperate");
        checkSpecies(28.0F, 0.4F, false, true, false, "warm dry");
        checkSpecies(28.0F, 1.6F, false, false, true, "warm wet");
        require(FeatureEcologyMath.coastalTropicalCanopy(27, .9f, .12f, .5f),
                "humid gentle tropical coast must allow a closed canopy");
        require(!FeatureEcologyMath.coastalTropicalCanopy(27, .55f, .12f, .5f),
                "dry tropical coast must retain its acacia-capable woodland");
        require(!FeatureEcologyMath.coastalTropicalCanopy(27, .9f, .42f, .5f),
                "steep coast must not select a broadleaf shore canopy");
        require(!FeatureEcologyMath.coastalTropicalCanopy(27, .9f, .12f, .2f),
                "inland tropical woodland must retain its ordinary species mix");
        FeatureEcologyMath.SpeciesWeights below = FeatureEcologyMath.speciesWeights(16.9F, 0.7F);
        FeatureEcologyMath.SpeciesWeights above = FeatureEcologyMath.speciesWeights(17.1F, 0.7F);
        require(Math.abs(below.acacia() - above.acacia()) < 0.04F, "acacia eligibility must taper smoothly");
        FeatureEcologyMath.SpeciesWeights cool = FeatureEcologyMath.speciesWeights(21.9F, 0.9F);
        FeatureEcologyMath.SpeciesWeights hot = FeatureEcologyMath.speciesWeights(22.1F, 0.9F);
        require(Math.abs(cool.spruce() - hot.spruce()) < 0.05F && Math.abs(cool.pine() - hot.pine()) < 0.05F,
                "conifer eligibility must taper smoothly");
        FeatureEcologyMath.SpeciesWeights jungleBelow = FeatureEcologyMath.speciesWeights(19.9F, 1.4F);
        FeatureEcologyMath.SpeciesWeights jungleAbove = FeatureEcologyMath.speciesWeights(20.1F, 1.4F);
        require(Math.abs(jungleBelow.jungle() - jungleAbove.jungle()) < 0.04F, "jungle eligibility must taper smoothly");
        System.out.println("FeatureEcologyMathTest: PASS");
    }

    private static void checkSharedWater() {
        int[][] plane = new int[17][17];
        int[] calls = {0};
        var search = new FeatureEcologyMath.WetlandSearch((x, z) -> {
            calls[0]++;
            return plane[x][z];
        });
        search.reset(8, 8, 0);
        require(search.shoulder() == 0 && calls[0] == 40, "four empty rings");
        require(search.nearest() == 0 && search.nearest() == 0 && calls[0] == 144, "do not repeat an empty lookup");
        plane[8][2] = 72;
        search.reset(8, 8, 0);
        require(search.shoulder() == 0 && search.nearest() == 72 && search.distance() == 6,
                "resume an empty bank search at the next ring");
        plane[7][8] = 69;
        search.reset(8, 8, 0);
        require(search.shoulder() == 69 && search.nearest() == 69, "single water plane");
        plane[9][8] = 70;
        search.reset(8, 8, 0);
        require(search.shoulder() == 0 && search.nearest() == 69, "conflict retains the first water level");
        plane[7][8] = 63;
        search.reset(8, 8, 0);
        int before = calls[0];
        require(search.shoulder() == 0 && search.nearest() == 63 && calls[0] == before + 1,
                "the tidal edge stops on the first hit");
        search.reset(8, 8, 63);
        require(search.nearest() == 63 && calls[0] == before + 1, "use the local water without another search");
    }

    private static void checkColdMargins(long seed) {
        require(FeatureEcologyMath.alpineTreeEstablishment(3200, -4.1F, .013F) == 0,
                "a sparse exposed high shelf cannot establish a full-sized spruce");
        require(FeatureEcologyMath.alpineTreeEstablishment(3200, -4.1F, .41F) == 1
                        && FeatureEcologyMath.alpineTreeEstablishment(1200, -5, .013F) == 1
                        && FeatureEcologyMath.alpineTreeEstablishment(3200, 3, .013F) == 1,
                "dense upland woodland, cold lowland and warm mountain stands retain their placement chance");
        float open = FeatureEcologyMath.alpineTreeEstablishment(3200, -4.1F, .06F);
        float sheltered = FeatureEcologyMath.alpineTreeEstablishment(3200, -4.1F, .12F);
        require(open > 0 && open < sheltered && sheltered < 1, "establishment must taper through the ecotone");
        boolean gap = false, deep = false, intermediate = false, ledgeOnly = false, shifted = false;
        for (int x = -64; x <= 64; x++) for (int z = -64; z <= 64; z++) {
            int reach = FeatureEcologyMath.dryGroveSnowReach(seed, x, z);
            int ledge = FeatureEcologyMath.dryGroveLedgeReach(seed, x, 168, z);
            require(reach >= 0 && reach <= 7, "snow drift must stay at the dry margin");
            require(ledge >= 0 && ledge <= 7, "ledge tongues must stay at the dry margin");
            gap |= reach == 0 && ledge == 0;
            ledgeOnly |= reach == 0 && ledge >= 4;
            shifted |= ledge != FeatureEcologyMath.dryGroveLedgeReach(seed, x, 169, z);
            deep |= reach == 7;
            intermediate |= reach > 0 && reach < 7;
        }
        require(gap && deep && intermediate, "the same landscape must retain dry pockets and variable snow margins");
        require(ledgeOnly && shifted, "local tongues must cross the horizontal margin and shift on successive shelves");
    }

    private static void checkFreshwaterWetlandShoreProfile() {
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(69, 68, 1, 0, .1F, 1F) == 67,
                "even the steep end of the profile starts flush with the visible water");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(69, 68, 1, 0, .1F, .2F) == 67,
                "a low shoulder may sit flush with the water without excavating below it");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(72, 68, 2, 0, .1F, .5F) == 67,
                "the shallow side can carry a second exposed bench cell");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(72, 68, 3, 0, .1F, .2F) == 68,
                "outer shoulder must allow the low variation branch");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(72, 68, 3, 0, .1F, .8F) == 69,
                "outer shoulder must allow the high variation branch");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(67, 68, 1, 0, .1F, .5F) == 67,
                "already low bank must be retained");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(73, 68, 1, 0, .1F, .5F) == 73,
                "five-block bank must remain outside the narrow shore rule");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(70, 68, 0, 0, .1F, .5F) == 70,
                "noncontact pool must not gain a shore shelf");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(70, 68, 1, .4F, .1F, .5F) == 70,
                "marine plan must retain the coastal profile");
        require(FeatureEcologyMath.freshwaterWetlandShoreTop(70, 68, 1, 0, .36F, .5F) == 70,
                "steep bank must remain untouched");
    }

    private static void checkConnectedSoils() {
        for (int scale : new int[]{1, 2, 3, 4, 5, 6}) {
            int mixed = 0, windows = 0, same = 0, pairs = 0;
            for (int z0 = -256; z0 < 256; z0 += 16) for (int x0 = -256; x0 < 256; x0 += 16) {
                boolean sand = false, grass = false;
                for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
                    int x = x0 + dx, z = z0 + dz;
                    var material = FeatureEcologyMath.surfaceMaterial(28, .26f, .1f, 0, 91357, x, z, scale);
                    sand |= material == FeatureEcologyMath.SurfaceMaterial.SAND;
                    grass |= material == FeatureEcologyMath.SurfaceMaterial.GRASS;
                    if (material == FeatureEcologyMath.surfaceMaterial(28, .26f, .1f, 0, 91357, x + 1, z, scale)) same++;
                    pairs++;
                }
                if (sand && grass) mixed++;
                windows++;
            }
            float fraction = mixed / (float) windows;
            System.out.printf("soil mosaic scale=%d mixed-16-block-windows=%.3f adjacent-agreement=%.3f%n",
                    scale, fraction, same / (float) pairs);
            // The previous >30% mixed-window requirement rewarded painted islands on flat soil.
            // Relief coverage and contour response are tested separately in ReliefSurfaceTest.
            require(fraction < .30f, "flat terrain must not produce a carpet of small disconnected soil islands");
            require(same / (float) pairs > .95f, "soil lenses must remain connected across adjacent columns");
        }
    }

    private static void checkLandscape() {
        checkSurfaceTransition();
        checkSurfaceCoordinates();
        checkSurfaceExclusions();
        checkTreeLandscape();
    }

    private static void checkSurfaceTransition() {
        float[] moistureSweep = {.12f, .18f, .22f, .26f, .30f, .33f, .38f};
        for (long seed : new long[]{91357L, 0L, -71421L}) {
            MaterialFractions previous = null;
            MaterialFractions[] sweep = new MaterialFractions[moistureSweep.length];
            for (int i = 0; i < moistureSweep.length; i++) {
                sweep[i] = sampleMaterials(seed, moistureSweep[i]);
                if (previous != null) {
                    require(sweep[i].sand <= previous.sand,
                            "sand fraction must recede monotonically through the desert margin");
                }
                previous = sweep[i];
            }
            require(sweep[0].sand == 1.0f, "deep hot desert must remain entirely sand");
            require(sweep[3].sand > .20f && sweep[3].coarse > .01f && sweep[3].grass > .01f,
                    "desert margin must contain interleaved sand, coarse dirt, and grass");
            require(sweep[5].grass > .80f && sweep[5].coarse > .01f && sweep[5].coarse < .20f,
                    "dry grassland must retain a grass matrix with limited exposed soil");
            MaterialFractions below = sampleMaterials(seed, .299f);
            MaterialFractions above = sampleMaterials(seed, .301f);
            require(below.sand > 0 && above.sand > 0 && below.difference(above) < .15f,
                    "desert margin must not jump at the former 0.30 moisture cutoff");
            System.out.printf("surface transition seed=%d deep=%.3f margin=%.3f/%.3f/%.3f dry=%.3f/%.3f/%.3f cutoff-delta=%.3f%n",
                    seed, sweep[0].sand, sweep[3].sand, sweep[3].coarse, sweep[3].grass,
                    sweep[5].sand, sweep[5].coarse, sweep[5].grass, below.difference(above));
        }
    }

    private static MaterialFractions sampleMaterials(long seed, float moisture) {
        int sand = 0, coarse = 0, grass = 0, total = 0;
        for (int x = -2048; x <= 2048; x += 16) {
            for (int z = -2048; z <= 2048; z += 16) {
                var material = FeatureEcologyMath.surfaceMaterial(28, moisture, .1f, 0, seed, x, z, 2);
                if (material == FeatureEcologyMath.SurfaceMaterial.SAND) sand++;
                if (material == FeatureEcologyMath.SurfaceMaterial.COARSE_DIRT) coarse++;
                if (material == FeatureEcologyMath.SurfaceMaterial.GRASS) grass++;
                total++;
            }
        }
        return new MaterialFractions(sand / (float) total, coarse / (float) total, grass / (float) total);
    }

    private static void checkSurfaceCoordinates() {
        long seed = -71421L;
        int changes = 0, edges = 0;
        for (int z = -257; z <= 257; z += 17) {
            var previous = FeatureEcologyMath.surfaceMaterial(28, .28f, .1f, 0, seed, -513, z, 2);
            for (int x = -512; x <= 512; x++) {
                var material = FeatureEcologyMath.surfaceMaterial(28, .28f, .1f, 0, seed, x, z, 2);
                require(material == FeatureEcologyMath.surfaceMaterial(28, .28f, .1f, 0, seed, x, z, 2),
                        "material selection must not depend on repeated or chunk-split evaluation");
                if (material != previous) changes++;
                previous = material;
                edges++;
            }
        }
        require(changes > 0 && changes < edges * .08f,
                "adjacent columns must form coherent regions without per-column speckle");
        int min = -130, max = 129, width = max - min + 1;
        FeatureEcologyMath.SurfaceMaterial[] whole = new FeatureEcologyMath.SurfaceMaterial[width * width];
        for (int z = min; z <= max; z++) {
            for (int x = min; x <= max; x++) {
                whole[(z - min) * width + x - min] =
                        FeatureEcologyMath.surfaceMaterial(28, .28f, .1f, 0, seed, x, z, 2);
            }
        }
        for (int chunkZ = Math.floorDiv(max, 16); chunkZ >= Math.floorDiv(min, 16); chunkZ--) {
            for (int chunkX = Math.floorDiv(max, 16); chunkX >= Math.floorDiv(min, 16); chunkX--) {
                for (int localZ = 15; localZ >= 0; localZ--) {
                    for (int localX = 15; localX >= 0; localX--) {
                        int x = chunkX * 16 + localX, z = chunkZ * 16 + localZ;
                        if (x < min || x > max || z < min || z > max) continue;
                        require(whole[(z - min) * width + x - min]
                                        == FeatureEcologyMath.surfaceMaterial(28, .28f, .1f, 0, seed, x, z, 2),
                                "chunk partition and traversal order must not change the global material field");
                    }
                }
            }
        }
        for (int modelX = -513; modelX <= 513; modelX += 19) {
            int modelZ = modelX * -3;
            for (float moisture : new float[]{.18f, .28f, .33f}) {
                var scaleTwo = FeatureEcologyMath.surfaceMaterialAt(28, moisture, .1f, 0, 0,
                        seed, modelX * 2, modelZ * 2, 2);
                var scaleOne = FeatureEcologyMath.surfaceMaterialAt(28, moisture, .1f, 0, 0,
                        seed, modelX, modelZ, 1);
                require(scaleTwo == scaleOne, "material field must preserve model-space scale below the fine-patch cap");
            }
        }
    }

    private static void checkSurfaceExclusions() {
        for (long seed : new long[]{91357L, 0L, -71421L}) {
            for (int x = -1024; x <= 1024; x += 31) {
                int z = x * -2 + 7;
                require(FeatureEcologyMath.surfaceMaterial(0, .2f, .1f, .05f, seed, x, z, 2)
                                != FeatureEcologyMath.SurfaceMaterial.SAND,
                        "cold grassland must exclude warm-arid sand while allowing tundra soil");
                require(FeatureEcologyMath.surfaceMaterial(10, .12f, .1f, 0, seed, x, z, 2)
                                != FeatureEcologyMath.SurfaceMaterial.SAND,
                        "sand eligibility must remain excluded at the warm-climate boundary");
                require(FeatureEcologyMath.surfaceMaterial(14, .12f, .1f, 0, seed, x, z, 2)
                                == FeatureEcologyMath.SurfaceMaterial.SAND,
                        "moderately warm deep desert must retain its sand substrate");
                require(FeatureEcologyMath.surfaceMaterial(28, 1.5f, .1f, .9f, seed, x, z, 2)
                                == FeatureEcologyMath.SurfaceMaterial.GRASS,
                        "humid tropical floor must exclude sand, coarse dirt, and conifer podzol");
            }
        }
    }

    private static void checkTreeLandscape() {
        for (long seed : new long[]{91357L, 0L, -71421L}) {
            float minWoodland = 1, maxWoodland = 0;
            for (int x = -2048; x <= 2048; x += 16) {
                for (int z = -2048; z <= 2048; z += 16) {
                    float chance = FeatureEcologyMath.treePlacementChance(.3f, seed, x, z, 2);
                    minWoodland = Math.min(minWoodland, chance);
                    maxWoodland = Math.max(maxWoodland, chance);
                    require(chance >= 0 && chance <= .5f, "bounded placement probability");
                    require(Math.abs(chance - FeatureEcologyMath.treePlacementChance(.3f, seed, x + 1, z, 2)) < .01f,
                            "groves must not flicker between adjacent columns");
                    require(FeatureEcologyMath.treePlacementChance(0, seed, x, z, 2) == 0,
                            "treeless climate must remain treeless");
                    require(chance == FeatureEcologyMath.treePlacementChance(.3f, seed, x / 2 * 5, z / 2 * 5, 5),
                            "grove field must preserve model-space scale");
                }
            }
            require(maxWoodland > minWoodland * 4, "woodland needs distinguishable groves and openings");
        }
    }

    private record MaterialFractions(float sand, float coarse, float grass) {
        float difference(MaterialFractions other) {
            return Math.abs(sand - other.sand) + Math.abs(coarse - other.coarse) + Math.abs(grass - other.grass);
        }
    }

    private static void checkWarmFloorAndLooseCaps() {
        var grass = FeatureEcologyMath.SurfaceMaterial.GRASS;
        var stone = FeatureEcologyMath.SurfaceMaterial.STONE;
        var moist = new com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample(9, .85f, 28, 1.65f, .12f);
        var clearing = new com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample(9, .1f, 28, 1.65f, .12f);
        var boreal = new com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample(4, .85f, 1, 1.65f, .12f);
        int litter = 0, contacts = 0;
        long seed = 8984794872968810960L;
        for (int z = -128; z < 128; z++) {
            boolean last = false;
            for (int x = -128; x < 128; x++) {
                float patch = FeatureEcologyMath.broadPatch(seed ^ 0x47524f5645424544L, x, z, 11);
                var old = FeatureEcologyMath.surfaceMaterial(28, 1.65f, .12f, .85f, 300, seed, x, z, 1);
                require(old == grass, "legacy tropical soil");
                boolean leaf = FeatureEcologyMath.warmForestFloor(old, moist, patch, seed, x, z, 1)
                        == FeatureEcologyMath.SurfaceMaterial.COARSE_DIRT;
                if (leaf) litter++;
                if (leaf && last) contacts++;
                last = leaf;
                require(FeatureEcologyMath.warmForestFloor(grass, clearing, patch, seed, x, z, 1) == grass, "clearing");
                require(FeatureEcologyMath.warmForestFloor(grass, boreal, patch, seed, x, z, 1) == grass, "cold forest");
                require(FeatureEcologyMath.warmForestFloor(stone, moist, patch, seed, x, z, 1) == stone, "bedrock");
            }
        }
        require(litter > 2000 && litter < 30000 && contacts > litter * .7, "connected warm litter");
        require(FeatureEcologyMath.fragmentDrop(d -> d < 3, d -> d == 3) == 2, "winter rock");
        require(FeatureEcologyMath.fragmentDrop(d -> d < 2, d -> d == 2) == 1, "basin rock");
        require(FeatureEcologyMath.fragmentDrop(d -> false, d -> true) == 0, "supported");
        require(FeatureEcologyMath.fragmentDrop(d -> d < 2, d -> d == 3) == 0, "intervening water");
        require(FeatureEcologyMath.fragmentDrop(d -> true, d -> false) == 0, "deep opening");
        System.out.printf("Warm stand: litter %d / 65536, adjacent pairs %d%n", litter, contacts);
    }

    private static void checkSoilMoisture(long seed) {
        for (int scale : new int[]{2, 5}) {
            int cell = 64 * scale;
            float repeated = FeatureEcologyMath.surfaceMoisture(.50F, seed, 101, -73, scale);
            require(repeated == FeatureEcologyMath.surfaceMoisture(.50F, seed, 101, -73, scale),
                    "soil moisture must be deterministic");
            for (int x = -2 * cell; x <= 2 * cell; x += 7) {
                for (int z = -2 * cell; z <= 2 * cell; z += 11) {
                    float cold = FeatureEcologyMath.surfaceMoisture(.50F, seed, x, z, scale);
                    float desert = FeatureEcologyMath.surfaceMoisture(.10F, seed, x, z, scale);
                    require(cold > .40F, "cold grassland must not gain coarse-dirt islands");
                    require(desert < .22F, "desert must remain eligible for sand");
                    require(Math.abs(cold - FeatureEcologyMath.surfaceMoisture(.50F, seed, x + 1, z, scale)) < .003F,
                            "adjacent soil moisture must vary gently");
                }
            }
            checkFarSeam(seed, 29_000_000, cell);
            checkFarSeam(seed, -29_000_000, cell);
        }
        for (int modelX = -193; modelX <= 193; modelX += 13) {
            int modelZ = modelX * 3;
            float scaleTwo = FeatureEcologyMath.surfaceMoisture(.50F, seed, modelX * 2, modelZ * 2, 2);
            float scaleFive = FeatureEcologyMath.surfaceMoisture(.50F, seed, modelX * 5, modelZ * 5, 5);
            require(scaleTwo == scaleFive, "matching model positions must retain soil moisture across scales");
        }
        float[] whole = new float[385];
        for (int x = -192; x <= 192; x++) whole[x + 192] = FeatureEcologyMath.surfaceMoisture(.50F, seed, x, -73, 2);
        for (int x = -192; x < 0; x++)
            require(whole[x + 192] == FeatureEcologyMath.surfaceMoisture(.50F, seed, x, -73, 2),
                    "negative-coordinate split must retain soil moisture");
        for (int x = 0; x <= 192; x++)
            require(whole[x + 192] == FeatureEcologyMath.surfaceMoisture(.50F, seed, x, -73, 2),
                    "positive-coordinate split must retain soil moisture");
    }

    private static void checkCoordinateChance(long seed) {
        long salt = 0x47524E534F494CL;
        for (int x = -193; x <= 193; x += 7) for (int z = -191; z <= 191; z += 11) {
            boolean first = FeatureEcologyMath.coordinateChance(seed, x, z, salt, .37F);
            for (int repeat = 0; repeat < 20; repeat++)
                require(first == FeatureEcologyMath.coordinateChance(seed, x, z, salt, .37F),
                        "coordinate chance must ignore repeated native attempts");
            require(!FeatureEcologyMath.coordinateChance(seed, x, z, salt, 0),
                    "zero acceptance must always reject");
            require(FeatureEcologyMath.coordinateChance(seed, x, z, salt, 1),
                    "full acceptance must always allow");
        }
        int[] acceptedByPhase = new int[16];
        int[] sampledByPhase = new int[16];
        int changedSeeds = 0;
        for (int x = -512; x < 512; x++) for (int z = -64; z < 64; z++) {
            int phase = Math.floorMod(x, 16);
            sampledByPhase[phase]++;
            if (FeatureEcologyMath.coordinateChance(seed, x, z, salt, .25F)) acceptedByPhase[phase]++;
            if (FeatureEcologyMath.coordinateChance(seed, x, z, salt, .25F)
                    != FeatureEcologyMath.coordinateChance(seed + 1, x, z, salt, .25F)) changedSeeds++;
        }
        for (int phase = 0; phase < 16; phase++)
            require(Math.abs(acceptedByPhase[phase] / (float) sampledByPhase[phase] - .25F) < .04F,
                    "mod-16 phase must not bias stable acceptance");
        require(changedSeeds > 1000, "world seed must affect stable acceptance");
    }

    private static void checkFarSeam(long seed, int coordinate, int cell) {
        int seam = Math.floorDiv(coordinate, cell) * cell;
        float left = FeatureEcologyMath.surfaceMoisture(.50F, seed, seam - 1, coordinate, cell / 64);
        float right = FeatureEcologyMath.surfaceMoisture(.50F, seed, seam, coordinate, cell / 64);
        require(Math.abs(left - right) < .003F, "far cell boundary must remain smooth");
    }

    private static void checkSpecies(float temperature, float moisture, boolean conifers, boolean acacia, boolean jungle, String label) {
        FeatureEcologyMath.SpeciesWeights weights = FeatureEcologyMath.speciesWeights(temperature, moisture);
        require(weights.total() > 0.0F, label + " must retain an eligible species");
        if (conifers) {
            require(weights.spruce() > 0.0F && weights.pine() > 0.0F, label + " must permit conifers");
            require(weights.oak() == 0.0F && weights.birch() == 0.0F && weights.acacia() == 0.0F && weights.jungle() == 0.0F,
                    label + " must exclude incompatible broadleaf species");
        } else if (label.equals("temperate")) {
            require(weights.oak() > 0.0F && weights.birch() > 0.0F, "temperate must permit broadleaf trees");
            require(weights.acacia() == 0.0F && weights.jungle() == 0.0F, "temperate must exclude tropical trees");
        } else if (acacia) {
            require(weights.acacia() > 0.0F && weights.jungle() == 0.0F && weights.spruce() == 0.0F && weights.pine() == 0.0F,
                    label + " must select only compatible warm dry trees");
        } else if (jungle) {
            require(weights.jungle() > 0.0F && weights.acacia() == 0.0F && weights.spruce() == 0.0F && weights.pine() == 0.0F,
                    label + " must select only compatible warm wet trees");
        }
    }

    private static void checkWetlandContinuity() {
        float dry = FeatureEcologyMath.wetlandMudChance(0, 0, 0, 0, 18, .08f);
        float riparian = FeatureEcologyMath.wetlandMudChance(0, 0, 0, 1, 18, .08f);
        float swamp = FeatureEcologyMath.wetlandMudChance(0, 1, 0, 0, 18, .08f);
        float mangrove = FeatureEcologyMath.wetlandMudChance(0, 0, 1, 0, 18, .08f);
        require(dry == 0, "dry habitat must not create mud");
        require(riparian > dry && swamp > riparian && mangrove > swamp,
                "wetland soil influence must follow habitat strength");
        float a = FeatureEcologyMath.wetlandMudChance(0, .500f, 0, .25f, 18, .08f);
        float b = FeatureEcologyMath.wetlandMudChance(0, .501f, 0, .25f, 18, .08f);
        require(Math.abs(a - b) < .002f, "wetland soil transitions must be continuous");
        require(FeatureEcologyMath.wetlandMudChance(0, 1, 1, 1, -8, .08f) == 0,
                "cold ground must retain existing non-wetland surface policy");
        require(FeatureEcologyMath.wetlandMudChance(0, 1, 1, 1, 18, .8f) == 0,
                "steep ground must not receive wetland mud");
        checkWetlandSedimentCore();
        float bank = FeatureEcologyMath.wetlandBankPlantChance(1, 0, 0, 0, 18, .08f);
        require(bank > 0 && bank <= 1, "wet-bank plant chance must remain bounded");
    }

    /** Wetland soil follows the continuous habitat and wetness fields, not an
     * unrelated coordinate stencil. */
    private static void checkWetlandSedimentCore() {
        require(FeatureEcologyMath.wetlandSedimentCore(1, 0, .90f, .08f),
                "saturated freshwater core must use mud");
        require(FeatureEcologyMath.wetlandSedimentCore(0, 1, .90f, .08f),
                "saturated mangrove core must use mud");
        require(!FeatureEcologyMath.wetlandSedimentCore(1, 0, .49f, .08f),
                "raised dry wetland margin must retain grass");
        require(!FeatureEcologyMath.wetlandSedimentCore(1, 0, .90f, .55f),
                "steep wetland margin must retain its dry surface");
        require(!FeatureEcologyMath.wetlandSedimentCore(0, 0, 1, 0),
                "non-wetland terrain must not acquire mud");
        require(!FeatureEcologyMath.allowsDryTree(true, false),
                "saturated wetland must reject generic dry trees");
        require(!FeatureEcologyMath.allowsDryTree(false, true),
                "observed mud support must reject generic dry trees");
        require(FeatureEcologyMath.allowsDryTree(false, false),
                "raised dry grass support may retain generic dry trees");
    }

    private static void checkCoastalSedimentField() {
        checkDitheredCoastalHandoff();
        checkSandContactMix();
        checkReportedSiltFieldPotential();
        float[] negativeTile = new float[49], shiftedTile = new float[49];
        for (int z = 0; z < 7; z++) for (int x = 0; x < 7; x++) {
            // Global-space continuous habitat field, sampled at a negative tile
            // and after moving one source-cell east; alternating biome labels do
            // not enter this material kernel.
            negativeTile[z * 7 + x] = Math.max(0, 1 - Math.abs((-12 + x * 2) + 1) / 18F);
            shiftedTile[z * 7 + x] = Math.max(0, 1 - Math.abs((-10 + x * 2) + 1) / 18F);
        }
        float negative = FeatureEcologyMath.coastalMangroveSupport(negativeTile);
        float shifted = FeatureEcologyMath.coastalMangroveSupport(shiftedTile);
        require(Math.abs(negative - shifted) < .12F,
                "negative-coordinate source tiles must keep a smooth coastal support field");
        require(FeatureEcologyMath.coastalMangroveSupport(new float[49]) == 0,
                "zero mangrove field must not paint an ordinary ocean");
        float outer = FeatureEcologyMath.coastalMangroveAffinity(.20F, .20F, 2, 0);
        float inner = FeatureEcologyMath.coastalMangroveAffinity(.50F, .50F, 2, 0);
        float shallow = FeatureEcologyMath.coastalMangroveAffinity(.50F, .50F, 1, 0);
        require(inner > outer && shallow > inner,
                "one shared affinity must grade mangrove shelter and shallow relief continuously");
    }

    /** Final, per-column sediment selection must soften a depth contour while
     * leaving the adjacent mineral cores intact. */
    private static void checkDitheredCoastalHandoff() {
        int sand = 0, silt = 0, mud = 0;
        for (int x = -64; x < 64; x++) for (int z = -64; z < 64; z++) {
            // A broad supply transect is what the production feature samples;
            // a constant high value is a mud core, not a meaningful handoff.
            float supply = (x + 64) / 127F;
            var material = FeatureEcologyMath.ditheredCoastalSediment(.22F, .90F, 2, 1.0F, supply,
                    91357L, x, z);
            require(material == FeatureEcologyMath.ditheredCoastalSediment(.22F, .90F, 2, 1.0F, supply,
                            91357L, x, z),
                    "coastal dither must be independent of traversal and chunk boundaries");
            if (material == FeatureEcologyMath.CoastalSediment.SAND) sand++;
            else if (material == FeatureEcologyMath.CoastalSediment.SILT) silt++;
            else if (material == FeatureEcologyMath.CoastalSediment.MUD) mud++;
        }
        System.out.printf("coastal pocket composition sand=%d silt=%d mud=%d%n", sand, silt, mud);
        // This arbitrary transect may contain no lobe; silt is never a
        // mandatory stripe between every sand and mud contact.
        require(sand > 150 && mud > 150 && silt < 2048,
                "a coastal handoff must retain bounded mineral cores");
        int mudCoreSandLoss = 0, mudCoreSilt = 0, sandCoreLoss = 0, openOceanWrites = 0;
        for (int x = -64; x < 64; x++) for (int z = -64; z < 64; z++) {
            var core = FeatureEcologyMath.ditheredCoastalSediment(.90F, .90F, 1, 0, .90F,
                    91357L, x, z);
            if (core == FeatureEcologyMath.CoastalSediment.SAND) mudCoreSandLoss++;
            if (core == FeatureEcologyMath.CoastalSediment.SILT) mudCoreSilt++;
            var outer = FeatureEcologyMath.ditheredCoastalSediment(.20F, .90F, 4, 0, .50F,
                    91357L, x, z);
            if (outer != FeatureEcologyMath.CoastalSediment.SAND) sandCoreLoss++;
            if (FeatureEcologyMath.ditheredCoastalSediment(.90F, .02F, 1, 0, .50F,
                    91357L, x, z) != FeatureEcologyMath.CoastalSediment.NONE) openOceanWrites++;
        }
        System.out.printf("coastal final handoff sand=%d silt=%d mud=%d core-sand/silt-loss=%d/%d outer-loss=%d%n",
                sand, silt, mud, mudCoreSandLoss, mudCoreSilt, sandCoreLoss);
        require(mudCoreSandLoss == 0 && mudCoreSilt > 0 && mudCoreSilt < 4096 && sandCoreLoss == 0,
                "silt must form bounded mud-core deposits without eroding either mineral core");
        require(openOceanWrites == 0, "coastal dither must not extend into an unconnected ocean");
        checkCoastalContactConnectivity();
    }

    /** The final contact must read as patches and tongues, never as isolated
     * diagonal material checks.  Use a flat synthetic bed so this verifies the
     * field itself rather than hiding a bad threshold behind terrain relief. */
    private static void checkCoastalContactConnectivity() {
        final int size = 96;
        FeatureEcologyMath.CoastalSediment[][] field =
                new FeatureEcologyMath.CoastalSediment[size][size];
        for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) {
            float supply = x / (float) (size - 1);
            field[z][x] = FeatureEcologyMath.ditheredCoastalSediment(.22F, .90F, 2, 1.0F,
                    supply, 91357L, x - size / 2, z - size / 2);
        }
        int isolated = 0, siltBridges = 0;
        for (int z = 1; z < size - 1; z++) for (int x = 1; x < size - 1; x++) {
            FeatureEcologyMath.CoastalSediment center = field[z][x];
            if (center == FeatureEcologyMath.CoastalSediment.NONE) continue;
            if (field[z - 1][x] != center && field[z + 1][x] != center
                    && field[z][x - 1] != center && field[z][x + 1] != center)
                isolated++;
            if (center == FeatureEcologyMath.CoastalSediment.SILT
                    && ((isSandMudPair(field[z][x - 1], field[z][x + 1]))
                    || isSandMudPair(field[z - 1][x], field[z + 1][x])))
                siltBridges++;
        }
        require(isolated == 0,
                "coastal contact must not contain isolated material checks: " + isolated);
        require(siltBridges == 0,
                "silt must form sheltered pockets, never a one-column sand/mud outline: " + siltBridges);
    }

    private static void checkSandContactMix() {
        var sand = FeatureEcologyMath.CoastalSediment.SAND;
        var silt = FeatureEcologyMath.CoastalSediment.SILT;
        var mud = FeatureEcologyMath.CoastalSediment.MUD;
        var none = FeatureEcologyMath.CoastalSediment.NONE;
        require(FeatureEcologyMath.mixSandContact(mud, silt) == mud &&
                        FeatureEcologyMath.mixSandContact(silt, mud) == silt &&
                        FeatureEcologyMath.mixSandContact(none, silt) == none &&
                        FeatureEcologyMath.mixSandContact(silt, none) == silt,
                "dithering only exchanges sand with fines in a classified marine bed");
        // A flat, straight contact at a negative chunk boundary. A wavy but
        // still solid edge cannot contain two material reversals on a transect.
        int sandInFines = 0, finesInSand = 0, interleaved = 0;
        for (int z = -256; z < 256; z++) {
            var previous = sand;
            int switches = 0;
            for (int x = -24; x <= -8; x++) {
                int offset = FeatureEcologyMath.contactOffset(321L, x, z);
                var here = x < -16 ? sand : silt;
                var sampled = x + offset < -16 ? sand : silt;
                var result = FeatureEcologyMath.mixSandContact(here, sampled);
                require(Math.abs(offset) <= 5 && (x >= -21 && x < -11 || result == here),
                        "a uniform core beyond the contact must not acquire speckles");
                if (result != previous) switches++;
                if (here == sand && result == silt) finesInSand++;
                if (here == silt && result == sand) sandInFines++;
                previous = result;
            }
            if (switches > 1) interleaved++;
        }
        require(sandInFines > 0 && finesInSand > 0 && interleaved > 20,
                "a sand/fines contact must mix in both directions rather than move a hard line");
    }

    private static boolean isSandMudPair(FeatureEcologyMath.CoastalSediment left,
                                         FeatureEcologyMath.CoastalSediment right) {
        return (left == FeatureEcologyMath.CoastalSediment.SAND
                && right == FeatureEcologyMath.CoastalSediment.MUD)
                || (left == FeatureEcologyMath.CoastalSediment.MUD
                && right == FeatureEcologyMath.CoastalSediment.SAND);
    }

    /** The frozen report window retains sparse sheltered silt opportunities;
     * the replacement must not solve an outline by deleting the material. */
    private static void checkReportedSiltFieldPotential() {
        long seed = -150482944371831313L;
        int silt = 0;
        for (int x = -1920; x <= -1713; x++) for (int z = 1552; z <= 1711; z++) {
            float supply = FeatureEcologyMath.broadPatch(seed ^ 0x434F41535444CL, x, z, 48);
            if (FeatureEcologyMath.ditheredCoastalSediment(.22F, .90F, 2, 0.0F,
                    supply, seed, x, z) == FeatureEcologyMath.CoastalSediment.SILT)
                silt++;
        }
        System.out.printf("reported silt-window synthetic pockets=%d%n", silt);
        require(silt >= 32 && silt < 5000,
                "reported shore must retain sparse silt pockets without a dominant silt apron");
    }

    private static void checkPlannedWetlandMargins() {
        require(FeatureEcologyMath.plannedWetlandMargin(64, 65)
                        == FeatureEcologyMath.PlannedWetlandMargin.MUD,
                "the modeled wet floor must retain continuous mud");
        require(FeatureEcologyMath.plannedWetlandMargin(65, 65)
                        == FeatureEcologyMath.PlannedWetlandMargin.NONE,
                "raised banks must retain their normal surface policy");
        require(FeatureEcologyMath.plannedWetlandGroundcoverFactor(64, 65) == 0F
                        && FeatureEcologyMath.plannedWetlandGroundcoverFactor(67, 65) == 1F,
                "water-table groundcover control must leave dry land unchanged");
        require(FeatureEcologyMath.plannedWetlandGroundcoverFactor(70, 0) == 1F,
                "absent hydrology must not suppress ordinary groundcover");
    }

    private static void checkNativeWetlandGroundcover() {
        long seed = 91357L;
        float grassOpen = FeatureEcologyMath.nativeWetlandGroundcoverFactor(false, false, seed, 14, -23);
        float grassCanopy = FeatureEcologyMath.nativeWetlandGroundcoverFactor(false, true, seed, 14, -23);
        float fernOpen = FeatureEcologyMath.nativeWetlandGroundcoverFactor(true, false, seed, 14, -23);
        float fernCanopy = FeatureEcologyMath.nativeWetlandGroundcoverFactor(true, true, seed, 14, -23);
        require(grassCanopy < grassOpen && grassCanopy < fernCanopy,
                "overhead canopy must suppress grass more than fern");
        require(fernCanopy > fernOpen,
                "ferns must retain their sheltered-floor preference");
        int accepted = 0, total = 0, runs = 0, longestRun = 0, run = 0;
        for (int z = -64; z < 64; z++) for (int x = -64; x < 64; x++) {
            float factor = FeatureEcologyMath.nativeWetlandGroundcoverFactor(false, false, seed, x, z);
            require(factor > 0 && factor < 1,
                    "wetland groundcover field must be a bounded non-binary multiplier");
            boolean placed = FeatureEcologyMath.coordinateChance(seed, x, z, 0x47524E534F494CL, factor);
            if (placed) accepted++;
            if (z == 0) {
                if (placed) { run++; longestRun = Math.max(longestRun, run); }
                else { if (run > 0) runs++; run = 0; }
            }
            total++;
        }
        if (run > 0) runs++;
        float coverage = accepted / (float) total;
        System.out.printf("native wetland groundcover coverage=%.3f row-runs=%d longest=%d%n",
                coverage, runs, longestRun);
        require(coverage > .18F && coverage < .62F,
                "patch field must reduce carpet coverage while retaining vegetation");
        require(runs > 1 && longestRun > 1,
                "stable field must retain clustered growth and openings");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
