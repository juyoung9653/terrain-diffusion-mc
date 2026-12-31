package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.fallingcloud.bettercubicchunks.chunk.EmptyCubeSection;
import dev.fallingcloud.bettercubicchunks.chunk.ICubicColumn;
import dev.juyoung.bettercubiclod.VoxyBridge;
import dev.juyoung.bettercubiclod.VoxyHeight;
import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "me.cortex.voxy.common.world.service.VoxelIngestService", remap = false)
abstract class VoxyIngestMixin {
    // Voxy may already have removed this column from the client cache when
    // it scans the sections on unload. Test the actual owner in all paths,
    // including the special all-air path, not a possible replacement column.
    @WrapOperation(method = "enqueueIngest", at = @At(value = "INVOKE",
            target = "Lme/cortex/voxy/common/world/service/VoxelIngestService;shouldIngestSection(Lnet/minecraft/world/level/chunk/LevelChunkSection;III)Z"))
    private static boolean bettercubiclod$column(LevelChunkSection section, int x, int y, int z,
                                                 Operation<Boolean> original, @Local(argsOnly = true) LevelChunk owner) {
        if (((ICubicColumn) owner).bcc$isCubic() && !VoxyBridge.received(owner, section, y)) return false;
        return original.call(section, x, y, z);
    }

    // Also covers Voxy's own full-column and Sodium unload paths. Real air must clear old blocks.
    @Inject(method = "shouldIngestSection", at = @At("HEAD"), cancellable = true)
    private static void bettercubiclod$skipUnloaded(LevelChunkSection section, int x, int y, int z,
                                                   CallbackInfoReturnable<Boolean> result) {
        if (!VoxyHeight.canIngest(y, EmptyCubeSection.isSentinel(section))) {
            result.setReturnValue(false);
            return;
        }
        // BCC owns this map on the client thread. Check only the live section
        // for this world, leaving independent import workers and copies alone.
        Minecraft game = Minecraft.getInstance();
        if (game == null || !game.isSameThread() || game.level == null) return;
        var level = game.level;
        var chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) return;
        int index = chunk.getSectionIndexFromSectionY(y);
        if (index >= 0 && index < chunk.getSections().length && chunk.getSections()[index] == section
                && (!VoxyBridge.received(chunk, section, y) || ClientCubeHandler.isLightPending(level, x, y, z)))
            result.setReturnValue(false);
    }
}
