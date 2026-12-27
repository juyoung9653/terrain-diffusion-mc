package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/** A lower fog start over damp forests and wet valleys at dawn and in rain. */
public final class AtmosphereMath {
    private AtmosphereMath() {}

    public static int phase(long[] rows, int dx, int dz) {
        if (dx < -16 || dx >= 16 || dz < -16 || dz >= 16) return 0;
        return (int) (rows[dz + 16] >>> (2 * (dx + 16))) & 3;
    }

    public static float mist(Sample s, float dawn, float rain) {
        float humid = EcologyClassifier.smooth(.54f, 1.48f, s.moisture());
        float forest = humid * (.22f + .78f * s.treeCover());
        float marsh = Math.max(s.wetness(), s.marineInfluence());
        return Math.min(.48f, Math.max(forest, marsh) * (.05f + .28f * dawn + .19f * rain));
    }

    /** Dimensionless circulation and humidity. Cloud base and ground are world Y. */
    public record Air(float humidity, float frost, float canopy, float pooling, float windX, float windZ,
                      float baseY, float groundY, float rainFactor) {
        public boolean valid() {
            return humidity >= 0 && humidity <= 1 && frost >= 0 && frost <= 1 && canopy >= 0 && canopy <= 1
                    && pooling >= 0 && pooling <= 1 && Math.abs(windX) < 3 && Math.abs(windZ) < 3
                    && baseY >= 63 && baseY < 1024 && Math.abs(groundY) <= 2048
                    && rainFactor >= .32f && rainFactor <= 1;
        }

        public Air approach(Air next, float t) {
            float s = 1 - t;
            return new Air(humidity*s + next.humidity*t, frost*s + next.frost*t, canopy*s + next.canopy*t,
                    pooling*s + next.pooling*t, windX*s + next.windX*t, windZ*s + next.windZ*t,
                    baseY*s + next.baseY*t, groundY*s + next.groundY*t, rainFactor*s + next.rainFactor*t);
        }

        public float cloudHeight(float rain, int scale) {
            return baseY - scale * (14 + 10 * humidity) * rain;
        }

        public float fog(long dayTime, float rain, float y, int scale) {
            int hour = Math.floorMod(dayTime, 24000);
            float dawn = 1 - smooth(350, 3400, Math.min(hour, 24000 - hour));
            float ground = 1 - smooth(3, 34 * scale, y - groundY);
            float valley = pooling * ground * (.045f + .36f * dawn + .14f * rain);
            float cloud = 1 - smooth(4 * scale, 21 * scale, Math.abs(y - cloudHeight(rain, scale)));
            return Math.min(.56f, valley + humidity * (.08f + .32f * rain) * cloud + .13f * rain);
        }
    }

    /** A slowly advected westerly front. Height differences are measured across 32 native cells. */
    public static Air air(long seed, long ticks, int x, int z, int scale, float ground,
                          float west, float east, float north, float south, Sample local) {
        int nx = Math.floorDiv(x, scale), nz = Math.floorDiv(z, scale);
        int travel = (int) Math.floorDiv(ticks, 12L);
        float front = broadPatch(seed ^ 0x57454154484552L, nx - travel, nz - travel / 4, 384);
        float cross = broadPatch(seed ^ 0x425245455a45L, nx - travel / 2, nz, 512) - .5f;
        float exposed = smooth(72, 185, 63 + (ground - 63) / scale);
        float windward = Math.clamp((east - west + cross * (south - north)) / (24 * scale), -1, 1);
        float hollow = smooth(.3f, 9, ((west + east + north + south) * .25f - ground) / scale);
        float wet = Math.max(local.wetness(), local.marineInfluence());
        float water = smooth(.18f, 1.5f, local.moisture());
        float humidity = Math.clamp(.08f + .66f * water + .25f * wet + .14f * windward
                + .27f * (front - .5f), 0, 1);
        float canopy = local.treeCover();
        float wind = .46f + front * .85f + .42f * exposed;
        float pool = Math.clamp(.48f * wet + humidity * (.19f + .78f * hollow + .47f * canopy), 0, 1);
        pool *= 1 - .45f * smooth(.8f, 1.7f, wind);
        float deck = 63 + scale * (91 - 32 * humidity - 9 * front + 7 * exposed);
        float rain = Math.clamp(.35f + .52f * humidity + .31f * front + .16f * windward, .32f, 1);
        return new Air(humidity, EcologyClassifier.coldState(local.temperature()), canopy, pool,
                wind, cross * wind, deck, ground, rain);
    }
}
