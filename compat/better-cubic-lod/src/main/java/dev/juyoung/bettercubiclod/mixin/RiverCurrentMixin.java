package dev.juyoung.bettercubiclod.mixin;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import dev.fallingcloud.bettercubicchunks.chunk.CubicColumnState;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Scratch chunk attachments are not part of a BCC section delta. Rebind the
 * current after both water and bed are present. Never replace blocks. */
@Mixin(value=CubicServerLevel.class,remap=false)
abstract class RiverCurrentMixin {
    @Shadow @Final private ServerLevel level;

    @Inject(method="finalizeFull",at=@At("TAIL"))
    private void bettercubiclod$water(long key, LevelChunk chunk, CubicColumnState state, int index, CallbackInfo ci) {
        if (!WorldOrogenyRiverState.enabled(level)) return;
        dev.juyoung.bettercubiclod.HeightRepair.repair(key,chunk,state,index);
        int baseX=chunk.getPos().getMinBlockX(), baseZ=chunk.getPos().getMinBlockZ();
        var tile=LocalTerrainProvider.getOrogenyWaterTile(baseX,baseZ);
        if (tile==null) return;
        int sy=CubePos.y(key);
        for (int dz=0; dz<16; dz++) for(int dx=0; dx<16; dx++) {
            int r=baseZ+dz-tile.minZ, c=baseX+dx-tile.minX;
            int top=tile.waterY[r][c], bed=tile.surfaceY[r][c];
            if (bed==Short.MIN_VALUE || top<=bed || (top>>4)!=sy && (bed>>4)!=sy) continue;
            if (SurfaceRiverCurrents.get(chunk,dx,dz)!=null) continue;
            SurfaceRiverCurrents.record(chunk,dx,dz,bed,top,tile,WorldOrogenyRiverState.settings().scale());
        }
    }
}
