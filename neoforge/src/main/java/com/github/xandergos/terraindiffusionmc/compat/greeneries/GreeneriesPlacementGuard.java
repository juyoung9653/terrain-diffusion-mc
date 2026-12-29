package com.github.xandergos.terraindiffusionmc.compat.greeneries;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import com.github.xandergos.terraindiffusionmc.world.ecology.NativePlantHabitat;
import com.github.xandergos.terraindiffusionmc.world.ecology.PlantHabitat;
import com.github.xandergos.terraindiffusionmc.world.ecology.GreeneriesSoilPolicy;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Checks the individual patch attempt, which can be in another biome than the origin. */
public final class GreeneriesPlacementGuard {
    private static final TagKey<Block> GREENERIES_GRASS = optionalBlockTag("greeneries", "grass");
    private static final TagKey<Block> GREENERIES_FERN = optionalBlockTag("greeneries", "fern");
    private static final ResourceLocation TERRAIN_SLABS_SAND = id("terrain_slabs", "sand_slab");
    private static final ResourceLocation TERRAIN_SLABS_RED_SAND = id("terrain_slabs", "red_sand_slab");

    private GreeneriesPlacementGuard() {
    }

    public static boolean allowsPlacement(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (!allowsHabitat(level, pos, plant)) return false;
        if (!isGrassOrFern(plant)) return true;
        if (!isSandSurface(level.getBlockState(pos.below()))) return true;
        return !isEcologyBiome(level, pos);
    }

    public static boolean allowsHabitat(WorldGenLevel level, BlockPos pos, BlockState plant) {
        // ServerLevel also implements WorldGenLevel (bonemeal and gameplay feature calls).
        if (!(level instanceof WorldGenRegion)) return true;
        var biome = level.getBiome(pos).unwrapKey().orElse(null);
        if (biome == null || !biome.location().getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID)) return true;
        String path = biome.location().getPath();
        if (!path.startsWith("ecology/")) return true;
        var id = BuiltInRegistries.BLOCK.getKey(plant.getBlock());
        GroundcoverKind kind = groundcover(plant, id);
        boolean allowed = NativePlantHabitat.allows(path, id.getNamespace(), id.getPath())
                && (kind == null || PlantHabitat.allows(path, kind));
        if (allowed && kind == GroundcoverKind.GRASS) {
            float limit = NativePlantHabitat.grassLimit(path, id.getNamespace(), id.getPath());
            allowed = GreeneriesSoilPolicy.acceptsColumn(level.getSeed(), pos.getX(), pos.getZ(), limit);
        }
        if (allowed) return true;
        var source = TerrainDiffusionBiomeSources.find(level.getLevel().getChunkSource().getGenerator().getBiomeSource());
        return source == null || !source.naturalBiomes();
    }

    private static GroundcoverKind groundcover(BlockState plant, ResourceLocation id) {
        if (isFern(plant)) return plant.is(Blocks.LARGE_FERN) || id.getPath().startsWith("tall_")
                ? GroundcoverKind.TALL_FERN : GroundcoverKind.FERN;
        if (plant.is(Blocks.TALL_GRASS)) return GroundcoverKind.TALL_GRASS;
        if (plant.is(Blocks.SHORT_GRASS) || plant.is(GREENERIES_GRASS)) return GroundcoverKind.GRASS;
        if (plant.is(Blocks.BROWN_MUSHROOM) || plant.is(Blocks.RED_MUSHROOM)) return GroundcoverKind.MUSHROOM;
        if (plant.is(Blocks.SWEET_BERRY_BUSH)) return GroundcoverKind.BERRY_BUSH;
        if (plant.is(Blocks.DEAD_BUSH)) return GroundcoverKind.DEAD_BUSH;
        if (plant.is(Blocks.CACTUS)) return GroundcoverKind.CACTUS;
        if (plant.is(Blocks.BAMBOO)) return GroundcoverKind.BAMBOO;
        if (plant.is(Blocks.AZALEA) || plant.is(Blocks.FLOWERING_AZALEA)) return GroundcoverKind.AZALEA;
        // Wild crops are also tagged as flowers. Their own species policy takes precedence.
        if (plant.is(BlockTags.FLOWERS) && !id.getNamespace().equals("farmersdelight")
                && !id.getNamespace().equals("supplementaries")) return GroundcoverKind.FLOWER;
        return null;
    }

    public static boolean acceptsNativeAttempt(WorldGenLevel level, BlockPos pos, BlockState plant) {
        return !GreeneriesNativePatchScope.active() || acceptsSoil(level, pos, plant);
    }

    /** Explicit entry point for audited native writers that bypass SimpleBlockFeature. */
    public static boolean acceptsNaturalGrass(WorldGenLevel level, BlockPos pos, BlockState plant) {
        return allowsHabitat(level, pos, plant) && acceptsSoil(level, pos, plant);
    }

    private static boolean acceptsSoil(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (!GreeneriesSoilPolicy.nativeWorldgenPolicyEnabled() || !isGrassOrFern(plant)
                || !isEcologyBiome(level, pos)) return true;
        float chance = GreeneriesSoilPolicy.acceptance(level.getBlockState(pos.below()));
        var generator = level.getLevel().getChunkSource().getGenerator();
        int x = pos.getX(), z = pos.getZ();
        int waterLevel;
        float temperature;
        if (level instanceof WorldGenRegion && NaturalEcology.habitatRevision(generator) == 2) {
            // Use the existing water scan's centre, including on a completely dry bank.
            var water = NaturalEcology.plannedWaterLevels(generator);
            waterLevel = water.nearestLevel(x, z, 8);
            temperature = water.sampledTemperature(x, z);
            chance *= FeatureEcologyMath.coldGroundcoverAcceptance(temperature);
        } else {
            var climate = NaturalEcology.cachedSurfaceSample(generator, x, z);
            temperature = climate == null ? Float.NaN : climate.climate().temperature();
            if (climate != null) chance *= FeatureEcologyMath.coldGroundcoverAcceptance(temperature);
            waterLevel = NaturalEcology.nearestPlannedWetlandWaterLevel(generator, x, z, 8);
        }
        chance *= FeatureEcologyMath.plannedWetlandGroundcoverFactor(pos.getY() - 1, waterLevel);
        if (isAffectedWetlandOrRiparianBiome(level, pos)) {
            chance *= FeatureEcologyMath.nativeWetlandGroundcoverFactor(isFern(plant),
                    hasOverheadCanopy(level, pos), level.getSeed(), pos.getX(), pos.getZ());
        }
        boolean accepted = GreeneriesSoilPolicy.acceptsColumn(level.getSeed(), x, z, chance);
        if (HabitatTrace.enabled() && HabitatTrace.watches(x, z))
            HabitatTrace.record(x, pos.getY(), z, "plant.greeneries",
                    "temperature=" + (Float.isNaN(temperature) ? "missing" : temperature)
                    + " water=" + waterLevel + " chance=" + chance + " accepted=" + accepted);
        return accepted;
    }

    /** The only three ecology biomes to which the native Grass patch modifier is restored. */
    private static boolean isAffectedWetlandOrRiparianBiome(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey().map(key -> key.location()).map(location ->
                location.equals(id(TerrainDiffusionLifecycle.MOD_ID, "ecology/freshwater_swamp"))
                        || location.equals(id(TerrainDiffusionLifecycle.MOD_ID, "ecology/mangrove_swamp"))
                        || location.equals(id(TerrainDiffusionLifecycle.MOD_ID, "ecology/riparian_forest")))
                .orElse(false);
    }

    /**
     * The patch feature runs after this biome's EcoTrees feature.  A single
     * vertical probe detects real overhead foliage without heightmap ambiguity
     * or terrain-provider work; it reads at most seven blocks per admitted try.
     */
    private static boolean hasOverheadCanopy(WorldGenLevel level, BlockPos pos) {
        for (int dy = 2; dy <= 8; dy++) {
            BlockState state = level.getBlockState(pos.above(dy));
            if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) return true;
        }
        return false;
    }

    private static boolean isEcologyBiome(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey()
                .map(key -> key.location())
                .filter(location -> location.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID))
                .filter(location -> location.getPath().startsWith("ecology/"))
                .isPresent();
    }

    private static boolean isSandSurface(BlockState support) {
        return support.is(BlockTags.SAND) || support.is(Blocks.SAND) || support.is(Blocks.RED_SAND)
                || BuiltInRegistries.BLOCK.getKey(support.getBlock()).equals(TERRAIN_SLABS_SAND)
                || BuiltInRegistries.BLOCK.getKey(support.getBlock()).equals(TERRAIN_SLABS_RED_SAND);
    }

    private static boolean isGrassOrFern(BlockState plant) {
        return plant.is(Blocks.SHORT_GRASS) || plant.is(Blocks.TALL_GRASS)
                || plant.is(Blocks.FERN) || plant.is(Blocks.LARGE_FERN)
                || plant.is(GREENERIES_GRASS) || plant.is(GREENERIES_FERN);
    }

    private static boolean isFern(BlockState plant) {
        return plant.is(Blocks.FERN) || plant.is(Blocks.LARGE_FERN) || plant.is(GREENERIES_FERN);
    }

    private static TagKey<Block> optionalBlockTag(String namespace, String path) {
        return TagKey.create(Registries.BLOCK, id(namespace, path));
    }

    private static ResourceLocation id(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }
}
