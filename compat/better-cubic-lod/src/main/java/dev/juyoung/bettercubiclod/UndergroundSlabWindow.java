package dev.juyoung.bettercubiclod;

import dev.fallingcloud.bettercubicchunks.chunk.ICubicColumn;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeGenRegion;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Test candidate. Scope the existing Terrain Slabs pass to one scratch window. */
public record UndergroundSlabWindow(CubeGenRegion region, int minY, int maxY) {
    private static final ThreadLocal<UndergroundSlabWindow> CURRENT = new ThreadLocal<>();
    private static final LongAdder redirected = new LongAdder();
    private static final LongAdder placed = new LongAdder();
    private static final LongAdder original = new LongAdder();
    private static final LongAdder scanned = new LongAdder();

    public static UndergroundSlabWindow active(LevelAccessor level) {
        var window = CURRENT.get();
        return window != null && window.region == level ? window : null;
    }

    public static UndergroundSlabWindow begin(CubeGenRegion level, CubeScratchChunk scratch, BlockPos origin) {
        if (CURRENT.get() != null || level.placementDepth() != 0 || level.band()!=null
                || level.isStandalone() || origin.getY()!=level.getMinBuildHeight()
                || !scratch.getPos().equals(new net.minecraft.world.level.ChunkPos(origin))) return null;
        var normal = level.anchorUnplaced(origin);
        if (normal != null && level.acceptsTopLevelPosition(normal)) {
            original.increment();
            return null;
        }
        int low=Integer.MAX_VALUE, high=Integer.MIN_VALUE;
        for (int section=level.window().minSectionY();section<=level.window().maxSectionY();section++) {
            if (level.ownsPosition(origin.atY(section<<4))) {
                low=Math.min(low,section<<4);
                high=Math.max(high,(section<<4)+15);
            }
        }
        // A rejected window ABOVE the surface must stay empty. Do not trust
        // the height of a neighbouring column when the owner is missing.
        if (high<low || high>=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                origin.getX(),origin.getZ())) return null;
        var window=new UndergroundSlabWindow(level,low,high);
        CURRENT.set(window);
        redirected.increment();
        return window;
    }

    public void end() { CURRENT.remove(); }
    public void scan() { scanned.increment(); }
    public void wrote() { placed.increment(); }
    public static Map<String,Long> counters() {
        return Map.of("original",original.sum(),"redirected",redirected.sum(),
                "scanned",scanned.sum(),"placed",placed.sum());
    }

    public boolean permits(BlockPos pos, BlockState state) {
        if (pos.getY()<minY || pos.getY()>maxY || !region.ownsPosition(pos)
                || !(state.getBlock() instanceof SlabBlock)
                || !state.hasProperty(BlockStateProperties.WATERLOGGED)
                || !state.getValue(BlockStateProperties.WATERLOGGED)) return false;
        var scratch=(CubeScratchChunk)region.center();
        if (pos.getX()>>4!=scratch.getPos().x || pos.getZ()>>4!=scratch.getPos().z) return false;
        // Never alter a prior FULL section, including an unloaded edited section.
        var live=((ICubicColumn)(Object)scratch.live()).bcc$state();
        if (live==null) return false;
        int i=live.indexOfSectionY(pos.getY()>>4);
        return live.isValidIndex(i) && !live.wasFull(i);
    }
}
