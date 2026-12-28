package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.material.Fluids;


/**
 * The shared pass after trees. Greeneries replaces ordinary groundcover, so
 * localized plant colonies and wetland margins share this surface lookup.
 */
public final class EcoWetlandGroundcoverFeature extends Feature<NoneFeatureConfiguration> {
    private static final long REED_SALT = 0x5745545F52454544L;
    private static final long LILY_SALT = 0x5745545F4C494C59L;
    private static final WetlandEcology.Weights RIVER_MARGIN = new WetlandEcology.Weights(0, 0, 0, .55f);

    public EcoWetlandGroundcoverFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        WorldGenLevel level = context.level();
        int scale = Realism.enabled(context.chunkGenerator()) ? WorldScaleManager.getCurrentScale() : 0;
        var source = scale > 0 ? TerrainDiffusionBiomeSources.find(context.chunkGenerator().getBiomeSource()) : null;
        int standScale = source != null && source.independentBiomes() ? scale : 0;
        boolean layered = standScale > 0 && source.naturalTerrainProfile() >= 4 && source.ecologyShowcase().isEmpty();
        boolean mixed = layered && source.naturalTerrainProfile() == 6;
        int startX = Math.floorDiv(context.origin().getX(), 16) * 16;
        int startZ = Math.floorDiv(context.origin().getZ(), 16) * 16;
        CoastalContext coastalSamples = new CoastalContext(context.chunkGenerator());
        var water = NaturalEcology.plannedWaterLevels(context.chunkGenerator());
        var structures = EcoSurfaceFeature.structurePieces(level, level.getChunk(startX >> 4, startZ >> 4),
                startX >> 4, startZ >> 4);
        boolean changed = false;
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int x = startX + localX;
                int z = startZ + localZ;
                BlockPos bank = new BlockPos(x,
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                var surface = layered ? NaturalEcology.habitatSample(context.chunkGenerator(), x, z, standScale)
                        : NaturalEcology.surfaceSample(context.chunkGenerator(), x, z);
                if (surface == null || surface.terrainBiomeId() != 0 || surface.climate().biomeId() == 0) continue;
                String biome = EcoGroundcoverFeature.ecologyPath(level, bank);
                // Retain the existing bank plants on the Streams river overlay,
                // without carrying terrestrial colonies into that biome.
                if (biome == null && !level.getBiome(bank).is(BiomeTags.IS_RIVER)) continue;
                if (EcoSurfaceFeature.intersectsStructureEnvelope(structures, bank)
                        || EcoSurfaceFeature.intersectsStructureEnvelope(structures, bank.below())
                        || EcoSurfaceFeature.intersectsStructureEnvelope(structures, bank.above())) continue;
                EcologyClassifier.Sample sample = surface.climate();
                WetlandEcology.Weights wetland = WetlandEcology.weights(sample);
                if (mixed && biome != null && CanopyPolicy.wetlandTrees(biome)
                        && EcoTreesFeature.placeInWater(context, bank, surface, wetland, standScale, structures)) {
                    changed = true;
                    continue;
                }
                // A carved channel can cross a dry climate tile. Only its recorded water
                // may supply the missing riparian habitat, never an arbitrary dry column.
                // RIVER_MARGIN's maximum reed/lily probabilities are both below .15.
                boolean riverOnly = wetland.total() == 0;
                if ((biome == null || !PlantHabitat.isExtreme(biome)) && (!riverOnly || layered
                        && sample.temperature() > -3 && sample.moisture() > .4f
                        && (FeatureEcologyMath.coordinateChance(level.getSeed(), x, z, REED_SALT, .15f)
                        || FeatureEcologyMath.coordinateChance(level.getSeed(), x, z, LILY_SALT, .15f)))) {
                    float patch = Understory.patch(level.getSeed() ^ REED_SALT, x, z);
                    var habitat = riverOnly ? RIVER_MARGIN : wetland;
                    changed |= placeLilyPad(level, x, z, sample, habitat, coastalSamples, patch, layered, riverOnly);
                    changed |= placeReed(level, bank, sample, habitat, patch, layered, riverOnly);
                }
                if (scale > 0 && biome != null && PlantHabitat.allows(biome, FeatureEcologyMath.GroundcoverKind.MOSS)
                        && wetland.total() < .25f && level.getFluidState(bank).isEmpty())
                    changed |= ForestLayers.decorate(level, bank, surface, scale, layered && wetland.total() < .05f,
                            mixed, structures);
                if (biome != null && freeDryAir(level, bank))
                    changed |= placeColony(level, bank, biome, surface, wetland, water, standScale, layered, mixed);
            }
        }
        return changed;
    }

    private static boolean placeColony(WorldGenLevel level, BlockPos pos, String biome, NaturalEcology.SurfaceSample surface,
                                       WetlandEcology.Weights wetland, NaturalEcology.PlannedWaterLevels water,
                                       int standScale, boolean layered, boolean mixed) {
        int x = pos.getX(), z = pos.getZ();
        var kind = Understory.colony(surface.climate(), wetland, surface.elevation(), level.getSeed(), x, z,
                standScale > 0);
        if (!PlantHabitat.allows(biome, kind)) return false;
        if (standScale > 0 && wetland.total() < .05f && !PlantHabitat.isExtreme(biome)) {
            var stand = StandClimate.at(surface.climate(), surface.elevation(), surface.hillslope(),
                    level.getSeed(), x, z, standScale);
            if (stand != null) {
                float draw = (FeatureEcologyMath.decorationSeed(level.getSeed(), x, z, 0x464C4F4F52L) >>> 40) * 0x1.0p-24f;
                var replacement = stand.understory(kind, draw);
                if (PlantHabitat.allows(biome, replacement)) kind = replacement;
            }
            if (layered && surface.climate().wetness() < .17f && surface.climate().marineInfluence() < .12f) {
                kind = ForestLayers.colony(level, pos, biome, surface, standScale, kind, mixed);
                if (kind == FeatureEcologyMath.GroundcoverKind.NONE) return false;
            }
        }
        if (water != null && FeatureEcologyMath.plannedWetlandGroundcoverFactor(
                pos.getY() - 1, water.nearestLevel(x, z, 8)) == 0) return false;
        boolean grassOrFern = switch (kind) {
            case TALL_GRASS, FERN, TALL_FERN -> true;
            default -> false;
        };
        if (grassOrFern && GreeneriesSoilPolicy.nativeWorldgenPolicyEnabled()) {
            float chance = GreeneriesSoilPolicy.acceptance(level.getBlockState(pos.below()))
                    * FeatureEcologyMath.coldGroundcoverAcceptance(surface.climate().temperature());
            if (!GreeneriesSoilPolicy.acceptsColumn(level.getSeed(), x, z, chance)) return false;
        }
        return EcoGroundcoverFeature.placeGroundcover(level, pos, kind, RandomSource.create(
                FeatureEcologyMath.decorationSeed(level.getSeed(), x, z, 0x5354414E44L)));
    }

    private static boolean placeReed(WorldGenLevel level, BlockPos pos,
                                     EcologyClassifier.Sample sample,
                                     WetlandEcology.Weights wetland, float patch, boolean layered, boolean riverOnly) {
        float chance = Understory.bankChance(wetland, sample.temperature(), sample.slope(), patch, false);
        if (!FeatureEcologyMath.coordinateChance(level.getSeed(), pos.getX(), pos.getZ(), REED_SALT, chance))
            return false;
        BlockState reed = Blocks.SUGAR_CANE.defaultBlockState();
        BlockPos below = pos.below();
        if (!freeDryAir(level, pos) || !level.getFluidState(below).isEmpty()
                || !reed.canSurvive(level, pos)) return false;
        if (layered) {
            float shelter = 0;
            for (Direction direction : Direction.Plane.HORIZONTAL)
                shelter = Math.max(shelter, waterSuitability(level, below.relative(direction), false, riverOnly));
            if (!FeatureEcologyMath.coordinateChance(level.getSeed(), pos.getX(), pos.getZ(),
                    REED_SALT, chance * shelter)) return false;
        }
        if (!level.setBlock(pos, reed, 2)) return false;
        BlockPos upper = pos.above();
        if (patch > .50F && freeDryAir(level, upper) && reed.canSurvive(level, upper))
            level.setBlock(upper, reed, 2);
        return true;
    }

    private static boolean placeLilyPad(WorldGenLevel level, int x, int z,
                                        EcologyClassifier.Sample sample,
                                        WetlandEcology.Weights wetland,
                                        CoastalContext coastalSamples, float patch, boolean layered, boolean riverOnly) {
        float chance = Understory.bankChance(wetland, sample.temperature(), sample.slope(), patch, true);
        if (wetland.mangrove() > .02F)
            chance *= coastalSamples.sample(x, z, level.getSeed()).affinity(waterDepth(level, x, z));
        if (!FeatureEcologyMath.coordinateChance(level.getSeed(), x, z, LILY_SALT, chance)) return false;
        int waterY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        BlockPos water = new BlockPos(x, waterY, z);
        BlockPos lilyPos = water.above();
        if (level.isOutsideBuildHeight(lilyPos) || !freeDryAir(level, lilyPos)) return false;
        var fluid = level.getFluidState(water);
        if (!fluid.is(Fluids.WATER) || !fluid.isSource() || !shallowStillWater(level, water)) return false;
        if (layered && !FeatureEcologyMath.coordinateChance(level.getSeed(), x, z, LILY_SALT,
                chance * waterSuitability(level, water, true, riverOnly))) return false;
        BlockState lily = Blocks.LILY_PAD.defaultBlockState();
        return lily.canSurvive(level, lilyPos) && level.setBlock(lilyPos, lily, 2);
    }

    /** Read only the carver's existing current and the remaining water after surface decoration. */
    private static float waterSuitability(WorldGenLevel level, BlockPos water, boolean floating, boolean riverOnly) {
        if (!level.getBlockState(water).is(Blocks.WATER)) return 0;
        var entry = SurfaceRiverCurrents.get(level.getChunk(water), water.getX() & 15, water.getZ() & 15);
        boolean river = entry != null && entry.waterY() == water.getY()
                && level.getBlockState(water.atY(entry.bedY())).isSolid();
        if (riverOnly && !river) return 0;
        double speed = river ? Math.hypot(entry.flowX(), entry.flowZ())
                : level.getFluidState(water).isSource() ? 0 : .65;
        int depth = 1;
        while (depth < 4 && level.getFluidState(water.below(depth)).is(Fluids.WATER)) depth++;
        return ForestFloor.bankFactor(depth, speed, floating);
    }

    private static boolean shallowStillWater(WorldGenLevel level, BlockPos water) {
        BlockPos below = water.below();
        var lower = level.getFluidState(below);
        if (!lower.is(Fluids.WATER)) return true;
        return lower.isSource() && !level.getFluidState(below.below()).is(Fluids.WATER);
    }

    private static int waterDepth(WorldGenLevel level, int x, int z) {
        int waterY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        int depth = 0;
        while (depth < 4 && level.getFluidState(new BlockPos(x, waterY - depth, z)).is(Fluids.WATER)) depth++;
        return depth;
    }


    private static boolean freeDryAir(WorldGenLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.getBlockState(pos).isAir()
                && level.getFluidState(pos).isEmpty();
    }
}
