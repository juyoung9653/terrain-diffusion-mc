package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;

/** Worldgen identity is persisted in level.dat, never inferred from the currently selected packs. */
public final class Realism {
    private Realism() {}

    public static boolean enabled(ChunkGenerator generator) {
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        return source != null && source.naturalTerrainProfile() == 3;
    }

    /** Score only already prepared ground. Never open new chunks during server start. */
    public static void refineSpawn(ServerLevel level) {
        var origin = level.getSharedSpawnPos();
        BlockPos best = null;
        double lowest = Double.POSITIVE_INFINITY;
        for (int dz=-48; dz<=48; dz+=4) for (int dx=-48; dx<=48; dx+=4) {
            int x=origin.getX()+dx, z=origin.getZ()+dz;
            var chunk=level.getChunkSource().getChunkNow(x>>4,z>>4);
            if (chunk == null) continue;
            int y=chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x & 15,z & 15) + 1;
            if (y < level.getSeaLevel() || y+2 >= level.getMaxBuildHeight()) continue;
            var at=new BlockPos(x,y,z);
            var floor=chunk.getBlockState(at.below());
            if (!floor.getFluidState().isEmpty() || !floor.isFaceSturdy(chunk,at.below(),Direction.UP)
                    || !floor.is(net.minecraft.tags.BlockTags.DIRT) || !chunk.getBlockState(at).isAir()
                    || !chunk.getBlockState(at.above()).isAir()) continue;
            int relief=0, wet=0;
            for (var direction: Direction.Plane.HORIZONTAL) {
                var p=at.relative(direction,4);
                var neighbor=level.getChunkSource().getChunkNow(p.getX()>>4,p.getZ()>>4);
                if (neighbor == null) { relief=99; break; }
                int top=neighbor.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,p.getX()&15,p.getZ()&15);
                relief=Math.max(relief,Math.abs(top+1-y));
                if (!neighbor.getFluidState(p.atY(top)).isEmpty()) wet++;
            }
            if (relief>2 || wet>1) continue;
            double cost=dx*dx + dz*dz + 256*relief + 128*wet;
            if (cost < lowest) { best=at; lowest=cost; }
        }
        if (best != null) level.setDefaultSpawnPos(best,level.getSharedSpawnAngle());
    }

    public static boolean enabled(LevelAccessor level) {
        return level instanceof net.minecraft.world.level.WorldGenLevel world
                && enabled(world.getLevel().getChunkSource().getGenerator());
    }
}
