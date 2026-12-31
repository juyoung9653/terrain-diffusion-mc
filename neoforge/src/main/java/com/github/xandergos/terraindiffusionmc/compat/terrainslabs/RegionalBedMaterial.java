package com.github.xandergos.terraindiffusionmc.compat.terrainslabs;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.world.river.OrogenyRiverWaterPlacer;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LevelReader;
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

    public static void finish(WorldGenLevel level, ChunkAccess chunk) {
        var origin = chunk.getPos();
        var protectedWater = OrogenyRiverWaterPlacer.activeTile(level, origin.getMinBlockX(), origin.getMinBlockZ());
        var pos = new BlockPos.MutableBlockPos();
        int sea = level.getSeaLevel();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int wx = origin.getBlockX(x), wz = origin.getBlockZ(z);
            if (protectedWater != null && protectedWater.hasWater(wx, wz))
                finishRiverFloor(chunk, protectedWater, pos.set(wx, 0, wz));
            int y = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
            if (y < chunk.getMinBuildHeight() || y >= sea) continue;
            pos.set(wx, y, wz);
            if (!OrogenyRiverWaterPlacer.inChannel(protectedWater, pos)) coast(level, chunk, pos);
        }
    }

    // Decoration may expose turf again or create a grass step. Follow only continuous
    // river water down to its first floor. A dry ford or an intervening cave stops the scan.
    private static void finishRiverFloor(ChunkAccess chunk, OrogenyWaterTile tile, BlockPos.MutableBlockPos pos) {
        int r = pos.getZ() - tile.minZ, c = pos.getX() - tile.minX;
        int top = tile.waterY[r][c];
        if (tile.isLake[r][c] || top >= chunk.getMaxBuildHeight()) return;
        for (int y = top; y >= chunk.getMinBuildHeight() && OrogenyRiverWaterPlacer.inChannel(tile, pos.setY(y)); y--) {
            var state = chunk.getBlockState(pos);
            if (!state.getFluidState().is(FluidTags.WATER)) {
                if (y < top && state.is(Blocks.GRASS_BLOCK))
                    chunk.setBlockState(pos, Blocks.DIRT.defaultBlockState(), false);
                break;
            }
            if ("grass_slab".equals(submergedSlab(state))) replaceSlab(chunk, pos, state, "dirt_slab");
        }
    }

    /** A waterlogged surface slab has air above it, so the ordinary spread check misses the water. */
    public static boolean blocksGrassSpread(BlockState proposed, LevelReader view, BlockPos pos) {
        if (!(view instanceof ServerLevel level) || !WorldOrogenyRiverState.enabled(level)
                || !"grass_slab".equals(submergedSlab(proposed))) return false;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return false;
        var current = SurfaceRiverCurrents.get(chunk, pos.getX() & 15, pos.getZ() & 15);
        return current != null && current.waterY() == pos.getY() && current.bedY() + 1 == pos.getY()
                && "dirt_slab".equals(submergedSlab(chunk.getBlockState(pos)));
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
                replaceSlab(chunk, pos, state, match.slab);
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
                                    String material) {
        var changed = TerrainSlabSurface.withMaterial(state, material, true);
        if (changed != state && changed.getFluidState() == state.getFluidState())
            chunk.setBlockState(pos, changed, false);
    }
}
