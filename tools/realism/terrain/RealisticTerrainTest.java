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

    private static Input landforms(Input in) {
        return landforms(in, false);
    }

    private static Input landforms(Input in, boolean regionalStrata) {
        return new Input(in.seed(), in.x0(), in.z0(), in.width(), in.height(), in.metersPerPixel(),
                in.elevation(), in.temperature(), in.precipitation(), true, regionalStrata);
    }

    private static void movementTest() {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            var vector = TerrainTrace.decode(direction(dx, dz) << 20);
            assert Math.signum(vector.upstreamX()) == dx && Math.signum(vector.upstreamZ()) == dz;
        }
        // A narrow gully empties onto a level plain. Its load spreads ahead
        // of the slope break and the finer material runs farther.
        Surface gully = (x, z) -> x < 0 ? 260 - x * 22 + Math.min(75, Math.abs(z) * 34) : 260;
        Input canyon = landforms(region(-12, -8, 25, 17, gully, 12, 1800));
        float[] trace = new float[25 * 17];
        float[] carved = canyon.apply(STREAM, trace);
        int toe = 8 * 25 + 12;
        var coarse = TerrainTrace.decode((int) trace[toe]);
        var fine = TerrainTrace.decode((int) trace[toe + 2]);
        assert carved[toe + 2] > 260 && carved[toe + 3 + 50] > 260;
        assert coarse.sediment() > 0 && fine.sediment() > 0 && coarse.coarse() > fine.coarse();
        assert fine.upstreamX() < 0 && TerrainTrace.decode((int) trace[toe - 3]).erosion() > 0;
        assert canyon.apply(CUT)[toe - 3] < region(-12, -8, 25, 17, gully, 12, 1800).apply(CUT)[toe - 3];
        assert Arrays.equals(canyon.apply(OFF), canyon.original());
        assert Arrays.equals(canyon.apply(STREAM), carved);
        Surface hill = (x, z) -> 300 + Math.max(0, 10 - (float) Math.hypot(x, z)) * 56;
        Input mound = landforms(region(-32, -32, 65, 65, hill, 10, 1400));
        conservation(mound, STREAM);
        conservation(mound, SLIDE);
        float[] debris = new float[65 * 65];
        mound.apply(SLIDE, debris);
        assert TerrainTrace.decode((int) debris[32 * 65 + 32]).slide() > 0;
        // A cold catchment can send a short tongue below the local snowline.
        Input ice = landforms(region(-10, -10, 21, 21, (x, z) -> 1200 + Math.abs(x) * 22 + 5 * z, -10, 1200));
        for (int z = 0; z <= 10 + HALO; z++)
            Arrays.fill(ice.temperature(), (10 + HALO - z) * (21 + 2 * HALO),
                    (11 + HALO - z) * (21 + 2 * HALO), 3.1f);
        float[] glacial = new float[441];
        float[] floor = ice.apply(ICE, glacial);
        var tongue = TerrainTrace.decode((int) glacial[220]);
        assert floor[220] < 1200 && tongue.glacier() > .2f && tongue.upstreamZ() > 0;
        assert floor[10] == ice.original()[10] : "ice crossed warm lowland";
        Surface beach = (x, z) -> x <= 0 ? 16 : x < 4 ? -1 : -20;
        Input shore = landforms(region(-3, -10, 14, 21, beach, 15, 990));
        float[] sand = new float[14 * 21];
        float[] shelf = shore.apply(WAVE, sand);
        int line = 14 * 10 + 3;
        assert shelf[line] < 16 && shelf[line + 1] < 0 && shelf[line + 2] > 0 && shelf[line + 3] < 0;
        var bar = TerrainTrace.decode((int) sand[line + 2]);
        assert bar.upstreamX() < 0 && bar.upstreamZ() != 0 && bar.coarse() < .25f;
        assert shelf[line + 9] == -20;
    }

    private static void traceSeams(boolean regionalStrata) {
        Surface hills = (x, z) -> (float) (16 + x * 4 + 109 * Math.sin(z * .13) + 57 * Math.cos(.53 * x + z * .19));
        Input full = landforms(region(-71, -51, 132, 119, hills, -6, 1300), regionalStrata);
        float[] expectedTrace = new float[132 * 119];
        float[] expected = full.apply(Settings.DEFAULT, expectedTrace);
        assert Arrays.equals(expected, full.apply(Settings.DEFAULT));
        for (int r = 0; r < full.height(); r += 17) for (int c = 0; c < full.width(); c += 13) {
            int width = Math.min(13, full.width() - c);
            Input piece = landforms(region(full.x0() + c, full.z0() + r, width, 17, hills, -6, 1300), regionalStrata);
            float[] trace = new float[17 * width];
            float[] part = piece.apply(Settings.DEFAULT, trace);
            for (int k = 0; k < part.length; k++) {
                int index = (r + k / width) * full.width() + c + k % width;
                assert Float.isFinite(part[k]) && part[k] == expected[index] : "terrain seam at " + index;
                assert trace[k] == expectedTrace[index] : "trace seam at " + index;
            }
        }
    }

    private static void differentialWeathering() {
        // Same steep face, across several provinces. With all other processes
        // off, only exposed rock strength can bias the surface up or down.
        Input ramp = region(-43, -700, 108, 1400, (x, z) -> 1800 + 42 * x, 18, 0);
        Input regional = landforms(ramp, true);
        float[] before = ramp.original(), after = regional.apply(LEDGE);
        boolean resistant = false, weak = false;
        for (int i = 0; i < after.length; i++) {
            if (before[i] < 90) continue;
            int x = ramp.x0() + i % ramp.width(), z = ramp.z0() + i / ramp.width();
            RegionalStrata beds = RegionalStrata.at(SEED, x, z);
            float local = beds.relief(before[i]), strength = beds.strength(before[i]);
            if (strength > .65f && local > .06f) {
                assert after[i] > before[i] + 5 : "resistant ledge missing";
                resistant = true;
            }
            if (strength < .35f && local < -.06f) {
                assert after[i] < before[i] - 5 : "weak bed did not retreat";
                weak = true;
            }
            if (i % ramp.width() > 0) assert after[i] > after[i - 1] : "inverted slope";
        }
        assert resistant && weak;
        assert Arrays.equals(before, regional.apply(OFF));
        Input plain = region(-35, -5, 85, 21, (x, z) -> x < 0 ? -15 : x * 10, 15, 1100);
        assert Arrays.equals(landforms(plain).apply(Settings.DEFAULT), landforms(plain, true).apply(Settings.DEFAULT))
                : "gentle land or coast changed";
        Result old = landforms(ramp).applyWithBudget(Settings.DEFAULT), current = regional.applyWithBudget(Settings.DEFAULT);
        assert old.depositedCubicMeters() == current.depositedCubicMeters();
        assert old.exportedCubicMeters() == current.exportedCubicMeters();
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
        movementTest();
        traceSeams(false);
        traceSeams(true);
        differentialWeathering();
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
