package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.compat.snow.NaturalSnowCover;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/** Patchy residual snow on the dry side of a snow-bearing mountain biome. */
public final class GroveSnowDriftFeature extends Feature<NoneFeatureConfiguration> {
    private static final int[][] DIRECTIONS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}
    };

    public GroveSnowDriftFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        var source = TerrainDiffusionBiomeSources.find(context.chunkGenerator().getBiomeSource());
        if (source == null || !source.usesDryGrove()) return false;
        WorldGenLevel level = context.level();
        BlockPos origin = context.origin();
        long seed = level.getSeed();
        boolean placed = false;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!level.getBiome(surface(level, x, z)).is(TerrainDiffusionBiomeSource.DRY_GROVE)) continue;
                BlockPos floor = NaturalSnowCover.floor(level, x, z);
                if (floor == null || !level.getBiome(floor).is(TerrainDiffusionBiomeSource.DRY_GROVE)) continue;
                int reach = FeatureEcologyMath.dryGroveSnowReach(seed, x, z);
                int ledgeReach = FeatureEcologyMath.dryGroveLedgeReach(seed, x, floor.getY() - 1, z);
                if ((reach > 0 && nearSnowClimate(level, x, z, reach))
                        || (ledgeReach > reach && nearSnowClimate(level, x, z, ledgeReach))) {
                    placed |= NaturalSnowCover.place(level, floor);
                }
            }
        }
        return placed;
    }

    private static BlockPos surface(WorldGenLevel level, int x, int z) {
        return new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }

    private static boolean nearSnowClimate(WorldGenLevel level, int x, int z, int reach) {
        // Biome climate is independent of when neighbouring chunks receive their snow.
        int diagonal = Math.max(1, Math.round(reach * .7071F));
        for (int[] direction : DIRECTIONS) {
            int distance = direction[0] != 0 && direction[1] != 0 ? diagonal : reach;
            BlockPos sample = surface(level, x + distance * direction[0], z + distance * direction[1]);
            if (level.getBiome(sample).value().getPrecipitationAt(sample) == Biome.Precipitation.SNOW) return true;
        }
        return false;
    }
}
