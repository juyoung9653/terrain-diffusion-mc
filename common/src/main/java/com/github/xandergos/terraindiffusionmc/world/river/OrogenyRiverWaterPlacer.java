package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenySpillPolicy;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.mixin.CarvingMaskAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;

/** Places source water in the beds planned by Orogeny and contains the original banks. */
public final class OrogenyRiverWaterPlacer {
    private static final int[] DX = {0, 0, -1, 1};
    private static final int[] DZ = {-1, 1, 0, 0};
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();

    private OrogenyRiverWaterPlacer() {}

    public static void place(ChunkAccess chunk, OrogenyWaterTile tile, int scale) {
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        int col0 = x0 - tile.minX, row0 = z0 - tile.minZ;
        var pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int r = row0 + z, c = col0 + x;
            int top = tile.waterY[r][c], bed = tile.surfaceY[r][c];
            if (top == OrogenyWaterTile.NONE || bed == OrogenyWaterTile.NONE || bed >= top
                    || bed < chunk.getMinBuildHeight() || top >= chunk.getMaxBuildHeight()) continue;

            int fittedDrop = tile.fitsBanks() ? Math.max(0, tile.bankDrop(r, c)) : 0;
            openShallowSurface(chunk, pos, x, z, x0 + x, z0 + z, top, 3 + fittedDrop);
            // A roofed cavity is kept below a solid bed. Noise interpolation can leave a gap exactly at the bed.
            pos.set(x0 + x, bed, z0 + z);
            if (chunk.getBlockState(pos).isAir() || !chunk.getFluidState(pos).isEmpty()) {
                chunk.setBlockState(pos, bankMaterial(chunk, pos, x, z), false);
            }
            for (int y = bed + 1; y <= top; y++) {
                chunk.setBlockState(pos.set(x0 + x, y, z0 + z), WATER, false);
            }

            if (tile.bankDrop(r, c) != 0 || nextWaterIsLower(tile, r, c, top)) {
                chunk.markPosForPostprocessing(pos.set(x0 + x, top, z0 + z));
            }
            SurfaceRiverCurrents.record(chunk, x, z, bed, top, tile, scale);
        }

        // Close the remaining wet faces. An existing solid bank needs no change; a fitted bank
        // touches just the blocks that still border water after the bed has moved.
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int r = row0 + z, c = col0 + x;
            if (tile.waterY[r][c] != OrogenyWaterTile.NONE || tile.isLake[r][c]) continue;
            for (int i = 0; i < DX.length; i++) {
                int nr = r + DZ[i], nc = c + DX[i];
                int top = OrogenySpillPolicy.bankSealTop(tile, r, c, nr, nc);
                if (top == OrogenyWaterTile.NONE) continue;
                int bed = tile.surfaceY[nr][nc];
                int bottom = bed == OrogenyWaterTile.NONE ? top - 3 : bed;
                if (tile.fitsBanks()) bottom++;
                bottom = Math.max(chunk.getMinBuildHeight(), bottom);
                for (int y = Math.min(top, chunk.getMaxBuildHeight() - 1); y >= bottom; y--) {
                    pos.set(x0 + x, y, z0 + z);
                    if (!chunk.getBlockState(pos).isAir()) continue;
                    BlockState fill = bankMaterial(chunk, pos, x, z);
                    if (tile.fitsBanks() && fill.getBlock() instanceof FallingBlock
                            && (y > OrogenySpillPolicy.nativeBankTop(tile, r, c)
                            || !chunk.getBlockState(pos.below()).isSolidRender(chunk, pos.below()))) {
                        fill = stoneAt(y);
                    }
                    chunk.setBlockState(pos, fill, false);
                }
            }
        }
    }

    /** Reopen a shallow natural cap left by density interpolation, before structure templates are placed. */
    private static void openShallowSurface(ChunkAccess chunk, BlockPos.MutableBlockPos pos,
                                           int x, int z, int worldX, int worldZ, int waterY, int capDepth) {
        if (!naturalCap(chunk.getBlockState(pos.set(worldX, waterY, worldZ)))) return;
        // A taller surface is a wall or a cave roof. Keep it even if the closest layers look natural.
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
        if (top <= waterY || top > waterY + capDepth) return;
        for (int y = waterY + 1; y <= top; y++) {
            BlockState state = chunk.getBlockState(pos.set(worldX, y, worldZ));
            if (!state.isAir() && !naturalCap(state)) return;
        }
        for (int y = waterY + 1; y <= top; y++) {
            chunk.setBlockState(pos.set(worldX, y, worldZ), Blocks.AIR.defaultBlockState(), false);
        }
    }

    private static boolean naturalCap(BlockState state) {
        return state.getFluidState().isEmpty() && !state.hasBlockEntity()
                && (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.DIRT)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.SNOW));
    }

    private static boolean nextWaterIsLower(OrogenyWaterTile tile, int r, int c, int top) {
        for (int i = 0; i < DX.length; i++) {
            int next = tile.waterY[r + DZ[i]][c + DX[i]];
            if (next != OrogenyWaterTile.NONE && next < top) return true;
        }
        return false;
    }

    private static BlockState bankMaterial(ChunkAccess chunk, BlockPos pos, int x, int z) {
        for (int i = 0; i < DX.length; i++) {
            int nx = x + DX[i], nz = z + DZ[i];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16) continue;
            BlockState nearby = chunk.getBlockState(pos.offset(DX[i], 0, DZ[i]));
            if (nearby.is(BlockTags.BASE_STONE_OVERWORLD) || nearby.is(BlockTags.DIRT)
                    || nearby.is(Blocks.GRAVEL) || nearby.is(Blocks.SAND)) return nearby;
        }
        return stoneAt(pos.getY());
    }

    private static BlockState stoneAt(int y) {
        return (y < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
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
