package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.List;

/** Continuous ecological controls; biome labels never drive the vegetation or soil blend. */
public final class EcologyClassifier {
    public static final List<String> BIOMES = List.of(
            "temperate_forest", "temperate_woodland", "temperate_grassland",
            "boreal_forest", "boreal_woodland", "cold_grassland",
            "dry_woodland", "dry_grassland", "tropical_forest", "tropical_woodland", "desert",
            "snowy_boreal_forest", "temperate_rainforest", "montane_forest", "steppe",
            "snowy_boreal_woodland", "snowy_tundra", "alpine_tundra", "glacial_highlands",
            "reed_marsh", "freshwater_swamp", "mangrove_swamp", "riparian_forest");
    private static final FastNoiseLite VARIATION = variation();
    public record Sample(int biomeId, float treeCover, float temperature, float moisture, float slope,
                         float wetness, float marineInfluence) {
        public Sample(int biomeId, float treeCover, float temperature, float moisture, float slope) {
            this(biomeId, treeCover, temperature, moisture, slope, 0, 0);
        }
    }
    public record Selection(Sample sample, short terrainBiomeId) { }

    private EcologyClassifier() { }

    private static FastNoiseLite variation() {
        FastNoiseLite noise = new FastNoiseLite(73119);
        noise.SetNoiseType(FastNoiseLite.NoiseType.Perlin);
        noise.SetFrequency(1f / 768f);
        return noise;
    }

    /** Shared cold exposure: a sparse snow/low-vegetation ecotone before the frozen core. */
    public static float coldState(float temperature) {
        return 1 - smooth(-4, 1, temperature);
    }

    /** Relief is rise/run, not absolute altitude. Flat polar lowlands remain tundra/forest. */
    public static float alpineExposure(float temperature, float slope, float relief) {
        return coldState(temperature) * smooth(.25f, .85f, Math.max(slope, relief));
    }

    /** Compatibility diagnostic alias for cold exposure; alpine identity additionally needs relief. */
    public static float alpineCoverage(int x, int z, float elevation,
                                       float regionalTemperature, float regionalElevation) {
        float temperature = localTemperature(elevation, regionalTemperature, regionalElevation);
        return alpineCoverage(x, z, elevation, temperature);
    }

    /** Cached feature-facing form: temperature has already received the local altitude correction. */
    public static float alpineCoverage(int x, int z, float elevation, float temperature) {
        return coldState(temperature);
    }

    /** Compatibility entry point; highland and lowland snow use exactly the same cold state. */
    public static boolean alpineSnowCover(int x, int z, float elevation, float temperature) {
        return naturalSnowCover(x, z, elevation, temperature);
    }

    /** Continuous cold-lowland and alpine exposure, using the actual local surface climate. */
    public static float naturalSnowCoverage(int x, int z, float elevation, float temperature) {
        return naturalSnowCoverage(temperature, 0);
    }

    public static float naturalSnowCoverage(float temperature, float retention) {
        float cold = coldState(temperature);
        // Aspect/concavity only shape an existing transition, never create a warm snow island.
        float retained = cold + .06f * clamp(retention, -.65f, .65f) * 4 * cold * (1 - cold);
        return smooth(.35f, .65f, retained);
    }

    /** One column decision for both forest floor and crown; biome names never override it. */
    public static boolean naturalSnowCover(int x, int z, float elevation, float temperature) {
        return naturalSnowCover(x, z, elevation, temperature, 0);
    }

    public static boolean naturalSnowCover(int x, int z, float elevation, float temperature, float retention) {
        float coverage = naturalSnowCoverage(temperature, retention);
        if (coverage <= 0) return false;
        if (coverage >= 1) return true;
        // Column-scale texture only. No broad noise mask can invent detached climate regions.
        long bits = (long) Math.floorDiv(x, 2) * 0x9E3779B97F4A7C15L
                ^ (long) Math.floorDiv(z, 2) * 0xC2B2AE3D27D4EB4FL;
        bits = (bits ^ (bits >>> 30)) * 0xBF58476D1CE4E5B9L;
        bits = (bits ^ (bits >>> 27)) * 0x94D049BB133111EBL;
        float threshold = ((bits ^ (bits >>> 31)) >>> 40) / 16777216f;
        return threshold < coverage;
    }

    /**
     * Water follows the same local cold transition as exposed land.  Keeping a
     * separate name makes the freeze contract explicit: a marginal climate must
     * not turn every water column in a model/tile region into one hard ice slab.
     */
    public static boolean naturalIceCover(int x, int z, float elevation, float temperature, float retention) {
        return naturalSnowCover(x, z, elevation, temperature, retention);
    }

    public static boolean naturalIceCover(int x, int z, float elevation, float temperature) {
        return naturalIceCover(x, z, elevation, temperature, 0);
    }

    /** Signed coverage margin retained for diagnostics; elevation never independently enables snow. */
    public static float naturalSnowMargin(float elevation, float temperature, float retention) {
        return naturalSnowCoverage(temperature, retention) - .5f;
    }

    /**
     * One-block terrain retention from the existing smooth elevation halo. Heights and spacing are metres.
     * Rows run south (+Z), columns east (+X): positive dZ is a north-facing, shaded downslope.
     * The bounded local Laplacian indicates concavity only; it is not a basin or snow-transport simulation.
     */
    public static float[] snowRetention(float[] padded, int height, int width, float metersPerBlock) {
        if (height <= 0 || width <= 0 || padded.length != (height + 2) * (width + 2)
                || !Float.isFinite(metersPerBlock) || metersPerBlock <= 0)
            throw new IllegalArgumentException("Snow retention requires a one-block halo and positive metre spacing");
        float[] retention = new float[height * width];
        int stride = width + 2;
        float inverseSpacing = 1 / metersPerBlock;
        for (int z = 0; z < height; z++) for (int x = 0; x < width; x++) {
            int p = (z + 1) * stride + x + 1;
            float west = padded[p - 1], east = padded[p + 1];
            float north = padded[p - stride], south = padded[p + stride];
            float nw = padded[p - stride - 1], ne = padded[p - stride + 1];
            float sw = padded[p + stride - 1], se = padded[p + stride + 1];
            float dx = (ne + 2 * east + se - nw - 2 * west - sw) * .125f * inverseSpacing;
            float dz = (sw + 2 * south + se - nw - 2 * north - ne) * .125f * inverseSpacing;
            float slope = (float) Math.sqrt(dx * dx + dz * dz);
            float concavity = (west + east + north + south - 4 * padded[p]) * inverseSpacing * inverseSpacing;
            float value = .28f * dz / (float) Math.sqrt(1 + slope * slope)
                    - .22f * smooth(.4f, 1.6f, slope) + .12f * clamp(24 * concavity, -1, 1);
            retention[z * width + x] = Float.isFinite(value) ? clamp(value, -.65f, .65f) : 0;
        }
        return retention;
    }

    public static boolean alpineSnowCover(int x, int z, float elevation,
                                         float regionalTemperature, float regionalElevation) {
        return alpineSnowCover(x, z, elevation, localTemperature(elevation, regionalTemperature, regionalElevation));
    }

    public static float localTemperature(float elevation, float regionalTemperature, float regionalElevation) {
        float lapse = .006f * (Math.max(0, elevation) - Math.max(0, regionalElevation));
        return regionalTemperature - 2 * (float) Math.tanh(lapse / 2);
    }

    /**
     * Both regional inputs describe the same smoothed land surface. Apply a lapse
     * only to the residual in physical metres, including when descending to sea level.
     * Annual rainfall relative to evaporative demand is a proxy for humid air.
     * TD's 5.5..7 C/km range is an annual-climate approximation, not a sounding.
     * In cold air the wet and dry rates converge. No further correction from game Y.
     */
    public static float independentTemperature(float elevation, float regionalTemperature,
                                               float regionalRainfall, float regionalElevation) {
        float humidity = smooth(.35f, 1.45f, regionalMoisture(regionalTemperature, regionalRainfall));
        float rate = .007f - .0015f * humidity * smooth(-20, 5, regionalTemperature);
        return regionalTemperature - rate * (Math.max(0, elevation) - Math.max(0, regionalElevation));
    }

    private static float regionalMoisture(float temperature, float rainfall) {
        return clamp(rainfall / (500f + 20f * Math.max(0, temperature)), 0, 2);
    }

    /** Coarse map, locate and offline callers without a drainage neighbourhood. */
    public static Selection select(int x, int z, float elevation, float slope, boolean coast,
                                   float regionalTemperature, float regionalRainfall, float regionalElevation,
                                   boolean independent) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                coast ? 1 : Float.POSITIVE_INFINITY, coast ? .5f : 0, slope, 0, Float.NaN, slope, independent);
    }

    public static Selection select(int x, int z, float elevation, float slope, boolean coast,
                                   float regionalTemperature, float regionalRainfall, float regionalElevation) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                coast ? 1 : Float.POSITIVE_INFINITY, coast ? .5f : 0, slope);
    }

    public static Selection select(int x, int z, float elevation, float slope,
                                   float regionalTemperature, float regionalRainfall, float regionalElevation,
                                   float waterDistance, float openWater, float relief) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, 0);
    }

    public static Selection select(int x, int z, float elevation, float slope,
                                   float regionalTemperature, float regionalRainfall, float regionalElevation,
                                   float waterDistance, float openWater, float relief, float valleyPotential) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, Float.NaN);
    }

    public static Selection select(int x, int z, float elevation, float slope,
                                   float regionalTemperature, float regionalRainfall, float regionalElevation,
                                   float waterDistance, float openWater, float relief, float valleyPotential,
                                   float marineTerrainPotential) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, relief);
    }

    static Selection select(int x, int z, float elevation, float slope,
                            float regionalTemperature, float regionalRainfall, float regionalElevation,
                            float waterDistance, float openWater, float relief, float valleyPotential,
                            float marineTerrainPotential, float alpineRelief) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief, false);
    }

    static Selection select(int x, int z, float elevation, float slope,
                            float regionalTemperature, float regionalRainfall, float regionalElevation,
                            float waterDistance, float openWater, float relief, float valleyPotential,
                            float marineTerrainPotential, float alpineRelief, boolean independent) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief, independent, 0);
    }

    /** South-facing slopes receive more sun, consistent with snowRetention's north-facing shade.
     * Centre differences use only the existing elevation halo, with spacing in physical metres. */
    public static float sunExposure(float[] padded, int i, int stride, float spacing) {
        float south = padded[i - stride] - padded[i + stride];
        float east = padded[i - 1] - padded[i + 1];
        float incidence = south / (float) Math.sqrt(4 * spacing * spacing + east * east + south * south);
        return Float.isFinite(incidence) ? clamp(incidence * 1.65f, -1, 1) : 0;
    }

    public static Selection select(int x, int z, float elevation, float slope,
                            float regionalTemperature, float regionalRainfall, float regionalElevation,
                            float waterDistance, float openWater, float relief, float valleyPotential,
                            float marineTerrainPotential, float alpineRelief, boolean independent, float sun) {
        return select(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief,
                independent, sun, 0);
    }

    public static Selection select(int x, int z, float elevation, float slope,
                            float regionalTemperature, float regionalRainfall, float regionalElevation,
                            float waterDistance, float openWater, float relief, float valleyPotential,
                            float marineTerrainPotential, float alpineRelief, boolean independent, float sun, int profile) {
        float temperature = independent
                ? independentTemperature(elevation, regionalTemperature, regionalRainfall, regionalElevation)
                : localTemperature(elevation, regionalTemperature, regionalElevation);
        // A small annual heat gain benefits cold stands. On warm slopes the increased
        // evaporative demand instead reduces root-zone moisture. Keep the drainage model
        // and regional climate observations unchanged, especially at water margins.
        float exposure = independent ? sun * smooth(20, 110, elevation) * smooth(.03f, .24f, slope)
                * (1 - smooth(.02f, .35f, valleyPotential)) : 0;
        float drying = .22f * exposure * smooth(-3, 14, temperature);
        return classify(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief,
                independent, temperature + 1.6f * exposure, drying, profile);
    }

    /** Preserve old basin cuts. New basins reuse the exact microclimate of the surface label. */
    static Selection drainage(Selection surface, int profile, int x, int z, float elevation, float slope,
                              float regionalTemperature, float regionalRainfall, float regionalElevation,
                              float waterDistance, float openWater, float relief, float valleyPotential,
                              float marineTerrainPotential, float alpineRelief) {
        if (profile >= 6) return surface;
        return classify(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief,
                true, localTemperature(elevation, regionalTemperature, regionalElevation));
    }

    static Selection classify(int x, int z, float elevation, float slope,
                              float regionalTemperature, float regionalRainfall, float regionalElevation,
                              float waterDistance, float openWater, float relief, float valleyPotential,
                              float marineTerrainPotential, float alpineRelief, boolean independent, float temperature) {
        return classify(x, z, elevation, slope, regionalTemperature, regionalRainfall, regionalElevation,
                waterDistance, openWater, relief, valleyPotential, marineTerrainPotential, alpineRelief,
                independent, temperature, 0, 0);
    }

    private static Selection classify(int x, int z, float elevation, float slope,
                              float regionalTemperature, float regionalRainfall, float regionalElevation,
                              float waterDistance, float openWater, float relief, float valleyPotential,
                              float marineTerrainPotential, float alpineRelief, boolean independent, float temperature,
                              float drying, int profile) {
        float regionalMoisture = regionalMoisture(regionalTemperature, regionalRainfall);
        // Relative relief changes soil retention, not rainfall or regional biome identity.
        // Multiplicative bounds preserve deserts and wet forests; no neighbouring tile is queried.
        float drainage = .08f * smooth(30, 450, elevation - regionalElevation)
                + .06f * smooth(.15f, 1.0f, slope);
        float shelter = .06f * smooth(30, 400, regionalElevation - elevation);
        float moisture = clamp(regionalMoisture * (1 + shelter - drainage - drying), 0, 2);
        if (elevation < 0) {
            if (independent) return terrain(ShoreClassifier.ocean(elevation, temperature), temperature, moisture, slope);
            short water = TerralithBiomeClassifier.selectSurface(x, z, (short) 41,
                    elevation, slope, temperature, regionalRainfall, 0, false);
            return terrain(water, temperature, moisture, slope);
        }
        // Valley potential already excludes sloping habitat at landscape scale.
        // Reapplying the block-scale slope here fragments its transition into speckles.
        float wetness = WetlandEcology.wetness(temperature, moisture, valleyPotential);
        if (openWater > 0 && Float.isFinite(waterDistance)) wetness *= smooth(0, 24, waterDistance);
        float marine = Float.isNaN(marineTerrainPotential)
                ? WetlandEcology.marineInfluence(elevation, slope, temperature, moisture,
                        waterDistance, openWater, relief)
                : WetlandEcology.marineClimate(temperature, moisture) * marineTerrainPotential;
        short shore = ShoreClassifier.selectForProfile(x, z, elevation, slope, temperature, moisture,
                waterDistance, openWater, relief, independent, profile);
        if (shore != 0 && marine < .15f) return terrain(shore, temperature, moisture, slope);
        if (shore != 0) wetness *= smooth(.15f, .45f, marine);
        float cold = coldState(temperature);
        float alpine = alpineExposure(temperature, slope, alpineRelief);

        float regionalCover = smooth(.38f, 1.22f, regionalMoisture);
        float localCover = smooth(.38f, 1.22f, moisture);
        // Slope is rise/run: soil-covered hills must not become treeless at 40 degrees.
        // Local substrate and tree clearance still reject unsuitable rocky ledges.
        float cover = localCover * (1 - smooth(.35f, 1.80f, slope))
                * smooth(-12, -4, temperature) * (.90f + .10f * VARIATION.GetNoise(x, z));
        // Finish thinning before the alpine identity starts; temperature and relief vary continuously.
        cover *= 1 - smooth(.15f, .65f, alpine);
        int id;
        // Legacy warm identities used the regional observation even on distant summits.
        float climate = independent ? temperature : regionalTemperature;
        if (regionalMoisture < .30f && climate > 10) id = 11;
        else if (climate < 5) id = regionalCover > .65f ? 4 : regionalCover > .22f ? 5 : 6;
        else if (climate >= 23 && regionalMoisture >= .65f) id = regionalCover > .65f ? 9 : 10;
        // Dry woodland needs its own aridity band: the generic cover cut-off restricted
        // it to moisture 0.635..0.65. Cover itself remains continuous across this label.
        else if (regionalMoisture < .65f && climate > 17) id = regionalMoisture >= .52f ? 7 : 8;
        else id = regionalCover > .65f ? 1 : regionalCover > .22f ? 2 : 3;
        // Append finer regional identities without changing existing numeric IDs
        // or using labels to change continuous vegetation/material controls.
        if (cold >= .5f) {
            if (alpine >= .65f) id = temperature <= -8 ? 19 : 18;
            else if (temperature <= -10) id = 17;
            else id = localCover > .65f ? 12 : localCover > .22f ? 16 : 17;
        }
        else if (id == 1 && (independent ? montane(temperature, regionalTemperature, alpineRelief)
                : regionalElevation >= 700)) id = 14;
        else if (id == 1 && regionalMoisture >= 1.45f) id = 13;
        else if (id == 3 && climate <= 17 && regionalMoisture < .52f) id = 15;
        Sample habitat = new Sample(id, clamp(cover, 0, 1), temperature, moisture, slope, wetness, marine);
        id = WetlandEcology.biomeId(id, habitat);
        cover = WetlandEcology.treeCover(cover, WetlandEcology.weights(habitat));
        // A retained shore cannot receive trees. Once marine habitat takes over,
        // grow its canopy in after the beach-to-land terrain transition.
        if (shore != 0) cover *= smooth(.15f, .45f, marine);
        return new Selection(new Sample(id, cover, temperature, moisture, slope, wetness, marine), (short) 0);
    }

    private static boolean montane(float temperature, float regionalTemperature, float relief) {
        // A cool upland may be a ridge in a warm region or part of a rugged cool range.
        // A smooth plateau at the regional mean does not acquire a mountain label by altitude.
        float uplift = smooth(.8f, 4, regionalTemperature - temperature);
        float rugged = smooth(.12f, .55f, relief);
        return Math.max(uplift, rugged) * (1 - smooth(12, 20, temperature)) >= .5f;
    }

    private static Selection terrain(short id, float temperature, float moisture, float slope) {
        return new Selection(new Sample(0, 0, temperature, moisture, slope), id);
    }


    public static float smooth(float low, float high, float value) {
        float t = clamp((value - low) / (high - low), 0, 1);
        return t * t * (3 - 2 * t);
    }
    private static float clamp(float value, float low, float high) { return Math.max(low, Math.min(high, value)); }
}
