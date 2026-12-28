package com.github.xandergos.terraindiffusionmc.pipeline;

/** Narrow shore aprons selected from local exposure and relief, without changing terrain. */
public final class ShoreClassifier {
    // Local codes only. Positive IDs are reserved for the legacy compatibility palette.
    public static final short BEACH = -1, SNOWY_BEACH = -2, STONY_SHORE = -3;
    public static final short SHINGLE = -4;
    public static final short FROZEN = -10, COLD = -11, TEMPERATE = -12, LUKEWARM = -13, WARM = -14;
    public static final short DEEP_FROZEN = -15, DEEP_COLD = -16, DEEP_TEMPERATE = -17, DEEP_LUKEWARM = -18;
    private static final class Legacy {
        static final short GRAVEL = (short) (TerralithBiomeClassifier.biomeNames()
                .indexOf("terralith:gravel_beach") + 1);
    }
    private static final FastNoiseLite SUBSTRATE = substrate();

    private ShoreClassifier() { }

    public static boolean isGravel(short terrainId) {
        return terrainId == SHINGLE || terrainId > 0 && terrainId == Legacy.GRAVEL;
    }

    public static boolean isIndependentOcean(short id) { return id <= FROZEN && id >= DEEP_LUKEWARM; }

    /** Use the same 200 m shelf break as OceanDepthProfile, before block rounding.
     * Coral-bearing warm ocean is restricted to the shelf. Minecraft has no deep warm ocean. */
    public static short ocean(float elevation, float temperature) {
        boolean deep = elevation < -200;
        if (temperature < -2) return deep ? DEEP_FROZEN : FROZEN;
        if (temperature < 6) return deep ? DEEP_COLD : COLD;
        if (temperature < 16) return deep ? DEEP_TEMPERATE : TEMPERATE;
        if (deep) return DEEP_LUKEWARM;
        return temperature < 23 ? LUKEWARM : WARM;
    }

    private static FastNoiseLite substrate() {
        FastNoiseLite noise = new FastNoiseLite(19073);
        noise.SetNoiseType(FastNoiseLite.NoiseType.Perlin);
        noise.SetFrequency(1f / 768f);
        return noise;
    }

    /** Zero retains the adjacent land ecosystem. Distances are blocks; elevations are physical metres. */
    public static short select(int x, int z, float elevation, float slope, float temperature,
                               float moisture, float distance, float openWater, float relief) {
        return coast(x, z, elevation, slope, temperature, moisture, distance, openWater, relief, false, 0);
    }

    public static short selectForProfile(int x, int z, float elevation, float slope, float temperature,
                                         float moisture, float distance, float openWater, float relief, boolean independent) {
        return selectForProfile(x, z, elevation, slope, temperature, moisture, distance, openWater, relief, independent, 0);
    }

    public static short selectForProfile(int x, int z, float elevation, float slope, float temperature,
                                         float moisture, float distance, float openWater, float relief,
                                         boolean independent, int profile) {
        return independent ? coast(x, z, elevation, slope, temperature, moisture, distance, openWater, relief, true, profile)
                : select(x, z, elevation, slope, temperature, moisture, distance, openWater, relief);
    }

    private static short coast(int x, int z, float elevation, float slope, float temperature,
                               float moisture, float distance, float openWater, float relief, boolean independent, int profile) {
        if (elevation < 0 || distance > 24 || openWater < .25f) return 0;
        float exposure = EcologyClassifier.smooth(.25f, .5f, openWater);
        float rock = Math.max(slope, relief);
        if (rock >= .32f) {
            return distance <= 4 + 6 * exposure && elevation <= 150 ? STONY_SHORE : 0;
        }
        // Wet, sheltered banks retain soil and vegetation instead of a universal mineral rim.
        float sediment = .5f + SUBSTRATE.GetNoise(x, z);
        float wetBank = EcologyClassifier.smooth(.85f, 1.4f, moisture);
        float width = 4 + 10 * exposure - 5 * wetBank + 4 * sediment;
        if (wetBank > .6f && (exposure < .65f || sediment < .4f)) return 0;
        float maxElevation = 24 + 24 * exposure;
        if (distance > width || elevation > maxElevation) return 0;
        // Name a persistent snow coast using the climate envelope. The per-column
        // retention and dither still decide which individual blocks collect snow.
        if (profile >= 6 ? EcologyClassifier.naturalSnowCoverage(temperature, 0) >= .5f : temperature < 0)
            return SNOWY_BEACH;
        if (independent) {
            // NOAA ESI Guidelines v5, shoreline classification (exposure, slope, substrate):
            // https://response.restoration.noaa.gov/sites/default/files/ESI_Guidelines_V5_2026.pdf#page=20
            // Concepts only. TD's own thresholds use open water as a wave-exposure proxy.
            // Keep the existing shore footprint so this never changes wetland shaping.
            float energy = exposure * (.35f + .65f * EcologyClassifier.smooth(.065f, .25f, rock));
            float supply = EcologyClassifier.smooth(.16f, .82f, sediment);
            return energy * (.48f + .52f * supply) > .56f ? SHINGLE : BEACH;
        }
        // Coarse material needs a regional supply as well as wave exposure. Relief lowers
        // the substrate threshold, but cannot turn every rolling coast into gravel.
        float gravelThreshold = .76f - .18f * EcologyClassifier.smooth(.12f, .30f, rock)
                - .05f * exposure;
        if (exposure >= .5f && rock >= .14f && sediment > gravelThreshold) return Legacy.GRAVEL;
        return BEACH;
    }
}
