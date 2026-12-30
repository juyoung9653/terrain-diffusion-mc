package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/** Owner-only material changes during generation. Never writes water, air or a neighbour chunk. */
public final class RegionalBedMaterial {
    private RegionalBedMaterial() {}

    public static void finish(WorldGenLevel level, ChunkAccess chunk, long seed, int scale) {
        var origin = chunk.getPos();
        var pos = new BlockPos.MutableBlockPos();
        int sea = level.getSeaLevel();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            var current = SurfaceRiverCurrents.get(chunk, x, z);
            if (current != null) {
                pos.set(origin.getBlockX(x), current.bedY(), origin.getBlockZ(z));
                river(chunk, pos, current, seed, scale);
            } else {
                int y = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                if (y < chunk.getMinBuildHeight() || y >= sea) continue;
                pos.set(origin.getBlockX(x), y, origin.getBlockZ(z));
                coast(level, chunk, pos);
            }
        }
    }

    private static void river(ChunkAccess chunk, BlockPos bed, SurfaceRiverCurrents.Entry current,
                              long seed, int scale) {
        BlockState floor = chunk.getBlockState(bed);
        BlockPos above = bed.above();
        BlockState bottom = chunk.getBlockState(above);
        if (!bottom.getFluidState().is(FluidTags.WATER)
                || !chunk.getFluidState(bed.atY(current.waterY())).is(FluidTags.WATER)) return;
        boolean grass = floor.is(Blocks.GRASS_BLOCK);
        boolean grassSlab = "grass_slab".equals(submergedSlab(bottom));
        if (!grass && !grassSlab) return;
        double speed = Math.hypot(current.flowX(), current.flowZ());
        int x = bed.getX(), z = bed.getZ();
        if (grass) {
            var below = bed.below();
            var material = BedSediment.river(seed, x, z, scale, speed, supported(chunk, below));
            var block = switch (material) {
                case CLAY -> Blocks.CLAY;
                case SAND -> Blocks.SAND;
                case GRAVEL -> Blocks.GRAVEL;
            };
            chunk.setBlockState(bed, block.defaultBlockState(), false);
        }
        if (grassSlab) {
            boolean stable = supported(chunk, bed);
            replaceSlab(chunk, above, bottom, BedSediment.river(seed, x, z, scale, speed, stable), stable);
        }
    }

    private static boolean supported(ChunkAccess chunk, BlockPos pos) {
        var support = chunk.getBlockState(pos);
        return support.getFluidState().isEmpty() && support.isFaceSturdy(chunk, pos, Direction.UP);
    }

    private static void coast(WorldGenLevel level, ChunkAccess chunk, BlockPos pos) {
        BlockState state = chunk.getBlockState(pos);
        String path = submergedSlab(state);
        BedSediment current;
        if ("sand_slab".equals(path)) current = BedSediment.SAND;
        else if ("gravel_slab".equals(path)) current = BedSediment.GRAVEL;
        else return;
        var biome = level.getBiome(pos);
        if (!biome.is(BiomeTags.IS_OCEAN) && !biome.is(BiomeTags.IS_BEACH)) return;
        if (mineral(chunk.getBlockState(pos.below())) == null) return;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            var high = mineral(level.getBlockState(pos.relative(side)));
            if (high == null || high == current) continue;
            var low = pos.relative(side.getOpposite());
            if (!level.getFluidState(low).is(FluidTags.WATER)) continue;
            var match = BedSediment.acrossStep(current, high, mineral(level.getBlockState(low.below())));
            if (match != null) {
                replaceSlab(chunk, pos, state, match, true);
                return;
            }
        }
    }

    private static BedSediment mineral(BlockState state) {
        if (state.is(Blocks.GRAVEL)) return BedSediment.GRAVEL;
        if (state.is(Blocks.SAND)) return BedSediment.SAND;
        return null;
    }

    private static String submergedSlab(BlockState state) {
        if (!(state.getBlock() instanceof SlabBlock) || !TerrainSlabSurface.generated(state)
                || !state.getFluidState().is(FluidTags.WATER)
                || state.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.BOTTOM
                || state.getOptionalValue(BlockStateProperties.SNOWY).orElse(false)) return null;
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("terrain_slabs") ? id.getPath() : null;
    }

    private static void replaceSlab(ChunkAccess chunk, BlockPos pos, BlockState state,
                                    BedSediment material, boolean supported) {
        var changed = TerrainSlabSurface.withMaterial(state, material.slab, supported);
        if (changed != state && changed.getFluidState() == state.getFluidState())
            chunk.setBlockState(pos, changed, false);
    }
}
