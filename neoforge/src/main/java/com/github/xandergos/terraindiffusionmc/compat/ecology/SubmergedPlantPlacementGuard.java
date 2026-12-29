package com.github.xandergos.terraindiffusionmc.compat.ecology;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.ecology.SubmergedPlantPolicy;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.features.AquaticFeatures;
import net.minecraft.data.worldgen.placement.AquaticPlacements;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;

/** Worldgen aquatic gate: local fluid depth and the existing immutable shoreline field. */
public final class SubmergedPlantPlacementGuard {
    private static final TagKey<Biome> SWAMPS = biomeTag("is_swamp");
    private static final TagKey<Biome> BEACHES = biomeTag("is_beach");
    private static final TagKey<Biome> STONY_SHORES = biomeTag("is_stony_shores");
    private static final int MAX_DEPTH_READ = 32;
    private static final LongAdder NON_NATURAL_TERRAIN = new LongAdder();
    private static final LongAdder ALLOWED = new LongAdder();
    private static final LongAdder REJECTED = new LongAdder();
    private static final LongAdder DRY = new LongAdder();

    private SubmergedPlantPlacementGuard() { }

    public static boolean allowsPlacement(WorldGenLevel level, BlockPos pos) {
        return allowsPlacement(level, pos, false);
    }

    public static boolean allowsPlacement(WorldGenLevel level, BlockPos pos, boolean tall) {
        return allows(level, pos, tall, false);
    }

    /** Vanilla's carving-mask seagrass uses SimpleBlockFeature, bypassing SeagrassFeature.
     * Match the registered config by identity so mod patches and gameplay stay independent. */
    public static boolean allowsSimpleSeagrass(FeaturePlaceContext<SimpleBlockConfiguration> context) {
        if (!(context.level() instanceof WorldGenRegion region)) return true;
        var source = TerrainDiffusionBiomeSources.find(context.chunkGenerator().getBiomeSource());
        if (source == null || !source.independentBiomes() || source.naturalTerrainProfile() != 6
                || !source.ecologyShowcase().isEmpty()) return true;
        var vanilla = region.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE)
                .getHolder(AquaticFeatures.SEAGRASS_SIMPLE);
        return vanilla.isEmpty() || vanilla.get().value().config() != context.config()
                || allowsPlacement(region, context.origin());
    }

    public static boolean allowsSeaPickle(WorldGenLevel level, BlockPos pos) {
        return allows(level, pos, false, true);
    }

    /** Streams 3 selects its own aquatic plants in rivers and oceans. Only trim its shallow marine beds. */
    public static boolean allowsStreamsCoastalSeagrass(WorldGenLevel level, BlockPos pos) {
        var generator = level.getLevel().getChunkSource().getGenerator();
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        if (source == null || !source.naturalBiomes() || !source.ecologyShowcase().isEmpty()) return true;
        if (!level.hasChunkAt(pos) || pos.getY() <= level.getMinBuildHeight()) return false;
        var biome = level.getBiome(pos);
        if (!isMarine(biome) || isFreshwater(biome)) return true;
        int depth = waterDepth(level, pos, SubmergedPlantPolicy.COASTAL_SEAGRASS_DEPTH_LIMIT);
        if (depth >= SubmergedPlantPolicy.COASTAL_SEAGRASS_DEPTH_LIMIT) return true;
        boolean sandy = level.getBlockState(pos.below()).is(BlockTags.SAND);
        return SubmergedPlantPolicy.retainsStreamsCoastalSeagrass(depth, sandy,
                sandy ? marineExposure(generator, pos) : 0,
                level.getSeed(), pos.getX(), pos.getZ());
    }

    /** Reject a coral feature write when its target leaves a warm ocean. */
    public static boolean allowsCoral(WorldGenLevel level, BlockPos pos) {
        return allowsCoral(level, pos, false);
    }

    private static boolean allowsCoral(WorldGenLevel level, BlockPos pos, boolean anchor) {
        TerrainDiffusionBiomeSource source = TerrainDiffusionBiomeSources.find(
                level.getLevel().getChunkSource().getGenerator().getBiomeSource());
        if (source == null || !source.naturalBiomes()) {
            NON_NATURAL_TERRAIN.increment();
            return !anchor || legacyAnchor(level, pos);
        }
        if (!level.hasChunkAt(pos) || pos.getY() <= level.getMinBuildHeight()) {
            REJECTED.increment();
            return false;
        }
        var biome = level.getBiome(pos);
        boolean warmOcean = warmOceanHabitat(biome);
        boolean marineSurface;
        if (!source.ecologyShowcase().isEmpty()) {
            // Showcase sources intentionally do not expose native terrain fields.
            marineSurface = true;
        } else {
            var generator = level.getLevel().getChunkSource().getGenerator();
            NaturalEcology.SurfaceSample surface = NaturalEcology.surfaceSample(generator,
                    pos.getX(), pos.getZ());
            marineSurface = surface != null && surface.climate().biomeId() == 0
                    && surface.elevation() < 0;
        }
        boolean water = level.getFluidState(pos).is(FluidTags.WATER);
        boolean room = water && coralHeadroom(level, pos);
        boolean allowed = SubmergedPlantPolicy.allowsCoral(true, room, warmOcean, marineSurface);
        if (allowed) ALLOWED.increment(); else REJECTED.increment();
        // Only this successful natural-terrain path proves that cells 0, 1 and 2 hold water.
        boolean result = allowed && (!anchor || (source.habitatRevision() >= 1
                ? level.getFluidState(pos.above(3)).is(FluidTags.WATER) : legacyAnchor(level, pos)));
        if (HabitatTrace.watches(pos.getX() & ~15, pos.getZ() & ~15))
            HabitatTrace.record(pos.getX(), pos.getY(), pos.getZ(), anchor ? "plant.coralAnchor" : "plant.coralCell",
                    "warm=" + warmOcean + " marine=" + marineSurface + " water=" + water
                            + " room=" + room + " allowed=" + result);
        return result;
    }

    /**
     * Coral starts only where its original water column is deep enough for a
     * colony.  Checking the feature origin avoids turning one-block shelves
     * into waterline reefs while leaving deep-warm reefs eligible.
     */
    public static boolean allowsCoralAnchor(WorldGenLevel level, BlockPos pos) {
        return allowsCoral(level, pos, true);
    }

    private static boolean legacyAnchor(WorldGenLevel level, BlockPos pos) {
        int depth = 0;
        BlockPos.MutableBlockPos scan = pos.mutable();
        while (depth < MAX_DEPTH_READ && scan.getY() >= level.getMinBuildHeight()
                && level.getFluidState(scan).is(FluidTags.WATER)) {
            depth++;
            scan.move(0, 1, 0);
        }
        return depth >= 4;
    }

    /** Keep the crown below the visible waterline even when a feature branches upward. */
    private static boolean coralHeadroom(WorldGenLevel level, BlockPos pos) {
        BlockPos.MutableBlockPos scan = pos.mutable().move(0, 1, 0);
        for (int remaining = 0; remaining < 2; remaining++) {
            if (!level.getFluidState(scan).is(FluidTags.WATER)) return false;
            scan.move(0, 1, 0);
        }
        return true;
    }

    /**
     * Mushroom coral produces the repeated open-box silhouette.  Keep it as
     * one variant of a reef, but deterministically thin whole colonies instead
     * of punching holes through their individual blocks.
     */
    public static boolean allowsCoralMushroom(WorldGenLevel level, BlockPos pos) {
        TerrainDiffusionBiomeSource source = TerrainDiffusionBiomeSources.find(
                level.getLevel().getChunkSource().getGenerator().getBiomeSource());
        if (source == null || !source.naturalBiomes()) return true;
        if (!allowsCoralAnchor(level, pos)) return false;
        long mixed = level.getSeed() ^ 0x4D555348524F4F4DL
                ^ (long) pos.getX() * 0x9E3779B97F4A7C15L
                ^ (long) pos.getZ() * 0xC2B2AE3D27D4EB4FL;
        mixed = (mixed ^ (mixed >>> 30)) * 0xBF58476D1CE4E5B9L;
        mixed = (mixed ^ (mixed >>> 27)) * 0x94D049BB133111EBL;
        return ((mixed ^ (mixed >>> 31)) & 1L) == 0L;
    }

    private static boolean allows(WorldGenLevel level, BlockPos pos, boolean tall, boolean pickle) {
        TerrainDiffusionBiomeSource source = TerrainDiffusionBiomeSources.find(
                level.getLevel().getChunkSource().getGenerator().getBiomeSource());
        if (source == null || !source.naturalBiomes()) {
            NON_NATURAL_TERRAIN.increment();
            return true;
        }
        if (!level.hasChunkAt(pos) || pos.getY() <= level.getMinBuildHeight()) {
            REJECTED.increment();
            return false;
        }
        boolean submerged = level.getBlockState(pos).is(Blocks.WATER);
        if (!submerged) {
            DRY.increment();
            return false;
        }

        int depth = waterDepth(level, pos, MAX_DEPTH_READ);
        var floor = level.getBlockState(pos.below());
        boolean sediment = floor.is(BlockTags.SAND) || floor.is(BlockTags.DIRT)
                || floor.is(Blocks.GRAVEL) || floor.is(Blocks.CLAY) || floor.is(Blocks.MUD);
        var biome = level.getBiome(pos);
        boolean freshwater = isFreshwater(biome);
        boolean marine = isMarine(biome);
        boolean sandy = floor.is(BlockTags.SAND);
        // This is a finite-neighbourhood shelter proxy, not a wave simulation. It is
        // retained from terrain inference, so decoration order and loaded neighbours
        // cannot change it. Freshwater never uses marine exposure or global sea level.
        double exposure = marine && !freshwater
                ? marineExposure(level.getLevel().getChunkSource().getGenerator(), pos) : 0;
        boolean allowed = pickle
                ? SubmergedPlantPolicy.allowsSeaPickle(true, submerged, marine, freshwater,
                        biome.is(Biomes.WARM_OCEAN) || biome.value().getBaseTemperature() >= .8F,
                        floor.is(BlockTags.CORAL_BLOCKS), sandy, depth, exposure,
                        level.getSeed(), pos.getX(), pos.getZ())
                : SubmergedPlantPolicy.allows(true, submerged, marine, freshwater,
                        sediment, depth, sandy, exposure, tall, level.getSeed(), pos.getX(), pos.getZ());
        if (allowed) ALLOWED.increment(); else REJECTED.increment();
        return allowed;
    }

    private static boolean isFreshwater(Holder<Biome> biome) {
        return biome.is(BiomeTags.IS_RIVER) || biome.is(SWAMPS)
                || biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP);
    }

    private static boolean isMarine(Holder<Biome> biome) {
        return biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH)
                || biome.is(BEACHES) || biome.is(STONY_SHORES) || biome.is(Biomes.STONY_SHORE);
    }

    private static int waterDepth(WorldGenLevel level, BlockPos pos, int limit) {
        int depth = 0;
        BlockPos.MutableBlockPos scan = pos.mutable();
        while (depth < limit && scan.getY() < level.getMaxBuildHeight()
                && level.getFluidState(scan).is(FluidTags.WATER)) {
            depth++;
            scan.move(0, 1, 0);
        }
        return depth;
    }

    private static double marineExposure(ChunkGenerator generator, BlockPos pos) {
        float open = NaturalEcology.sampleOpenWaterFraction(generator, pos.getX(), pos.getZ());
        double t = Math.max(0, Math.min(1, (open - .25) / .30));
        return t * t * (3 - 2 * t);
    }

    public static Counts counts() {
        return new Counts(NON_NATURAL_TERRAIN.sum(), ALLOWED.sum(), REJECTED.sum(), DRY.sum());
    }

    public record Counts(long nonNaturalTerrain, long allowed, long rejected, long dry) { }

    /**
     * Terralith's deep_warm_ocean has base temperature 0.5, but retains the
     * vanilla warm-ocean vegetation feature. Use that effective generation
     * contract instead of a temperature threshold.
     */
    private static boolean warmOceanHabitat(net.minecraft.core.Holder<Biome> biome) {
        boolean vegetation = biome.value().getGenerationSettings().features().stream()
                .flatMap(step -> step.stream())
                .anyMatch(feature -> feature.is(AquaticPlacements.WARM_OCEAN_VEGETATION));
        return SubmergedPlantPolicy.isWarmOceanHabitat(biome.is(Biomes.WARM_OCEAN), vegetation);
    }

    private static TagKey<Biome> biomeTag(String path) {
        return TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("c", path));
    }
}
