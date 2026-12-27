package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.structure.ScaledStructureState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Publish once before spawn generation. No disk reads or inference from chunk workers. */
public final class WorldSurfaceRiverState {
    private static final Map<ServerLevel, State> WORLDS = new ConcurrentHashMap<>();
    private static volatile boolean streamsPresent;

    private WorldSurfaceRiverState() { }

    record State(SurfaceRiverTerrain terrain, SurfaceRiverPlan plan, SurfaceRiverAtlas atlas) { }

    public static void setStreamsPresent(boolean present) { streamsPresent = present; }
    public static boolean enabled(ServerLevel level) { return level != null && WORLDS.containsKey(level); }
    static State state(ServerLevel level) { return WORLDS.get(level); }
    public static java.util.function.IntBinaryOperator horizonGround(ServerLevel level) {
        State state = WORLDS.get(level);
        if (state == null) return (x, z) -> Integer.MIN_VALUE;
        if (state.atlas != null) return state.atlas.horizonGround();
        return (x, z) -> {
            if (!state.terrain.settings.contains(x, z)) return Integer.MIN_VALUE;
            var column = state.plan.column(x, z, state.terrain.ground(x, z));
            return SurfaceRiverAtlas.horizonGround(column);
        };
    }

    public static int version(ServerLevel level) {
        State state = WORLDS.get(level);
        return state == null ? 0 : state.atlas == null ? state.terrain.version() : state.atlas.version();
    }

    public static void clear() {
        for (State state : WORLDS.values()) if (state.atlas != null) state.atlas.close();
        WORLDS.clear();
    }

    public static void initialize(ServerLevel level, boolean newWorld) {
        if (level.dimension() != Level.OVERWORLD || TerrainDiffusionLifecycle.isPreviewServer(level.getServer())) return;
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Surface rivers require server initialization");
        var source = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
        if (source == null) return;
        Path world = level.getServer().getWorldPath(LevelResource.ROOT);
        Path directory = world.resolve("data/terrain_diffusion_surface_rivers");
        boolean fresh = Files.notExists(directory, LinkOption.NOFOLLOW_LINKS);
        boolean realism = source.naturalTerrainProfile() == 3;
        boolean defaultSurface = realism && !streamsPresent && !WorldRiverPreviewState.settings(level).enabled();
        if (fresh && (!newWorld || !Boolean.parseBoolean(System.getProperty("td.rivers.surface",
                Boolean.toString(defaultSurface))))) return;
        if (streamsPresent || WorldNaturalRiverState.enabled(level) || WorldRiverPreviewState.settings(level).enabled())
            throw new IllegalStateException("TD surface rivers require a world without Streams and river preview");
        int scale = WorldScaleManager.getCurrentScale();
        int profile = source.undergroundProfileVersion();
        long seed = level.getSeed();
        var log = LoggerFactory.getLogger("terrain-diffusion-mc/surface-rivers");
        try {
            long start = System.nanoTime();
            if (fresh) {
                Path regions = world.resolve("region");
                if (!Files.notExists(regions)) {
                    try (var files = Files.newDirectoryStream(regions, "r.*.mca")) {
                        if (files.iterator().hasNext()) throw new IOException("Refusing to add surface rivers to existing chunks");
                    }
                }
            }
            boolean infinite = fresh ? SurfaceRiverTiles.requested() : SurfaceRiverTiles.saved(directory);
            if (!infinite && level.getServer().getWorldData().worldGenOptions().generateStructures())
                throw new IllegalStateException("Finite TD surface rivers require generate-structures=false");
            var provider = LocalTerrainProvider.peekInstance();
            if ((fresh || infinite) && (provider == null || LocalTerrainProvider.getSeed() != seed))
                throw new IllegalStateException("Surface rivers require the initialized world terrain provider");
            if (infinite) {
                var configuration = new SurfaceRiverTiles.Settings(seed, scale, profile,
                        Math.round(WorldPipelineModelConfig.nativeResolution()), source.naturalTerrainProfile());
                var tiles = new SurfaceRiverTiles(directory, configuration, (x, z, side, spacing, meters, runoff) -> {
                    var climate = provider.sampleRiverTile(x, z, side, meters);
                    int k = 0;
                    for (int j = 0; j < side; j += spacing) for (int i = 0; i < side; i += spacing) {
                        var local = climate.sample(x + i, z + j);
                        runoff[k++] = SurfaceRiverTerrain.weight(local.precipitation(), local.temperature());
                    }
                }, fresh);
                var atlas = new SurfaceRiverAtlas(tiles, HeightConverter::convertToMinecraftHeight);
                var structures = (ScaledStructureState) (Object) level.getChunkSource().getGeneratorState();
                structures.terrainDiffusion$bindSurfaceRivers(SurfaceRiverService.structureView(atlas, realism));
                WORLDS.put(level, new State(null, null, atlas));
                log.info("TD surface rivers v{} {} regionSize={} spacing={} {}", atlas.version(), fresh ? "created" : "restored",
                        atlas.span(), SurfaceRiverTiles.SPACING * scale, configuration);
                return;
            }
            SurfaceRiverTerrain terrain;
            if (fresh) {
                var settings = SurfaceRiverTerrain.Settings.requested(seed, scale, profile);
                log.info("Sampling TD surface river terrain {}", settings);
                terrain = sample(settings, provider);
            } else {
                terrain = SurfaceRiverTerrain.read(directory, seed, scale, profile, HeightConverter::convertToMinecraftHeight);
            }
            var s = terrain.settings;
            long sampled = System.nanoTime();
            var plan = terrain.version() == 1
                    ? SurfaceRiverPlan.build(s.originX(), s.originZ(), s.size(), s.spacing(),
                            terrain.routingGrid(), null, terrain::ground)
                    : SurfaceRiverPlan.buildScaled(s.originX(), s.originZ(), s.size(), s.spacing(),
                            terrain.routingGrid(), terrain.oceanMask(), terrain::unitGround, scale,
                            terrain::ground, terrain.runoff());
            long planned = System.nanoTime();
            if (fresh) terrain.writeNew(directory);
            WORLDS.put(level, new State(terrain, plan, null));
            log.info("TD surface rivers v{} {} {} segments, longestMainstem={} {}Ms={} planningMs={} saveMs={} {}",
                    terrain.version(), fresh ? "created" : "restored", plan.segments().size(),
                    plan.longestMainstem(), fresh ? "sampling" : "read", (sampled - start) / 1_000_000L,
                    (planned - sampled) / 1_000_000L, (System.nanoTime() - planned) / 1_000_000L, s);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not initialize TD surface rivers. Check the world's terrain data.", failure);
        }
    }

    private static SurfaceRiverTerrain sample(SurfaceRiverTerrain.Settings settings, LocalTerrainProvider provider)
            throws IOException {
        int x = settings.modelX(), z = settings.modelZ(), side = settings.size() + 1;
        com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate climate;
        try {
            climate = LocalTerrainProvider.getBroadEcologyClimate(x, z, x + side, z + side, 1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted sampling surface river climate", interrupted);
        } catch (Exception failure) {
            throw new IOException("Could not sample surface river climate", failure);
        }
        return SurfaceRiverTerrain.sample(settings, TerrainDiffusionConfig.tileSize(), provider::fetchNativeRiverGround,
                HeightConverter::convertToMinecraftHeight, (px, pz) -> {
                    var local = climate.sample(px, pz);
                    return SurfaceRiverTerrain.weight(local.precipitation(), local.temperature());
                });
    }
}
