package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/** Climate envelopes for optional surface biomes. Native shore, valley floor and alpine labels take priority. */
enum RegionalHabitats {
    DECIDUOUS("deciduous", 5, 22, .82f, 1.65f),
    MEADOW("meadow", 4, 20, .46f, 1.1f),
    TAIGA("taiga", -1, 6, .65f, 2.4f),
    SNOW_FOREST("snow_forest", -10, -2, .82f, 2.4f),
    HUMID_FOREST("humid_forest", 5, 21, 1.2f, 2.8f),
    MOUNTAIN_FOREST("mountain_forest", 0, 16, .82f, 2.4f),
    PRAIRIE("prairie", 1, 18, .2f, .61f),
    SAVANNA("savanna", 16, 34, .33f, .75f),
    JUNGLE("jungle", 19, 34, .9f, 2.8f);

    final String path;
    private final float cold, warm, dry, wet;

    RegionalHabitats(String path, float cold, float warm, float dry, float wet) {
        this.path = path;
        this.cold = cold;
        this.warm = warm;
        this.dry = dry;
        this.wet = wet;
    }

    static RegionalHabitats forBiome(int id) {
        return switch (id) {
            case 1 -> DECIDUOUS;
            case 2, 3 -> MEADOW;
            case 4, 5 -> TAIGA;
            case 7, 8 -> SAVANNA;
            case 9 -> JUNGLE;
            case 12 -> SNOW_FOREST;
            case 13 -> HUMID_FOREST;
            case 14 -> MOUNTAIN_FOREST;
            case 15 -> PRAIRIE;
            default -> null;
        };
    }

    float suitability(Sample s, float metres) {
        float temp = smooth(cold - 2, cold + 2, s.temperature()) * (1 - smooth(warm - 2, warm + 2, s.temperature()));
        float water = smooth(dry - .1f, dry + .1f, s.moisture()) * (1 - smooth(wet - .12f, wet + .12f, s.moisture()));
        float open = 1 - smooth(.25f, .66f, s.treeCover());
        float canopy = switch (this) {
            case MEADOW, PRAIRIE -> open;
            case SAVANNA -> 1 - smooth(.32f, .70f, s.treeCover());
            default -> smooth(.18f, .55f, s.treeCover());
        };
        float stable = (1 - smooth(.32f, .8f, s.slope())) * (1 - smooth(.12f, .45f,
                Math.max(s.wetness(), s.marineInfluence())));
        float height = this == MOUNTAIN_FOREST ? smooth(470, 920, metres) : smooth(5, 80, metres);
        return temp * water * canopy * stable * height;
    }

    /** Low-frequency seed-specific regions, with a narrower broken edge, in native model coordinates. */
    static int index(long seed, int x, int z, int scale, int choices, float suitability) {
        if (choices <= 0 || suitability <= 0) return -1;
        int nx = Math.floorDiv(x, scale), nz = Math.floorDiv(z, scale);
        float core = broadPatch(seed ^ 0x42494f4d4553L, nx, nz, 352);
        float threshold = .59f + .26f * (1 - suitability);
        if (core * .74f + .26f < threshold) return -1;
        float edge = broadPatch(seed ^ 0x4d415247494eL, nx, nz, 83);
        if (.74f * core + .26f * edge < threshold) return -1;
        if (choices == 1) return 0;
        float province = broadPatch(seed ^ 0x50524f56494eL, nx, nz, 718);
        return Math.min(choices - 1, (int) (province * choices));
    }
}
