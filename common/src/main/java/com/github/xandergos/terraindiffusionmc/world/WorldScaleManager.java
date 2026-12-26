package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundGeneration;

/**
 * Runtime access for world-scoped terrain scale.
 */
public final class WorldScaleManager {
    public static final int DEFAULT_SCALE = 2;
    private static final int MIN_SCALE = 1;
    public static final int MAX_SCALE = 6;

    private static volatile int currentScale = DEFAULT_SCALE;
    private static volatile boolean fastGroundSampling;
    private static volatile int naturalTerrainProfile;

    private WorldScaleManager() {
    }

    /**
     * Loads or creates per-world scale settings and sets the active runtime value.
     *
     * <p>If the world has no explicit stored scale yet, this applies pending
     * world-creation selection when present, otherwise falls back to {@value #DEFAULT_SCALE}.
     */
    public static void initializeForWorld(ServerLevel serverWorld) {
        WorldScaleSettingsState worldScaleSettingsState = serverWorld.getDataStorage()
                .computeIfAbsent(WorldScaleSettingsState.TYPE, "terrain_diffusion_world_settings");

        if (!worldScaleSettingsState.hasExplicitScale()) {
            Integer pendingScale = WorldScaleSelectionState.consumePendingScale();
            int resolvedScale = pendingScale != null ? pendingScale : DEFAULT_SCALE;
            worldScaleSettingsState.setScale(resolvedScale);
        }

        currentScale = clampScale(worldScaleSettingsState.getScale());
        fastGroundSampling = worldScaleSettingsState.isFastGroundSampling();
        var source = TerrainDiffusionBiomeSources.find(serverWorld.getChunkSource().getGenerator().getBiomeSource());
        naturalTerrainProfile = source == null ? 0 : source.naturalTerrainProfile();
        if (source != null) {
            source.bindRegionalSurfaces(serverWorld.registryAccess());
            ((RegionalSurfaceSystem) (Object) serverWorld.getChunkSource().randomState().surfaceSystem())
                    .terrainDiffusion$bindRegionalSource(source);
            var structures = (com.github.xandergos.terraindiffusionmc.world.structure.ScaledStructureState)
                    (Object) serverWorld.getChunkSource().getGeneratorState();
            var path = serverWorld.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("data").resolve(com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan.FILE);
            structures.terrainDiffusion$bindSpacing(worldScaleSettingsState.bindStructureSpacingScale(),
                    com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan.load(path, serverWorld.getSeed(), currentScale));
        }
    }

    /**
     * Returns the currently active world scale.
     */
    public static int getCurrentScale() {
        Integer preview = com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.previewScale();
        if (preview != null) return preview;
        return currentScale;
    }

    public static boolean isFastGroundSampling() {
        String override = Boolean.getBoolean("td.streamsProbe")
                ? System.getProperty("td.inference.fastGround") : null;
        return override == null ? fastGroundSampling : Boolean.parseBoolean(override);
    }

    /**
     * Updates world scale for the currently loaded world and persists it immediately.
     */
    public static void setCurrentScale(ServerLevel serverWorld, int configuredScale) {
        int clampedScale = clampScale(configuredScale);
        if (clampedScale != currentScale && com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState
                .enabled(serverWorld.getServer().overworld()))
            throw new IllegalArgumentException("Cannot rescale a saved TD surface river network");
        if (serverWorld.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise
                && UndergroundGeneration.isEnabled(noise)) {
            var source = TerrainDiffusionBiomeSources.find(noise.getBiomeSource());
            if (source.boundUndergroundScale() != clampedScale)
                throw new IllegalArgumentException("Choose TD scale when creating a deep world; existing geology cannot be rescaled");
        }

        WorldScaleSettingsState worldScaleSettingsState = serverWorld.getDataStorage()
                .computeIfAbsent(WorldScaleSettingsState.TYPE, "terrain_diffusion_world_settings");

        worldScaleSettingsState.setScale(clampedScale);
        currentScale = clampedScale;
    }

    /** Whether the active world uses the natural ecology terrain profile. */
    public static boolean isNaturalTerrain() { return naturalTerrainProfile != 0; }
    public static int naturalTerrainProfile() { return naturalTerrainProfile; }

    /** Clamps world scale to supported runtime bounds. */
    public static int clampScale(int configuredScale) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, configuredScale));
    }
}
