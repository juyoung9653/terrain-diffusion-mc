package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.pipeline.*;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.ecology.FreshForest;
import com.github.xandergos.terraindiffusionmc.world.ecology.SeedBlocks;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverHydraulics.Sediment;
import com.google.gson.Gson;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.*;
import java.util.*;

/** One independent, scale-one profile-6 window, with optional infinite river planning. */
public final class NativeWindow {
    static final int HALO = 18, SEA = 62, UNDERGROUND = 1;
    private final long seed;
    private final int x0, z0, size;
    private final int[] meters, ground, original, biomeIds, terrainBiomeIds, lakeDelta;
    private final int[] haloMeters, haloBiomeIds, haloTerrainBiomeIds, haloWetlandWaterLevels;
    private final Integer[] water, seal;
    private final String[] waterKind, bed, sediment;
    private final float[] groundwaterDepth;
    private final double[] bedPatch, flowSpeed;
    private final List<String> biomeNames = EcologyClassifier.BIOMES;
    private final Map<String, float[]> climate = new LinkedHashMap<>(), trace = new LinkedHashMap<>();
    private final Map<String, Object> metrics = new LinkedHashMap<>();

    NativeWindow(long seed, int x0, int z0, int size) {
        this.seed = seed;
        this.x0 = x0;
        this.z0 = z0;
        this.size = size;
        int n = size * size, side = size + 2 * HALO;
        meters = new int[n];
        ground = new int[n];
        original = new int[n];
        biomeIds = new int[n];
        terrainBiomeIds = new int[n];
        lakeDelta = new int[n];
        haloMeters = new int[side * side];
        haloBiomeIds = new int[side * side];
        haloTerrainBiomeIds = new int[side * side];
        haloWetlandWaterLevels = new int[side * side];
        water = new Integer[n];
        seal = new Integer[n];
        waterKind = new String[n];
        bed = new String[n];
        sediment = new String[n];
        groundwaterDepth = new float[n];
        bedPatch = new double[n];
        flowSpeed = new double[n];
        for (String field : List.of("treeCover", "temperature", "moisture", "slope", "wetness",
                                    "marineInfluence", "snowRetention", "openWaterFraction"))
            climate.put(field, new float[n]);
        for (String field : List.of("erosion", "sediment", "coarse", "slide", "glacier", "upstreamX", "upstreamZ"))
            trace.put(field, new float[n]);
    }

    private void base(LocalTerrainProvider.HeightmapData tile, int i, int j, int x, int z) {
        int side = size + 2 * HALO;
        int h = (z - z0 + HALO) * side + (x - x0 + HALO);
        short elevation = tile.heightmap[j][i];
        haloMeters[h] = elevation;
        haloBiomeIds[h] = tile.ecology.biomeId(i, j);
        haloTerrainBiomeIds[h] = tile.ecology.terrainBiomeId(i, j);
        haloWetlandWaterLevels[h] = tile.wetlandWaterLevels == null ? 0 : tile.wetlandWaterLevels[j][i];
        if (x < x0 || z < z0 || x >= x0 + size || z >= z0 + size) return;
        int k = (z - z0) * size + x - x0;
        meters[k] = elevation;
        ground[k] = original[k] = HeightConverter.convertToMinecraftHeight(elevation, 1, UNDERGROUND) - 1;
        int level = haloWetlandWaterLevels[h];
        int surface = Math.max(SEA, level - 1);
        if (surface > ground[k]) water[k] = surface;
        waterKind[k] = water[k] == null ? "dry" : level > 0 ? "wetland" : "ocean";
        var s = tile.ecology.sample(i, j);
        biomeIds[k] = s.biomeId();
        terrainBiomeIds[k] = haloTerrainBiomeIds[h];
        climate.get("treeCover")[k] = s.treeCover();
        climate.get("temperature")[k] = s.temperature();
        climate.get("moisture")[k] = s.moisture();
        climate.get("slope")[k] = s.slope();
        climate.get("wetness")[k] = s.wetness();
        climate.get("marineInfluence")[k] = s.marineInfluence();
        climate.get("snowRetention")[k] = tile.ecology.snowRetention(i, j);
        climate.get("openWaterFraction")[k] = tile.ecology.openWaterFraction(i, j);
        var t = tile.terrainTrace(i, j);
        trace.get("erosion")[k] = t.erosion();
        trace.get("sediment")[k] = t.sediment();
        trace.get("coarse")[k] = t.coarse();
        trace.get("slide")[k] = t.slide();
        trace.get("glacier")[k] = t.glacier();
        trace.get("upstreamX")[k] = t.upstreamX();
        trace.get("upstreamZ")[k] = t.upstreamZ();
        // UndergroundGeneration.climateColumn, before the lake recharge term.
        float rain = s.moisture() * (500 + 20 * Math.max(0, s.temperature()));
        groundwaterDepth[k] = RealisticTerrain.waterTableDepthMeters(seed, x, z, elevation,
                s.slope(), s.temperature(), rain);
        bedPatch[k] = SurfaceRiverHydraulics.patch(seed, x, z, 1);
    }

    private void terrain(LocalTerrainProvider provider) {
        // Profile 6 runs every latent window as a singleton. handle1x adds the full
        // shoreline, ecology and erosion borders around any scale-one preview.
        int left = x0 - HALO, top = z0 - HALO, side = size + 2 * HALO;
        System.out.println("TERRAIN 1");
        var tile = provider.fetchPreviewEcology(top, left, top + side, left + side);
        for (int j = 0; j < side; j++) for (int i = 0; i < side; i++)
            base(tile, i, j, left + i, top + j);
        metrics.put("terrainTiles", 1);
        metrics.put("terrainWindowSize", side);
        // The block simulation still addresses the original terrain tile grid.
        metrics.put("terrainTileSize", LocalTerrainProvider.sampleTileSize());
    }

    private void channel(SurfaceRiverAtlas.Core core, int x, int z, int k) {
        groundwaterDepth[k] = core.lakes().rechargedDepth(x, z, groundwaterDepth[k]);
        lakeDelta[k] = core.lakes().delta(x, z);
        if (!core.touchesChunk(x >> 4, z >> 4)) return;
        var sample = core.plan().sample(x, z, core.ground(x, z));
        var c = core.combine(x, z, sample.column());
        if (!c.active()) return;
        seal[k] = c.sealY();
        boolean wet = c.waterY() > c.groundY();
        int floor = original[k];
        if (c != sample.column()) {
            // A dry rim is only filled up to the seal. Existing higher soil remains.
            if (wet) {
                ground[k] = c.groundY();
                water[k] = c.waterY();
                waterKind[k] = "lake";
            } else {
                ground[k] = Math.max(floor, Math.min(c.groundY(), c.sealY() + 2));
                if (water[k] != null && water[k] <= ground[k]) water[k] = null;
                if (water[k] == null) waterKind[k] = "lake_bank";
            }
            return;
        }
        // No live chunk floor or biome tags here. Use the shaped terrain as floor.
        ground[k] = c.groundY() + (wet ? 0 : sample.bankDetail(floor));
        water[k] = wet ? c.waterY() : null;
        waterKind[k] = wet ? "river" : "bank";
        if (wet) flowSpeed[k] = SurfaceRiverHydraulics.speedV5(sample);
        var material = wet
                ? SurfaceRiverChannel.material(seed, x, z, sample, c.waterY() - ground[k], flowSpeed[k])
                : bankSediment(x, z, k, sample, floor - ground[k]);
        sediment[k] = material.name();
        if (wet) bed[k] = switch (material) {
            case SAND -> "minecraft:sand";
            case GRAVEL -> "minecraft:gravel";
            case COARSE_DIRT -> "minecraft:coarse_dirt";
            case CLAY -> "minecraft:clay";
            case ORIGINAL, ROCK -> null;
        };
    }

    // SurfaceRiverService and SurfaceRiverMaterials.bankSediment depend on a
    // live chunk. Use the same pre-carving skin as SeedBlocks and the unzoomed
    // quart at the bank to decide which gravel cuts retain soil or expose rock.
    private Sediment bankSediment(int x, int z, int k, SurfaceRiverPlan.Sample sample, int cut) {
        Sediment base = SurfaceRiverChannel.bankMaterial(seed, x, z, sample, cut);
        if (base != Sediment.GRAVEL || !sample.variedBanks()) return base;
        int quart = ((z & ~3) - z0 + HALO) * (size + 2*HALO) + (x & ~3) - x0 + HALO;
        boolean sandy = !sample.rockLedge() && switch (terrainBiomeIds[k]) {
            case ShoreClassifier.BEACH, ShoreClassifier.SNOWY_BEACH, ShoreClassifier.SHINGLE,
                    ShoreClassifier.WARM, ShoreClassifier.TEMPERATE -> true;
            case 0 -> haloTerrainBiomeIds[quart] == 0 && haloBiomeIds[quart] == 11;
            default -> false;
        };
        if (sample.rapids() && !sandy && cut >= 2 && sample.shore() != null) {
            int cliff = ground[k] - sample.shoreWater();
            if (cliff > 1) return 2*cut < cliff ? Sediment.ORIGINAL : Sediment.ROCK;
        }
        if (sandy && !sample.rapids()) {
            double gravel = SurfaceRiverChannel.shoalPatch(seed, x, z, sample.scale());
            double shelter = sample.normalizedOffset() * sample.bend() + sample.deposition();
            double energy = SurfaceRiverMorphology.smooth(.01, .06, sample.slope());
            if (gravel < .56 + .13*shelter - .38*energy) return Sediment.SAND;
        }
        return base;
    }

    private void rivers(LocalTerrainProvider provider, Path folder) throws IOException {
        var settings = new SurfaceRiverTiles.Settings(seed, 1, UNDERGROUND,
                Math.round(WorldPipelineModelConfig.nativeResolution()), 6);
        int[] count = {0};
        var inputs = new PreviewRiverInputs(provider, x0, z0, size, SurfaceRiverTiles.CORE, SurfaceRiverTiles.SIDE);
        var store = new SurfaceRiverTiles(folder, settings, (x, z, side, spacing, heights, runoff) -> {
            if (++count[0] == 1 || count[0] % 10 == 0) System.out.println("RIVER " + count[0]);
            var local = inputs.sample(x, z, heights);
            int k = 0;
            for (int j = 0; j < side; j += spacing) for (int i = 0; i < side; i += spacing) {
                var sample = local.sample(x + i, z + j);
                runoff[k++] = SurfaceRiverTerrain.weight(sample.precipitation(), sample.temperature());
            }
        }, true);
        try (var atlas = new SurfaceRiverAtlas(store, HeightConverter::convertToMinecraftHeight)) {
            for (int k = 0; k < size * size; k++) {
                int x = x0 + k % size, z = z0 + k / size;
                long key = atlas.key(x, z);
                var core = atlas.cached(key);
                if (core == null) core = atlas.request(key).join();
                channel(core, x, z, k);
            }
            metrics.put("riverVersion", atlas.version());
            metrics.put("river", atlas.metrics());
            metrics.put("riverPrefetched", inputs.reused());
        }
    }

    private static void generate(String[] args) throws IOException {
        var grid = new NativeWindow(Long.parseLong(args[0]), Integer.parseInt(args[1]),
                Integer.parseInt(args[2]), Integer.parseInt(args[3]));
        boolean rivers = Boolean.parseBoolean(args[4]);
        Path work = Path.of(args[5]);
        long started = System.nanoTime();
        try (var preview = LocalTerrainProvider.createPreviewSession(grid.seed, 1, 6, true)) {
            LocalTerrainProvider[] local = new LocalTerrainProvider[1];
            preview.run(() -> local[0] = LocalTerrainProvider.getInstance());
            long loaded = System.nanoTime();
            grid.terrain(local[0]);
            long terrain = System.nanoTime();
            if (rivers) grid.rivers(local[0], work.resolve("rivers"));
            grid.metrics.put("modelLoadSeconds", (loaded - started) * 1e-9);
            grid.metrics.put("terrainSeconds", (terrain - loaded) * 1e-9);
            grid.metrics.put("riverSeconds", (System.nanoTime() - terrain) * 1e-9);
            grid.metrics.put("backend", OnnxModel.getResolvedInferenceProvider());
            grid.metrics.put("resolution", WorldPipelineModelConfig.nativeResolution());
            grid.metrics.put("rivers", rivers);
            grid.metrics.put("undergroundProfile", UNDERGROUND);
            grid.metrics.put("naturalProfile", 6);
            grid.metrics.put("scale", 1);
            try (var out = Files.newBufferedWriter(work.resolve("window.json"), StandardOpenOption.CREATE_NEW)) {
                new Gson().toJson(grid, out);
            }
        }
    }

    // Use the same binary formats as the stand-alone tools, without launching two more JVMs per seed.
    private static void stage(String[] request) throws IOException {
        if (request.length < 2 || !request[1].matches("request-[A-Za-z0-9_-]+"))
            throw new IOException("Invalid stage path");
        Path folder = Path.of(request[1]);
        try (var input = Files.newInputStream(folder.resolve("input.bin"));
             var output = Files.newOutputStream(folder.resolve("result.bin"), StandardOpenOption.CREATE_NEW)) {
            if (request[0].equals("BLOCKS") && request.length == 2)
                SeedBlocks.simulate(input, output);
            else if (request[0].equals("FOREST") && request.length >= 3 && request.length <= 6)
                FreshForest.simulate(input, output, Arrays.copyOfRange(request, 2, request.length));
            else throw new IOException("Invalid stage request");
        }
    }

    /** Keep model sessions only. Each request owns a new provider, atlas, scope and output folder. */
    public static void main(String[] args) throws IOException {
        boolean terrainStarted = false;
        try (var input = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = input.readLine()) != null; ) {
                String[] request = line.split(" ");
                if (request[0].equals("BLOCKS") || request[0].equals("FOREST")) {
                    stage(request);
                    System.out.println("TD_WINDOW_READY " + request[1]);
                    continue;
                }
                if (request.length != 6 || !request[5].matches("request-[A-Za-z0-9_-]+"))
                    throw new IOException("Invalid window request");
                terrainStarted = true;
                if (PipelineModels.getInstance() == null) System.out.println("LOAD");
                generate(request);
                System.out.println("TD_WINDOW_READY " + request[5]);
            }
        } finally {
            // A blocks/forest-only comparison has no terrain assets to initialise or close.
            if (terrainStarted) {
                LocalTerrainProvider.shutdownAll();
                var models = PipelineModels.getInstance();
                if (models != null) models.close();
            }
        }
    }
}
