"""Compare the real sampling, tree draw and native soil paths on fixed terrain tiles."""
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = Path("src/main/java/com/github/xandergos/terraindiffusionmc")
ECO = ROOT / "common" / PACKAGE / "world/ecology"
GUARD = ROOT / "neoforge" / PACKAGE / "compat/greeneries/GreeneriesPlacementGuard.java"
LUSH = ROOT / "neoforge" / PACKAGE / "compat/lush/LushVegetationPlacementScope.java"

HARNESS = """
package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyShowcaseProfile;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.TerrainTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import java.util.*;

class PlantSampleCheck {
    static final int SIDE = 256;
    static final long SEED = 8984794872968810960L;
    static int scale;
    static class TerrainDiffusionConfig { static int tileSize() { return SIDE; } }
    static class WorldPipelineModelConfig { static float nativeResolution() { return 30; } }
    static class WorldScaleManager { static int getCurrentScale() { return scale; } }
    record ChunkGenerator(int habitatRevision) {
        ChunkGenerator getBiomeSource() { return this; }
        boolean naturalBiomes() { return true; }
        boolean independentBiomes() { return true; }
        int naturalTerrainProfile() { return 6; }
        String ecologyShowcase() { return ""; }
    }
    static class TerrainDiffusionBiomeSources {
        static ChunkGenerator find(ChunkGenerator source) { return source; }
    }
    static class EcologyData {
        EcologyClassifier.Sample[] samples = new EcologyClassifier.Sample[SIDE * SIDE];
        EcologyClassifier.Sample sample(int x, int z) { return samples[z * SIDE + x]; }
        short terrainBiomeId(int x, int z) { return 0; }
        float snowRetention(int x, int z) { return .5f; }
        float openWaterFraction(int x, int z) { throw new AssertionError(); }
    }
    static class LocalTerrainProvider {
        static final LocalTerrainProvider PROVIDER = new LocalTerrainProvider();
        static final HeightmapData DATA = new HeightmapData();
        static boolean cached;
        static int peeks, reads;
        static LocalTerrainProvider peekInstance() { peeks++; return cached ? PROVIDER : null; }
        static LocalTerrainProvider getInstance() { return PROVIDER; }
        HeightmapData peekHeightmap(int z, int x, int endZ, int endX) { return DATA; }
        HeightmapData fetchHeightmap(int z, int x, int endZ, int endX) {
            reads++;
            assert Math.floorMod(x, SIDE) == 0 && Math.floorMod(z, SIDE) == 0;
            assert endX == x + SIDE && endZ == z + SIDE;
            return DATA;
        }
        static class HeightmapData {
            final short[][] heightmap = new short[SIDE][SIDE], biomeIds = new short[SIDE][SIDE];
            final short[][] wetlandWaterLevels = new short[SIDE][SIDE];
            final EcologyData ecology = new EcologyData();
            HeightmapData() {
                int n = SIDE * SIDE;
                Random rng = new Random(SEED);
                for (int i=0; i<n; i++) {
                    heightmap[i / SIDE][i % SIDE] = (short)(100 + rng.nextInt(2200));
                    float temp = switch ((i + 2 * (i / SIDE)) % 4) {
                        case 0 -> -12f; case 1 -> -7f; case 2 -> 4f; default -> 23f;
                    };
                    ecology.samples[i] = temp == 23 && i % 2 == 1
                            ? new EcologyClassifier.Sample(7, .11f, temp, .40f, .20f, 0, 0)
                            : new EcologyClassifier.Sample(4, rng.nextFloat(), temp,
                                    .5f + rng.nextFloat(), rng.nextFloat(), 0, 0);
                }
            }
            TerrainTrace terrainTrace(int x, int z) { return TerrainTrace.NONE; }
        }
    }

    // SAMPLER

    record BlockPos(int getX, int getY, int getZ) { BlockPos below() { return this; } }
    static class WorldGenLevel {
        ChunkGenerator generator;
        WorldGenLevel getLevel() { return this; }
        WorldGenLevel getChunkSource() { return this; }
        ChunkGenerator getGenerator() { return generator; }
        long getSeed() { return SEED; }
        BlockState getBlockState(BlockPos p) { return null; }
    }
    static class WorldGenRegion extends WorldGenLevel {}
    static class BlockState {}
    static boolean isGrassOrFern(BlockState p) { return true; }
    static boolean isEcologyBiome(WorldGenLevel level, BlockPos p) { return true; }
    static boolean isAffectedWetlandOrRiparianBiome(WorldGenLevel l, BlockPos p) { return false; }
    static boolean hasOverheadCanopy(WorldGenLevel l, BlockPos p) { throw new AssertionError(); }
    static boolean isFern(BlockState p) { return false; }
    static class GreeneriesSoilPolicy {
        static float observed;
        static boolean nativeWorldgenPolicyEnabled() { return true; }
        static float acceptance(BlockState state) { return 1; }
        static float acceptance(BlockState state, float ordinary) { return 1; }
        static boolean acceptsColumn(long seed, int x, int z, float chance) {
            observed = chance;
            return FeatureEcologyMath.coordinateChance(seed, x, z, 0x47524E534F494CL, chance);
        }
    }
    // SOIL
    static class GreeneriesPlacementGuard {
        static boolean allowsHabitat(WorldGenLevel level, BlockPos pos, BlockState plant) { return true; }
    }
    static final ThreadLocal<RandomSource> RANDOM = ThreadLocal.withInitial(RandomSource::new);
    // LUSH

    static class Realism { static boolean enabled(ChunkGenerator generator) { return true; } }
    static class EcoGroundcoverFeature {
        static String ecologyPath(WorldGenLevel level, BlockPos pos) { return "ecology/boreal_forest"; }
    }
    static class ForestLayers {
        static boolean acaciaScrub(WorldGenLevel l, BlockPos p) { result = "shrub"; return true; }
        static boolean windPrunedSpruce(WorldGenLevel l, BlockPos p, float variant, boolean independent,
                                        CanopyPolicy.Crown crown) {
            result = "SHORT_SPRUCE";
            observedCrown = crown;
            return true;
        }
    }
    static final String TALL_BIRCH = "tall birch", GIANT_PINE = "giant pine";
    static String treeKey(Form form) { return form.name(); }
    static CanopyPolicy.Crown observedCrown;
    static String result;
    static class RandomSource extends Random {
        int count;
        float last;
        RandomSource() { super(SEED); }
        @Override public float nextFloat() { count++; return last = super.nextFloat(); }
    }
    record Context(BlockPos origin, ChunkGenerator chunkGenerator, WorldGenLevel level, RandomSource random) {}
    static boolean draw(Context context) {
        result = "miss";
        observedCrown = null;
        // DRAW
        if (choice == null) return false;
        // On dry, supported sites follow the form selection right up to the writer.
        BlockPos treeOrigin = origin;
        // VARIANTS
        result = key;
        return true;
    }
    // CHOOSE

    static int soilChecks() {
        int cases = 0;
        var level = new WorldGenRegion();
        for (int x : EDGES) for (int z : EDGES) {
            int reads = -1;
            for (int revision : new int[]{0, 1, 2}) for (boolean cached : new boolean[]{false, true}) {
                level.generator = new ChunkGenerator(revision);
                LocalTerrainProvider.cached = cached;
                LocalTerrainProvider.peeks = LocalTerrainProvider.reads = 0;
                boolean accepted = acceptsSoil(level, new BlockPos(x, 180, z), null);
                int cx = Math.floorMod(x, SIDE), cz = Math.floorMod(z, SIDE);
                float temperature = LocalTerrainProvider.DATA.ecology.sample(cx, cz).temperature();
                float expected = cached || revision == 2 ? FeatureEcologyMath.coldGroundcoverAcceptance(temperature) : 1;
                assert GreeneriesSoilPolicy.observed == expected;
                assert accepted == FeatureEcologyMath.coordinateChance(SEED, x, z, 0x47524E534F494CL, expected);
                assert LocalTerrainProvider.peeks == (revision == 2 ? 0 : 1);
                if (reads < 0) reads = LocalTerrainProvider.reads;
                assert reads > 0 && reads == LocalTerrainProvider.reads;
                cases++;
            }
        }
        // A wet neighbour across the tile boundary must not supply the centre temperature.
        LocalTerrainProvider.DATA.wetlandWaterLevels[0][255] = 63;
        var water = NaturalEcology.plannedWaterLevels(new ChunkGenerator(2));
        assert water.nearestLevel(0, 0, 8) == 63;
        int reads = LocalTerrainProvider.reads;
        assert water.sampledTemperature(0, 0) == -12 && water.sampledTemperature(-1, 0) == 23;
        assert LocalTerrainProvider.reads == reads;
        return cases;
    }

    // Lush has no guaranteed water scan. Pin the known unresolved cold miss and its diagnostic.
    static void lushChecks() {
        var level = new WorldGenRegion();
        level.generator = new ChunkGenerator(2);
        var trace = new ArrayList<String>();
        HabitatTrace.install(new HabitatTrace.Sink() {
            public boolean watches(int x, int z) { return true; }
            public void record(int x, int y, int z, String stage, String detail) {
                assert stage.equals("plant.lush") && y == 180 && z == 0;
                trace.add(x + " " + detail);
            }
        });
        int reads = LocalTerrainProvider.reads;
        for (boolean cached : new boolean[]{false, true}) {
            LocalTerrainProvider.cached = cached;
            assert allowsPlant(level, new BlockPos(0, 180, 0), null) == !cached;
            assert allowsPlant(level, new BlockPos(-1, 180, 0), null);
        }
        HabitatTrace.install(null);
        assert trace.size() == 4 && trace.get(0).startsWith("0 temperature=missing")
                && trace.get(2).startsWith("0 temperature=-12.0")
                && trace.get(3).startsWith("-1 temperature=23.0");
        assert LocalTerrainProvider.reads == reads;
    }
    static final int[] EDGES = {-257,-256,-255,-17,-16,-1,0,1,2,15,16,255,256,257,3112,3115,-1046,-1092};
    public static void main(String[] args) {
        var level = new WorldGenRegion();
        var before = new ChunkGenerator(1);
        var after = new ChunkGenerator(2);
        var rng1 = new RandomSource();
        var rng2 = new RandomSource();
        var forms = new TreeSet<String>();
        int trees = 0;
        for (scale = 1; scale <= 6; scale++) for (int x : EDGES) for (int z : EDGES) {
            var a = NaturalEcology.reliefSample(before, x, z, scale);
            var b = NaturalEcology.habitatSample(after, x, z, scale);
            assert a.climate().equals(b.climate()) && a.hillslope().equals(b.hillslope())
                    && a.elevation() == b.elevation() && a.snowRetention() == b.snowRetention()
                    && a.terrainBiomeId() == b.terrainBiomeId() && a.trace().equals(b.trace());
            for (int i=0; i<32; i++) {
                var pos = new BlockPos(x, x == 3115 ? 121 : 129, z);
                boolean ok = draw(new Context(pos, before, level, rng1));
                String form = result;
                var crown = observedCrown;
                assert ok == draw(new Context(pos, after, level, rng2)) && form.equals(result);
                assert Objects.equals(crown, observedCrown);
                assert rng1.count == rng2.count && rng1.last == rng2.last;
                forms.add(form);
                trees++;
            }
        }
        assert forms.containsAll(List.of("shrub", "miss", "SHORT_SPRUCE")) : forms;
        assert rng1.nextLong() == rng2.nextLong();
        lushChecks();
        System.out.println("soil=" + soilChecks() + " draws=" + trees + " forms=" + forms);
    }
}
"""


def between(source, start, end):
    i = source.index(start)
    return source[i:source.index(end, i)]


def harness():
    sampler = (ECO / "NaturalEcology.java").read_text(encoding="utf-8")
    trees = (ECO / "EcoTreesFeature.java").read_text(encoding="utf-8")
    guard = GUARD.read_text(encoding="utf-8")
    lush = LUSH.read_text(encoding="utf-8")
    draw = between(trees, "BlockPos origin = context.origin();", "Registry<ConfiguredFeature")
    draw += between(trees, "boolean coastalCanopy =", "// Do not trade")
    draw += between(trees, "boolean saturatedWetland =", "if (choice == null)")
    variants = between(trees, "float variant = 0;", "FluidState fluid =")
    variants += between(trees, "var key = treeKey(choice);", "ConfiguredFeature<?, ?> tree =")
    choose = between(trees, "private static Form choose(", "/** eco_trees")
    return (HARNESS.replace("// SAMPLER", "static " + sampler[sampler.index("public final class NaturalEcology"):])
            .replace("// SOIL", between(guard, "private static boolean acceptsSoil(", "/** The only three"))
            .replace("// LUSH", between(lush, "public static boolean allowsPlant(", "private static boolean isNatural"))
            .replace("// VARIANTS", variants)
            .replace("// DRAW", draw).replace("// CHOOSE", choose))


class HabitatPlantTest(unittest.TestCase):
    def test_soil_and_draw(self):
        java, javac = runpy.run_path(str(ROOT / "tools/realism/run_fast_checks.py"))["jdk_tools"]()
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "PlantSampleCheck.java"
            file.write_text(harness(), encoding="utf-8")
            subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-proc:none",
                            "-cp", folder, "-sourcepath", ROOT / "common/src/main/java",
                            "-d", folder, file], cwd=folder, check=True)
            result = subprocess.run([java, "-ea", "-cp", folder,
                                     "com.github.xandergos.terraindiffusionmc.world.ecology.PlantSampleCheck"],
                                    cwd=folder, stdout=subprocess.PIPE, text=True, check=True)
        self.assertIn("soil=1944 draws=62208", result.stdout)


if __name__ == "__main__":
    unittest.main()
