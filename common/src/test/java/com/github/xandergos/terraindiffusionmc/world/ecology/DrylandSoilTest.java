package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.TerrainTrace;
import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;

import static com.github.xandergos.terraindiffusionmc.world.ecology.SlopeDeposits.Layer.*;

/** CPU-only checks. The saved diagnostic did not include erosion or sediment loads. */
public final class DrylandSoilTest {
    private static final long SEED = 8984794872968810960L;
    private static final Sample INTERIOR = new Sample(11, 0, 18.086168f, .28865895f, .07726938f);

    public static void main(String[] args) {
        var original = FeatureEcologyMath.surfaceMaterial(INTERIOR.temperature(), INTERIOR.moisture(),
                INTERIOR.slope(), 0, 312, SEED, 7928, -1048, 1);
        check(original == FeatureEcologyMath.SurfaceMaterial.GRASS, "observed inland palette");
        float deficit = DrylandSoil.deficit(INTERIOR, INTERIOR);
        check(deficit > 0 && deficit < 1, "transition climate");
        check(DrylandSoil.expose(deficit, new SlopeDeposits.Soil(2, KEEP, COARSE)), "thin soil");
        check(!DrylandSoil.expose(deficit, new SlopeDeposits.Soil(4, KEEP, DIRT)), "deep soil");
        check(!DrylandSoil.expose(1, new SlopeDeposits.Soil(0, KEEP, KEEP)), "bare rock");
        check(!DrylandSoil.expose(.4f, new SlopeDeposits.Soil(2, KEEP, DIRT)), "fine soil");
        check(DrylandSoil.expose(.4f, new SlopeDeposits.Soil(2, KEEP, COARSE)), "coarse soil");
        Sample colder = new Sample(15, 0, 9.509255f, .20757444f, .22520743f);
        Sample meadow = new Sample(8, 0, 18.676235f, .30023894f, .049540386f);
        Sample forest = new Sample(7, .2f, 19, .28f, .1f);
        Sample wet = new Sample(11, 0, 19, .25f, .1f, .01f, 0);
        Sample coast = new Sample(11, 0, 19, .25f, .1f, 0, .01f);
        for (var control : new Sample[]{colder, meadow, forest, wet, coast}) {
            check(DrylandSoil.deficit(control, INTERIOR) == 0, "protect local " + control);
        }
        for (var donor : new Sample[]{colder, meadow, forest}) {
            check(DrylandSoil.deficit(INTERIOR, donor) == 0, "protect boundary " + donor);
        }
        var relabel = new Sample(8, 0, INTERIOR.temperature(), INTERIOR.moisture(), INTERIOR.slope());
        check(DrylandSoil.deficit(relabel, relabel) == deficit, "quart identity must not draw a seam");
        checkDeposits();
        checkOrder();
        System.out.println("DrylandSoilTest: PASS");
    }

    private static void checkDeposits() {
        // The fresh input at (7932, -1047) has enough rubble to round two
        // weathered layers to three. Only two store water like the original soil.
        var trace = new TerrainTrace(2f / 15, 8f / 15, 10f / 15, 0, 0, 0, 0);
        var local = new Sample(11, 0, 18.16437f, .29022726f, .06758499f);
        var soil = SlopeDeposits.soil(local, trace, 2, .8487286f, .4552572f);
        check(soil.equals(new SlopeDeposits.Soil(3, COARSE, COARSE)), "coarse deposit");
        float deficit = DrylandSoil.deficit(local, local);
        check(!DrylandSoil.expose(deficit, soil), "original three layers");
        check(DrylandSoil.expose(deficit, soil, 2), "coarse apron");
        check(!DrylandSoil.expose(deficit, new SlopeDeposits.Soil(3, KEEP, COARSE), 2), "fine cap");
        check(!DrylandSoil.expose(deficit, new SlopeDeposits.Soil(3, GRAVEL, DIRT), 2), "fine base");
        check(!DrylandSoil.expose(1, new SlopeDeposits.Soil(4, GRAVEL, COARSE), 2), "deep apron");
        check(!DrylandSoil.expose(.33f, soil, 2), "moist neighbour");
        check(!DrylandSoil.supportsExposure(null, soil, 2), "unavailable climate");
        check(!DrylandSoil.supportsExposure(new Sample(0, 0, 20, .23f, .1f), soil, 2), "shore cell");
        check(!DrylandSoil.supportsExposure(new Sample(11, 0, 20, .23f, .1f, .1f, 0), soil, 2), "wet cell");
        check(!DrylandSoil.supportsExposure(new Sample(11, 0, 20, .30f, .1f), soil, 2), "moist side");
        check(DrylandSoil.supportsExposure(local, soil, 2), "dry land");
        checkBankSearch();
    }

    private static void checkBankSearch() {
        // The same block-space calls must occur on both sides of every boundary.
        for (int size : new int[]{1, 16, 256, 512}) {
            int[] coords = {-size - 1, -size, -17, -16, -1, 0, 15, 16, size - 1, size};
            for (int x : coords) for (int z : coords) {
                int[] sides = {0};
                var search = new FeatureEcologyMath.WetlandSearch((i, j) -> {
                    if (i == x - 1 && j == z) sides[0] |= 1;
                    if (i == x + 1 && j == z) sides[0] |= 2;
                    if (i == x && j == z - 1) sides[0] |= 4;
                    if (i == x && j == z + 1) sides[0] |= 8;
                    return 0;
                });
                search.reset(x, z, 0);
                check(search.shoulder() == 0 && search.distance() == 0 && sides[0] == 15, "four dry sides");
                var low = new FeatureEcologyMath.WetlandSearch((i, j) -> i == x - 1 && j == z ? 63 : 0);
                low.reset(x, z, 0);
                check(low.shoulder() == 0 && low.distance() == 1, "early low-water exit cannot qualify");
                var conflict = new FeatureEcologyMath.WetlandSearch((i, j) ->
                        i == x - 1 && j == z ? 80 : i == x && j == z + 1 ? 81 : 0);
                conflict.reset(x, z, 0);
                check(conflict.shoulder() == 0 && conflict.distance() == 1, "conflicting water cannot qualify");
            }
        }
    }

    private static void checkOrder() {
        int[] coordinates = {-1025, -1024, -17, -16, -1, 0, 15, 16, 1023, 1024};
        for (int scale = 1; scale <= 6; scale++) {
            boolean[][] expected = new boolean[coordinates.length][coordinates.length];
            for (int i = 0; i < coordinates.length; i++)
                for (int j = 0; j < coordinates.length; j++)
                    expected[i][j] = decide(coordinates[i], coordinates[j], scale);
            for (int j = coordinates.length - 1; j >= 0; j--)
                for (int i = coordinates.length - 1; i >= 0; i--)
                    check(expected[i][j] == decide(coordinates[i], coordinates[j], scale), "order");
        }
    }

    private static boolean decide(int x, int z, int scale) {
        var rock = new RockColumn(SEED, x, z, scale, 30f / scale, -64, true);
        float strength = rock.regionalStrength(62 + 10 * scale);
        float patch = FeatureEcologyMath.broadPatch(SEED ^ 0x534150524F4CL, x, z, 7 + 3 * scale);
        int depth = Hillslope.soilDepth(INTERIOR, strength, patch);
        var profile = SlopeDeposits.soil(INTERIOR, TerrainTrace.NONE, depth, strength, patch);
        return DrylandSoil.expose(DrylandSoil.deficit(INTERIOR, INTERIOR), profile);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
