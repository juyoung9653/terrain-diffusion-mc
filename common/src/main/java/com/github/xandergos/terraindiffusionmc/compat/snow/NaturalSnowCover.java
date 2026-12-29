package com.github.xandergos.terraindiffusionmc.compat.snow;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.MiscOverworldPlacements;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome.Precipitation;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.lang.reflect.Method;

/** Surface snow placement and optional plant-preserving Snow! Real Magic! integration. */
public final class NaturalSnowCover {
    private static final int MAX_DEPTH = 96;
    private static final Method CONVERT = optional("snownee.snow.Hooks", "convert", LevelAccessor.class,
            BlockPos.class, BlockState.class, int.class, int.class, boolean.class);
    private static final Method RAW = optional("snownee.snow.block.SnowVariant", "srm$getRaw",
            BlockState.class, BlockGetter.class, BlockPos.class);

    private NaturalSnowCover() { }

    public static boolean isNatural(ChunkGenerator generator) {
        TerrainDiffusionBiomeSource source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        return source != null && source.naturalBiomes();
    }

    public static void decorate(WorldGenLevel level, ChunkGenerator generator, BlockPos origin, boolean vanilla) {
        RestoredSurface cover = vanilla ? RestoredSurface.claim(level, generator, origin) : null;
        freeze(level, vanilla ? generator : null, origin, cover);
        finish(level, generator, origin, cover);
    }

    public static void finish(WorldGenLevel level, ChunkGenerator generator, BlockPos origin) {
        finish(level, generator, origin, null);
    }

    private static void finish(WorldGenLevel level, ChunkGenerator generator, BlockPos origin, RestoredSurface cover) {
        if (!isNatural(generator)) return;
        int scale = Realism.enabled(generator) ? WorldScaleManager.getCurrentScale() : 0;
        boolean skipCliffs = NaturalEcology.habitatRevision(generator) >= 1;
        int x0 = origin.getX(), z0 = origin.getZ();
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int x = x0 + dx, z = z0 + dz;
            var surface = skipCliffs ? NaturalEcology.habitatSample(generator, x, z, scale)
                    : NaturalEcology.reliefSample(generator, x, z, scale);
            boolean eligible = eligible(surface, x, z);
            if (HabitatTrace.watches(x, z)) HabitatTrace.record(x, origin.getY(), z, "snow.finish",
                    surface == null ? "missing" : "eligible=" + eligible + " temperature=" + surface.climate().temperature()
                    + " retention=" + surface.snowRetention() + " slope=" + surface.hillslope());
            if (!eligible) continue;
            // One ground-climate decision caps the exposed crown and the sheltered floor.
            BlockPos exposed = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
            BlockPos ground = floor(level, x, z);
            int layers = scale == 0 || ground == null || surface.terrainBiomeId() != 0
                    || surface.climate().biomeId() == 0 ? 1
                    : surface.hillslope().snowLayers(surface.climate(), surface.snowRetention(), level.getSeed(),
                            x, z, scale, !ground.equals(exposed));
            boolean atGround = exposed.equals(ground);
            boolean topPlaced = place(level, exposed, atGround ? layers : 1, atGround ? cover : null);
            boolean floorPlaced = ground != null && !atGround && place(level, ground, layers, null);
            if (HabitatTrace.watches(x, z)) HabitatTrace.record(x, exposed.getY(), z, "snow.place",
                    "topPlaced=" + topPlaced + " top=" + level.getBlockState(exposed)
                    + " layers=" + layers + " floor=" + (ground == null ? "none" : ground.getY())
                    + " floorPlaced=" + (atGround ? topPlaced : floorPlaced)
                    + (ground == null ? "" : " floorState=" + level.getBlockState(ground)
                    + " support=" + level.getBlockState(ground.below())));
        }
    }

    public static boolean eligible(ChunkGenerator generator, int x, int z) {
        return eligible(NaturalEcology.surfaceSample(generator, x, z), x, z);
    }

    private static boolean eligible(NaturalEcology.SurfaceSample surface, int x, int z) {
        return surface != null && EcologyClassifier.naturalSnowCover(x, z, surface.elevation(),
                surface.climate().temperature(), surface.snowRetention());
    }

    /** Null delegates to vanilla outside TD; weather must never start model inference. */
    public static Boolean weatherEligible(LevelReader reader, BlockPos pos, boolean freezing) {
        ServerLevel level = reader instanceof WorldGenLevel worldgen ? worldgen.getLevel() : null;
        if (level == null) return null;
        var generator = level.getChunkSource().getGenerator();
        if (!isNatural(generator)) return null;
        var surface = NaturalEcology.cachedSurfaceSample(generator, pos.getX(), pos.getZ());
        if (surface == null) {
            // Saved profile-3 chunks without live weather columns use the saved biome on both sides.
            if (reader instanceof ServerLevel && Realism.enabled(generator)) {
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk == null) return null;
                var biome = chunk.getNoiseBiome(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
                return biome.value().getPrecipitationAt(pos) == Precipitation.SNOW;
            }
            // Preserve already generated snow/ice without repainting a label's entire transition.
            BlockState existing = reader.getBlockState(pos);
            return freezing ? existing.is(Blocks.ICE) : isSnow(existing)
                    || reader.getBlockState(pos.below()).is(Blocks.SNOW_BLOCK);
        }
        return freezing
                ? EcologyClassifier.naturalIceCover(pos.getX(), pos.getZ(), surface.elevation(),
                        surface.climate().temperature(), surface.snowRetention())
                : EcologyClassifier.naturalSnowCover(pos.getX(), pos.getZ(), surface.elevation(),
                        surface.climate().temperature(), surface.snowRetention());
    }

    public static Precipitation phase(Precipitation original, Level level, BlockPos pos) {
        if (original == Precipitation.NONE
                || !(level instanceof ServerLevel server) || !Realism.enabled(server)) return original;
        Boolean snow = weatherEligible(server, pos, false);
        return snow == null ? original : snow ? Precipitation.SNOW : Precipitation.RAIN;
    }

    /** Retain vanilla water freezing while replacing its biome-label-driven snow placement. */
    public static void freeze(WorldGenLevel level, BlockPos origin) {
        freeze(level, null, origin, null);
    }

    /** Only the unshifted, unmodified vanilla placement can be retried at the surface. */
    public static boolean defaultFreezePlacement(PlacedFeature placed) {
        return placed != null && placed.feature().value().feature() == Feature.FREEZE_TOP_LAYER
                && placed.placement().size() == 1 && placed.placement().getFirst() == BiomeFilter.biome();
    }

    private static boolean movingOrForeign(ChunkAccess chunk, BlockPos pos) {
        var state = chunk.getBlockState(pos);
        if (!state.is(Blocks.WATER) || !state.getFluidState().isSource()) return true;
        // A TD current is stored separately from the vanilla source block, even at a river mouth.
        var entry = SurfaceRiverCurrents.get(chunk, pos.getX() & 15, pos.getZ() & 15);
        return entry != null && pos.getY() > entry.bedY() && pos.getY() <= entry.waterY()
                && (entry.flowX() != 0 || entry.flowZ() != 0);
    }

    public static void freeze(WorldGenLevel level, ChunkGenerator generator, BlockPos origin) {
        freeze(level, generator, origin, null);
    }

    private static void freeze(WorldGenLevel level, ChunkGenerator generator, BlockPos origin, RestoredSurface cover) {
        int x0 = origin.getX(), z0 = origin.getZ();
        boolean checkFlow = cover != null || generator != null && NaturalEcology.habitatRevision(generator) >= 1
                && level instanceof WorldGenRegion region && region.getLevel().dimension() == Level.OVERWORLD
                && origin.getY() == region.getMinBuildHeight()
                && x0 == region.getCenter().getMinBlockX() && z0 == region.getCenter().getMinBlockZ();
        ChunkAccess owner = null;
        Boolean restored = cover == null ? null : Boolean.TRUE;
        // Generation may arrive through partial sampling or after cache eviction. Warm the same
        // reference tile used by the following floor/crown pass before cache-only weather checks.
        // Runtime weather never enters this generation-only feature pass.
        int referenceSize = TerrainDiffusionConfig.tileSize();
        int warmedX = Integer.MIN_VALUE, warmedZ = Integer.MIN_VALUE;
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int x = x0 + dx, z = z0 + dz;
            int referenceX = Math.floorDiv(x, referenceSize), referenceZ = Math.floorDiv(z, referenceSize);
            if (referenceX != warmedX || referenceZ != warmedZ) {
                NaturalEcology.surfaceSample(level.getLevel().getChunkSource().getGenerator(), x, z);
                warmedX = referenceX; warmedZ = referenceZ;
            }
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            below.set(x, y - 1, z);
            // Vanilla evaluates both freeze and snow against the biome at the upper position.
            boolean freeze = level.getBiome(below.above()).value().shouldFreeze(level, below, false);
            boolean protectedWater = false;
            if (freeze && checkFlow) {
                if (owner == null) owner = level.getChunk(origin);
                if (movingOrForeign(owner, below)) {
                    // A copied origin cannot record cover. Retain the prior current safeguard in that case.
                    if (restored == null) {
                        var snow = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE)
                                .get(MiscOverworldPlacements.FREEZE_TOP_LAYER);
                        restored = defaultFreezePlacement(snow)
                                && !generator.getBiomeGenerationSettings(level.getBiome(origin)).hasFeature(snow);
                    }
                    protectedWater = restored;
                }
            }
            boolean placed = freeze && !protectedWater && level.setBlock(below, Blocks.ICE.defaultBlockState(), 2);
            if (placed && cover != null) cover.froze(below);
            if (HabitatTrace.watches(x, z)) HabitatTrace.record(x, y - 1, z, "snow.freeze",
                    "eligible=" + freeze + " protected=" + protectedWater
                    + " placed=" + placed + " result=" + level.getBlockState(below));
        }
    }

    /** Skip every leaf/snow/plant layer, not just snow above the highest canopy. */
    public static BlockPos floor(WorldGenLevel level, int x, int z) {
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, top, z);
        int minimum = Math.max(level.getMinBuildHeight(), top - MAX_DEPTH);
        for (int y = top; y >= minimum; y--) {
            cursor.setY(y);
            BlockState state = level.getBlockState(cursor);
            if (!state.getFluidState().isEmpty()) return null;
            BlockState raw = raw(level, cursor, state);
            if (raw.is(BlockTags.LOGS)) return null;
            if (state.is(Blocks.SNOW) || raw.is(BlockTags.LEAVES) || raw.isAir() || raw.canBeReplaced()) continue;
            // Unsupported shapes are not a license to search through the terrain into a cave.
            return cursor.above().immutable();
        }
        return null;
    }

    /** Shared placement guards for the final pass and optional tree-crown snow producers. */
    public static boolean canPlace(WorldGenLevel level, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && !isSnow(state)
                && level.getBrightness(LightLayer.BLOCK, pos) < 10
                && Blocks.SNOW.defaultBlockState().canSurvive(level, pos);
    }

    public static boolean place(WorldGenLevel level, BlockPos pos) {
        return place(level, pos, 1, null);
    }

    private static boolean place(WorldGenLevel level, BlockPos pos, int layers, RestoredSurface cover) {
        if (!canPlace(level, pos)) return false;
        BlockState state = level.getBlockState(pos);
        boolean placed = false;
        if (state.isAir()) placed = level.setBlock(pos,
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers), 2);
        else if (CONVERT != null) {
            try { placed = (boolean) CONVERT.invoke(null, level, pos, state, layers, 2, true); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException("Snow compatibility failed", error); }
            if (HabitatTrace.watches(pos.getX(), pos.getZ())) HabitatTrace.record(pos.getX(), pos.getY(), pos.getZ(),
                    "snow.realMagic.convert", "from=" + state + " placed=" + placed);
        }
        // Without the optional plant-preserving adapter, leave existing plants intact.
        if (placed) {
            BlockPos below = pos.below();
            BlockState support = level.getBlockState(below);
            if (cover != null && state.isAir()) cover.covered(pos, support, layers);
            if (support.hasProperty(BlockStateProperties.SNOWY))
                level.setBlock(below, support.setValue(BlockStateProperties.SNOWY, true), 2);
        }
        return placed;
    }

    public static boolean isSnow(BlockState state) {
        return state.is(Blocks.SNOW) || RAW != null && RAW.getDeclaringClass().isInstance(state.getBlock());
    }

    public static BlockState raw(WorldGenLevel level, BlockPos pos, BlockState state) {
        if (RAW == null || !RAW.getDeclaringClass().isInstance(state.getBlock())) return state;
        try { return (BlockState) RAW.invoke(state.getBlock(), state, level, pos); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException("Snow floor lookup failed", error); }
    }

    private static Method optional(String type, String name, Class<?>... args) {
        try { return Class.forName(type).getMethod(name, args); }
        catch (ClassNotFoundException | NoSuchMethodException ignored) { return null; }
    }
}
