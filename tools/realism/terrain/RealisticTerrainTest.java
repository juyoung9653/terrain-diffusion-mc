package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.Arrays;
import java.util.concurrent.Executors;
import static com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.*;

public final class RealisticTerrainTest {
    private static final long SEED = 0x28a577a0661e11f0L;
    private static final Settings OFF = new Settings(0, 0, 0, 0, 0, 0);
    private static final Settings CUT = new Settings(1, 0, 0, 0, 0, 0);
    private static final Settings STREAM = new Settings(1, 1, 0, 0, 0, 0);
    private static final Settings SLIDE = new Settings(0, 0, 0, 1, 0, 0);
    private static final Settings ICE = new Settings(0, 0, 1, 0, 0, 0);
    private static final Settings WAVE = new Settings(0, 0, 0, 0, 1, 0);
    private static final Settings LEDGE = new Settings(0, 0, 0, 0, 0, 1);

    interface Surface { float h(int x, int z); }

    private static Input region(int x, int z, int w, int h, Surface surface, float t, float p) {
        int count = (w + 2 * HALO) * (h + 2 * HALO);
        float[] bed = new float[count], temperature = new float[count], rain = new float[count];
        for (int r = -HALO, k = 0; r < h + HALO; r++) for (int c = -HALO; c < w + HALO; c++, k++) {
            bed[k] = surface.h(x + c, z + r);
            temperature[k] = t;
            rain[k] = p;
        }
        return new Input(SEED, x, z, w, h, 30, bed, temperature, rain);
    }

    private static void seamTest() throws Exception {
        Surface hills = (x, z) -> (float) (200 + 15 * x + 300 * Math.sin(z * .12) + 64 * Math.cos(.42 * x + z * .24));
        Input full = region(-71, -51, 132, 119, hills, -6, 1300);
        float[] before = full.elevation().clone();
        float[] expected = full.apply(Settings.DEFAULT);
        assert Arrays.equals(full.apply(OFF), full.original());
        assert Arrays.equals(before, full.elevation());
        try (var pool = Executors.newFixedThreadPool(3)) {
            var repeated = pool.submit(() -> full.apply(Settings.DEFAULT));
            for (int r = 0; r < full.height(); r += 17) for (int c = 0; c < full.width(); c += 13) {
                int width = Math.min(13, full.width() - c);
                Input piece = region(full.x0() + c, full.z0() + r, width, 17, hills, -6, 1300);
                float[] part = piece.apply(Settings.DEFAULT);
                for (int k = 0; k < part.length; k++) {
                    int index = (r + k / width) * full.width() + c + k % width;
                    assert Float.isFinite(part[k]) && part[k] == expected[index] : "seam at " + index;
                }
            }
            assert Arrays.equals(repeated.get(), expected);
        }
    }

    private static void conservation(Input input, Settings settings) {
        Result result = input.applyWithBudget(settings);
        float[] before = input.original(), after = result.elevation();
        double mass = 0, displaced = 0;
        for (int i = 0; i < before.length; i++) {
            mass += after[i] - before[i];
            displaced += Math.abs(after[i] - before[i]);
        }
        mass += result.exportedCubicMeters() / (input.metersPerPixel() * input.metersPerPixel());
        assert displaced > 100 && Math.abs(mass) < .01 : "transport " + mass + " / " + displaced;
    }

    private static void transportTest() {
        Surface volcano = (x, z) -> 300 + Math.max(0, 10 - (float) Math.hypot(x, z)) * 56;
        Input mound = region(-32, -32, 65, 65, volcano, 10, 1400);
        conservation(mound, STREAM);
        conservation(mound, SLIDE);
        Input bowl = region(-32, -32, 65, 65,
                (x, z) -> 300 + Math.min(8, (float) Math.hypot(x, z)) * 48, 10, 1400);
        Result sink = bowl.applyWithBudget(STREAM);
        assert sink.exportedCubicMeters() > 0 && sink.depositedCubicMeters() > 0;
        assert sink.elevation()[32 * 65 + 32] <= 330;
        conservation(bowl, STREAM);
        conservation(bowl, SLIDE);
        assert !Arrays.equals(mound.original(), mound.apply(LEDGE));
        float[] dry = region(-32, -32, 65, 65, volcano, 10, 0).apply(CUT);
        assert Arrays.equals(dry, mound.original());
        assert mound.apply(CUT)[32 * 65 + 32] < dry[32 * 65 + 32];
        Input delta = region(-16, -4, 33, 9, (x, z) -> x > 0 ? -2 : 2 - 10 * x, 8, 1800);
        assert delta.apply(STREAM)[4 * 33 + 17] > -2 : "river mouth did not receive sediment";
        assert delta.apply(STREAM)[4 * 33 + 20] == -2 : "sediment escaped the near shore";
    }

    private static void climateTest() {
        Surface valley = (x, z) -> 1000 + 20 * Math.abs(x) + 3 * z;
        Input cold = region(-20, -1, 41, 3, valley, -10, 1200);
        float[] carved = cold.apply(ICE), plain = cold.original();
        assert carved[61] + 25 < plain[61] && carved[63] + 25 < plain[63];
        assert carved[78] == plain[78];
        assert Arrays.equals(plain, region(-20, -1, 41, 3, valley, 11, 1200).apply(ICE));
        assert Arrays.equals(plain, region(-20, -1, 41, 3, valley, -10, 20).apply(ICE));
        Input cliff = region(0, 0, 4, 1, (x, z) -> x <= 0 ? 19 : -9, 19, 800);
        float[] coast = cliff.apply(WAVE);
        assert coast[0] < 19 && coast[1] > -9 && coast[1] < 0;
        Input inland = region(0, 0, 1, 1, (x, z) -> 19, 19, 800);
        assert inland.apply(Settings.DEFAULT)[0] == 19;
        float wet = waterTableDepthMeters(SEED, 39, -28, 110, .05f, 20, 1900);
        assert wet < waterTableDepthMeters(SEED, 39, -28, 110, .05f, 20, 200);
        assert wet < waterTableDepthMeters(SEED, 39, -28, 110, .9f, 20, 1900);
        assert waterTableDepthMeters(SEED, 0, 0, -20, .05f, 20, 500) == 0;
        assert rockHardness(SEED, 18, 300, 110) != rockHardness(SEED ^ (1L << 50), 18, 300, 110);
        float[][] fields = {{0, 0}, {10, 10}, {230, 230}, {1000, 1000}, {50, 50}};
        RealisticTerrainClimate.condition(SEED, -11, 7, new float[]{-800,-800,-800,-800,-800,-300,400}, 6, fields, 0);
        RealisticTerrainClimate.condition(SEED, -11, 7, new float[]{800,800,800,800,1900,2100,400}, 6, fields, 1);
        assert fields[3][0] > fields[3][1] && fields[2][0] < fields[2][1];
        boolean uplift = false, rift = false;
        for (int x = -300; x < 300; x += 3) for (int z = -300; z < 300; z += 3) {
            var plate = RealisticTerrainClimate.plate(SEED, x, z);
            assert Float.isFinite(plate.convergence()) && Math.abs(plate.crust()) <= 1;
            uplift |= plate.relief(800) > 1500;
            rift |= plate.relief(-4000) > -3550;
        }
        assert uplift && rift;
    }

    private static void regionalReliefTest() {
        boolean foundBelt = false, foundInterior = false;
        for (int z = -90; z <= 90; z += 3) for (int x = -80; x <= 80; x += 3) {
            float belt = RealisticTerrainClimate.plate(SEED, x, z).belt();
            assert belt >= 0 && belt <= 1;
            // Four pixels per channel: range, sea, dry upland plain, coastal cell.
            float[] coarse = {40, -10, 24, 24,  25, -15, 23, -8,  12, 22, 31, 19,
                    300, 100, 310, 80,  1100, 550, 130, 710,  12, 72, 90, 33};
            float[] old = coarse.clone();
            for (int i = 0; i < 4; i++) RealisticTerrainClimate.uplift(SEED, x, z, coarse, i, 4);
            for (int j = 0; j < coarse.length; j++)
                if (j != 0 && j != 4 && j != 8) assert coarse[j] == old[j] : "unrelated channel changed";
            float lift = coarse[0] * coarse[0] - 1600;
            float floorLift = coarse[4] * coarse[4] - 625;
            assert lift >= 90 && lift < 445 && floorLift > 0 && floorLift < lift * .25f;
            assert Math.abs(12 - coarse[8] - .0048f * lift) < .0001f;
            foundBelt |= belt > .60f && lift > 300;
            foundInterior |= belt == 0 && lift < 96;
        }
        assert foundBelt && foundInterior;
        float[] inverted = {10, 11, 8, 550, 300, 45};
        RealisticTerrainClimate.uplift(SEED, 0, 0, inverted, 0, 1);
        assert inverted[1] <= inverted[0];
    }

    private static float[] mountainPatch(int x0, int z0, int width, int height, int border) {
        int cols = 2 * border + 5, plane = cols * cols;
        int start = -border - 2;
        float[] fields = new float[7 * plane];
        for (int z = 0; z < cols; z++) for (int x = 0; x < cols; x++) {
            int i = z * cols + x;
            fields[i] = 33 + 3 * noise(SEED, x + start, z + start, 2);
            fields[plane + i] = fields[i] - 4 - noise(SEED + 3, x + start, z + start, 1);
            fields[6 * plane + i] = 1;
        }
        float[] bed = new float[width * height];
        Arrays.fill(bed, 1550);
        MountainRelief.shape(bed, x0, z0, width, height, fields, start, start, cols, cols, 256);
        return bed;
    }

    private static void rangeTest() {
        // Stronger moderate ridges, gentle valley floors and already extreme cliffs.
        assert MountainRelief.height(1000, 1000, 35) == 1000;
        assert MountainRelief.height(29, 600, 460) == 29;
        assert MountainRelief.height(-100, 600, 460) == -100;
        assert MountainRelief.height(1650, 1050, 275) > 2350;
        assert MountainRelief.height(1650, 1050, 275) - MountainRelief.height(700, 1050, 275) > 1500;
        assert MountainRelief.height(5500, 3300, 1450) < 5600;
        for (int relief : new int[]{40, 100, 280, 475, 1100, 2300}) {
            float previous = -1;
            for (int i = 0; i < 12000; i += 2) {
                float h = MountainRelief.height(i, 1320, relief);
                assert h > previous && h < 9200 : "flat cap / foldover";
                previous = h;
            }
        }
        float[] big = mountainPatch(-300,-201,660,433,4);
        float[] piece = mountainPatch(-181,-134,319,312,2);
        for (int k=0; k<piece.length; k++)
            assert big[(67 + k/319)*660 + 119 + k%319] == piece[k] : "range seam";
    }

    public static void main(String[] args) throws Exception {
        seamTest();
        transportTest();
        climateTest();
        regionalReliefTest();
        rangeTest();
        try {
            new Settings(1, 1, 1, Float.NaN, 1, 1);
            throw new AssertionError("NaN accepted");
        } catch (IllegalArgumentException expected) { }
        System.out.println("RealisticTerrainTest passed");
    }
}
