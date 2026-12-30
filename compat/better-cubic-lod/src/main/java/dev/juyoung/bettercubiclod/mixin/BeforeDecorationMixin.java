package dev.juyoung.bettercubiclod.mixin;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
abstract class BeforeDecorationMixin {
    // A fresh scratch column is used for decoration. Restore river metadata
    // before slabs are placed so TD's original sediment pass sees the current.
    @Inject(method="applyBiomeDecoration",at=@At("HEAD"))
    private void bettercubiclod$bindWater(WorldGenLevel level, ChunkAccess chunk,
                                          StructureManager structures, CallbackInfo ci) {
        if (!(chunk instanceof CubeScratchChunk) || !WorldOrogenyRiverState.enabled(level.getLevel())) return;
        var settings=WorldOrogenyRiverState.settings();
        if (settings==null || !settings.regional()) return;
        int x0=chunk.getPos().getMinBlockX(), z0=chunk.getPos().getMinBlockZ();
        var tile=LocalTerrainProvider.getOrogenyWaterTile(x0,z0);
        if (tile==null) return;
        for (int dz=0;dz<16;dz++) for (int dx=0;dx<16;dx++) {
            int r=z0+dz-tile.minZ, c=x0+dx-tile.minX;
            int top=tile.waterY[r][c], bed=tile.surfaceY[r][c];
            if (bed==Short.MIN_VALUE || top<=bed) continue;
            SurfaceRiverCurrents.record(chunk,dx,dz,bed,top,tile,settings.scale());
        }
    }
}
