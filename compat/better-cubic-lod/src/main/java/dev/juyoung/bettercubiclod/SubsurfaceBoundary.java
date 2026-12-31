package dev.juyoung.bettercubiclod;

import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;

/** Supplement BCC's native neighbour relight and delayed light recheck. */
final class SubsurfaceBoundary {
    long waterTicks, lightChecks;

    void inspect(CubicServerLevel cubes,long key) {
        var current=cubes.liveColumnFor(key);
        if (current==null) return;
        int x=CubePos.x(key)<<4,y=CubePos.y(key)<<4,z=CubePos.z(key)<<4;
        var first=new BlockPos.MutableBlockPos();
        var second=new BlockPos.MutableBlockPos();
        for (Direction d : Direction.values()) {
            long next=CubePos.offset(key,d.getStepX(),d.getStepY(),d.getStepZ());
            if (CubePos.y(next)<current.getMinSection() || CubePos.y(next)>=current.getMaxSection()
                    || cubes.statusOf(next)!=CubeStatus.FULL) continue;
            var other=cubes.liveColumnFor(next);
            if (other==null) continue;
            int face=d.getAxisDirection()==Direction.AxisDirection.POSITIVE?15:0;
            for (int i=0;i<16;i++) for (int j=0;j<16;j++) {
                switch (d.getAxis()) {
                    case X -> first.set(x+face,y+i,z+j);
                    case Y -> first.set(x+i,y+face,z+j);
                    case Z -> first.set(x+i,y+j,z+face);
                }
                second.setWithOffset(first,d);
                var a=current.getBlockState(first);
                var b=other.getBlockState(second);
                if (a==b) continue;
                update(cubes,first,a,b,d);
                update(cubes,second,b,a,d.getOpposite());
            }
        }
    }

    private void update(CubicServerLevel cubes,BlockPos p,BlockState state,BlockState across,Direction d) {
        var fluid=state.getFluidState();
        // Keep settled sources and waterlogged decoration stable. Resume an
        // interrupted flow only after both endpoints are live and FULL.
        boolean moving=d!=Direction.UP && !fluid.isEmpty() && !fluid.isSource()
                && fluid.is(FluidTags.WATER) && across.isAir();
        if (moving) {
            var level=cubes.level();
            if (!level.getFluidTicks().hasScheduledTick(p,fluid.getType())) {
                level.scheduleTick(p.immutable(),fluid.getType(),fluid.getType().getTickDelay(level));
                waterTicks++;
            }
        }
        if (moving || state.getLightEmission()>0) {
            cubes.lightEngine().checkBlock(p.immutable());
            lightChecks++;
        }
    }
}
