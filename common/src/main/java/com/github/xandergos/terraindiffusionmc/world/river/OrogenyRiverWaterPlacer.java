package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.mixin.CarvingMaskAccess;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;

import java.util.Arrays;

/** Places source water in the beds planned by Orogeny and contains the original banks. */
public final class OrogenyRiverWaterPlacer {
    private static final int[] DX = {0, 0, -1, 1};
    private static final int[] DZ = {-1, 1, 0, 0};
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();

    private OrogenyRiverWaterPlacer() {}

    /** The channel is measured against the finished terrain, including its biome surface. */
    public static void place(ChunkAccess chunk, OrogenyWaterTile tile, int scale) {
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        var pos = new BlockPos.MutableBlockPos();
        int min = chunk.getMinBuildHeight(), max = chunk.getMaxBuildHeight() - 1;
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int x = x0 + dx, z = z0 + dz, r = z - tile.minZ, c = x - tile.minX;
            int top = tile.waterY[r][c], bed = tile.surfaceY[r][c];
            if (top == OrogenyWaterTile.NONE || top <= min || top > max) continue;
            boolean lake = tile.isLake[r][c];
            int cap = Math.max(min + 1, searchBottom(bed, top));
            int ground = top;
            while (ground >= cap) {
                var state = chunk.getBlockState(pos.set(x, ground, z));
                if (!state.isAir() && !state.is(Blocks.SNOW)) break;
                ground--;
            }
            if (ground < cap) {
                if (!lake) {
                    // Open cave below a stream. The donor leaves a solid ford here.
                    for (int y = top; y >= cap; y--) {
                        var fill = matchingFill(chunk, pos.set(x, y, z), dx, dz);
                        if (y == top && fill.is(Blocks.DIRT)) fill = Blocks.GRASS_BLOCK.defaultBlockState();
                        chunk.setBlockState(pos, fill, false);
                    }
                    continue;
                }
                ground = cap;
                chunk.setBlockState(pos.set(x, ground, z), Blocks.GRAVEL.defaultBlockState(), false);
            }
            if (ground >= top) {
                // Only isolated high cells inside a lake are submerged. Leave its shore alone.
                if (lake) {
                    int wet = 0;
                    for (int i = 0; i < 4; i++)
                        if (tile.waterY[r + DZ[i]][c + DX[i]] != OrogenyWaterTile.NONE) wet++;
                    if (wet < 3) continue;
                }
                for (int y = top + 1; y <= Math.min(max, top + (lake ? 2 : 3)); y++) {
                    if (!chunk.getBlockState(pos.set(x, y, z)).isAir())
                        chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);
                }
                ground = lake ? top - 1 : bed == OrogenyWaterTile.NONE ? top - 3 : bed;
                ground = Math.max(min, ground);
            }
            // The cut may expose turf even when the original surface reached the waterline.
            if (ground < top) {
                var floor = chunk.getBlockState(pos.set(x, ground, z));
                var wet = wetFloor(floor);
                if (wet != floor) chunk.setBlockState(pos, wet, false);
            }
            for (int y = top; y > ground; y--)
                chunk.setBlockState(pos.set(x, y, z), WATER, false);
            if (!lake) SurfaceRiverCurrents.record(chunk, dx, dz, bed, top, tile, scale);
        }

        // Finish the wet columns first so a bank never borrows a dry cap from a future channel.
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int x = x0 + dx, z = z0 + dz, r = z - tile.minZ, c = x - tile.minX;
            int top = tile.waterY[r][c];
            if (top != OrogenyWaterTile.NONE) {
                if (top > min && top <= max && nextWaterIsLower(tile, r, c, top)
                        && chunk.getBlockState(pos.set(x, top, z)).is(Blocks.WATER))
                    chunk.markPosForPostprocessing(pos.immutable());
                continue;
            }
            for (int i = 0; i < 4; i++) {
                int nr = r + DZ[i], nc = c + DX[i];
                int high = tile.waterY[nr][nc], low = tile.surfaceY[nr][nc];
                if (high == OrogenyWaterTile.NONE) continue;
                if (low == OrogenyWaterTile.NONE) low = high - 3;
                for (int y = Math.min(max, high); y >= low && y > min; y--) {
                    if (chunk.getBlockState(pos.set(x, y, z)).isAir())
                        chunk.setBlockState(pos, matchingFill(chunk, pos, dx, dz), false);
                }
            }
        }
    }

    private static int searchBottom(int bed, int top) {
        return bed == OrogenyWaterTile.NONE ? top - 12 : bed - 8;
    }

    private static boolean snow(BlockState state) {
        return state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.SNOW);
    }

    private static boolean turf(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM);
    }

    private static BlockState wetFloor(BlockState floor) {
        if (snow(floor)) return Blocks.GRAVEL.defaultBlockState();
        return turf(floor) ? Blocks.DIRT.defaultBlockState() : floor;
    }

    private static BlockState matchingFill(ChunkAccess chunk, BlockPos pos, int dx, int dz) {
        // West, east, north, south, then up to sixteen blocks below, all within the owner.
        for (int i = 0; i < 20; i++) {
            int ox = i < 4 ? DZ[i] : 0, oz = i < 4 ? DX[i] : 0;
            if (dx + ox < 0 || dx + ox >= 16 || dz + oz < 0 || dz + oz >= 16) continue;
            BlockPos donor = i < 4 ? pos.offset(ox, 0, oz) : pos.below(i - 3);
            if (donor.getY() <= chunk.getMinBuildHeight()) break;
            BlockState state = chunk.getBlockState(donor);
            if (state.isAir() || !state.getFluidState().isEmpty() || state.is(Blocks.ICE) || !state.canOcclude()) continue;
            if (snow(state)) break;
            return turf(state) && !chunk.getBlockState(pos.above()).isAir() ? Blocks.DIRT.defaultBlockState() : state;
        }
        return Blocks.STONE.defaultBlockState();
    }

    /** BCC's later scratch and full passes receive planned heights. Resolve the actual water depth again. */
    static int actualBed(ChunkAccess chunk, BlockPos top, int plannedBed) {
        int cap = Math.max(chunk.getMinBuildHeight(), searchBottom(plannedBed, top.getY()));
        var pos = top.mutable();
        for (int y = top.getY() - 1; y >= cap; y--) {
            var state = chunk.getBlockState(pos.setY(y));
            if (!state.getFluidState().is(FluidTags.WATER)) return state.isSolid() ? y : OrogenyWaterTile.NONE;
        }
        return OrogenyWaterTile.NONE;
    }

    public static OrogenyWaterTile activeTile(WorldGenLevel level, int x, int z) {
        return WorldOrogenyRiverState.enabled(level.getLevel())
                ? LocalTerrainProvider.getOrogenyWaterTile(x, z) : null;
    }

    /** Only the planned water column and its possible floor are reserved, never dry banks or deep caves. */
    public static boolean inChannel(OrogenyWaterTile tile, BlockPos pos) {
        if (tile == null || !tile.contains(pos.getX(), pos.getZ())) return false;
        int r = pos.getZ() - tile.minZ, c = pos.getX() - tile.minX;
        int top = tile.waterY[r][c];
        return top != OrogenyWaterTile.NONE && pos.getY() <= top
                && pos.getY() >= searchBottom(tile.surfaceY[r][c], top);
    }

    private static boolean nextWaterIsLower(OrogenyWaterTile tile, int r, int c, int top) {
        for (int i = 0; i < DX.length; i++) {
            int next = tile.waterY[r + DZ[i]][c + DX[i]];
            if (next != OrogenyWaterTile.NONE && next < top) return true;
        }
        return false;
    }

    public static void protectCarving(ChunkAccess chunk, GenerationStep.Carving step, OrogenyWaterTile tile) {
        if (!(chunk instanceof ProtoChunk proto)) return;
        int x0 = chunk.getPos().getMinBlockX() - tile.minX;
        int z0 = chunk.getPos().getMinBlockZ() - tile.minZ;
        int[] floors = new int[256];
        Arrays.fill(floors, Integer.MAX_VALUE);
        boolean any = false;
        // Match the donor's four-column margin and five blocks of roof over the cave.
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int floor = Integer.MAX_VALUE;
            for (int dz = -4; dz <= 4; dz++) for (int dx = -4; dx <= 4; dx++) {
                int r = z0 + z + dz, c = x0 + x + dx;
                int water = tile.waterY[r][c], bed = tile.surfaceY[r][c];
                if (water == OrogenyWaterTile.NONE) continue;
                floor = Math.min(floor, (bed == OrogenyWaterTile.NONE ? water - 3 : bed) - 5);
            }
            floors[z * 16 + x] = floor;
            any |= floor != Integer.MAX_VALUE;
        }
        if (!any) return;
        var mask = proto.getOrCreateCarvingMask(step);
        var previous = ((CarvingMaskAccess) (Object) mask).terrainDiffusion$additionalMask();
        mask.setAdditionalMask((x, y, z) -> y >= floors[(z & 15) * 16 + (x & 15)] || previous.test(x, y, z));
    }
}
