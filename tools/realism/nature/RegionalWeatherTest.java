package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.client.AtmosphereMath;
import com.github.xandergos.terraindiffusionmc.client.WeatherParticleScope;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

/** Synthetic fields. No world, model or client classes are loaded. */
public final class RegionalWeatherTest {
    private static void particleTick(long[] rows) {
        assert !WeatherParticleScope.active();
        assert WeatherParticleScope.phase(true, rows, 0, 0) == 0;
        var interruption = new IllegalStateException("Synthetic particle failure");
        try {
            WeatherParticleScope.run(() -> {
                assert WeatherParticleScope.active();
                for (int z = -17; z <= 16; z++) for (int x = -17; x <= 16; x++) {
                    int expected = x < -16 || x >= 16 || z < -16 || z >= 16 ? 0 : (x + z + 32) % 3;
                    assert WeatherParticleScope.phase(true, rows, x, z) == expected;
                    assert WeatherParticleScope.phase(false, rows, x, z) == 0;
                }
                int outside = java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> WeatherParticleScope.phase(true, rows, 0, 0)).join();
                assert outside == 0;
                WeatherParticleScope.run(() -> { assert WeatherParticleScope.active(); });
                assert WeatherParticleScope.phase(true, rows, 0, 0) == 2;
                throw interruption;
            });
            throw new AssertionError("Lost exception");
        } catch (IllegalStateException expected) {
            assert expected == interruption;
        }
        assert !WeatherParticleScope.active();
        assert WeatherParticleScope.phase(true, rows, 0, 0) == 0;
        WeatherParticleScope.run(() -> { assert WeatherParticleScope.phase(true, rows, -1, 0) == 1; });
        assert !WeatherParticleScope.active();
    }

    public static void main(String[] args) {
        var forest = new Sample(1, .8f, 13, 1.15f, .18f);
        var marsh = new Sample(21, .4f, 13, 1.6f, .01f, .97f, .2f);
        var arid = new Sample(11, 0, 28, .08f, .05f);
        var valley = AtmosphereMath.air(53, 111, -432, 224, 1, 93, 108, 115, 104, 109, marsh);
        var ridge = AtmosphereMath.air(53, 111, -432, 224, 1, 93, 84, 81, 90, 86, marsh);
        var dry = AtmosphereMath.air(53, 111, -432, 224, 1, 93, 108, 115, 104, 109, arid);
        var wind = AtmosphereMath.air(53, 111, -432, 224, 1, 93, 82, 110, 98, 98, forest);
        var lee = AtmosphereMath.air(53, 111, -432, 224, 1, 93, 110, 82, 98, 98, forest);
        assert wind.rainFactor() > lee.rainFactor() && valley.rainFactor() > dry.rainFactor();
        assert valley.cloudHeight(1, 1) < valley.cloudHeight(0, 1) && valley.baseY() < dry.baseY();
        assert valley.fog(0, 0, 95, 1) > valley.fog(6000, 0, 95, 1);
        assert valley.fog(0, 0, 95, 1) > ridge.fog(0, 0, 95, 1);
        assert valley.fog(0, 0, 95, 1) > valley.fog(0, 0, 200, 1);
        assert Math.abs(valley.fog(23999, 0, 95, 1) - valley.fog(0, 0, 95, 1)) < .001f;
        assert valley.fog(6000, 1, valley.cloudHeight(1, 1), 1) > .25f;
        assert valley.approach(dry, .075f).humidity() < valley.humidity();
        assert valley.approach(dry, .075f).humidity() > dry.humidity();
        for (int scale = 1; scale <= 6; scale++) {
            for (int time = 0; time < 48000; time += 57) {
                var air = AtmosphereMath.air(5723, time, -9999, -1345, scale, 110, 80, 150, 85, 112, forest);
                assert air.valid();
                assert air.rainFactor() >= .32f && air.rainFactor() <= 1 && air.windX() > 0;
                assert air.cloudHeight(1, scale) > 63;
                assert air.fog(time, .4f, 114, scale) >= 0 && air.fog(time, .4f, 114, scale) <= .56f;
            }
        }
        long[] rows = new long[32];
        assert !new AtmosphereMath.Air(1, 1, 1, 1, 1, Float.NaN, 140, 63, .7f).valid();
        for (int i = 0; i < 32; i++) for (int j = 0; j < 32; j++)
            rows[j] |= ((i + j) % 3L) << (2 * i);
        for (int i = 0; i < 32; i++) for (int j = 0; j < 32; j++)
            assert AtmosphereMath.phase(rows, i - 16, j - 16) == (i + j) % 3;
        assert AtmosphereMath.phase(rows, 0, 16) == 0 && AtmosphereMath.phase(rows, -17, 2) == 0;
        particleTick(rows);

        for (int id : new int[]{0, 11, 17, 18, 19, 20, 21, 22, 23})
            assert RegionalHabitats.forBiome(id) == null;
        assert RegionalHabitats.forBiome(1).suitability(forest, 500) > .98f;
        assert RegionalHabitats.forBiome(1).suitability(marsh, 500) == 0;
        assert RegionalHabitats.forBiome(1).suitability(arid, 500) == 0;
        assert RegionalHabitats.forBiome(14).suitability(forest, 320) == 0;
        assert RegionalHabitats.forBiome(14).suitability(forest, 1400) > .98f;
        int[] totals = new int[4];
        int edges = 0;
        for (int z = -4096; z < 4096; z += 16) for (int x = -4096; x < 4096; x += 16) {
            int pick = RegionalHabitats.index(1987, x, z, 1, 3, 1);
            totals[pick + 1]++;
            if (RegionalHabitats.index(1987, x+4, z, 1, 3, 1) != pick) edges++;
            assert RegionalHabitats.index(1987, 3*x+2, 3*z, 3, 3, 1) == pick;
            assert RegionalHabitats.index(1987, x, z, 1, 0, 1) == -1;
            assert RegionalHabitats.index(1987, x, z, 1, 1, 0) == -1;
        }
        assert totals[0] > 140000 && totals[0] < 240000 && edges < 10000;
        for (int count : totals) assert count > 1000;
        System.out.println("PASS weather, fog, scoped particle decisions, snow masks, regional palette " +
                java.util.Arrays.toString(totals) + " transitions=" + edges);
    }
}
