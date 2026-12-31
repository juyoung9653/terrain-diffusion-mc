package dev.juyoung.cubicsurface.mixin;

import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import dev.juyoung.cubicsurface.client.CubeRenderUpdates;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ClientCubeHandler.class, remap = false)
abstract class CubeRenderUpdateMixin {
    @Redirect(method = {"lambda$handleCubeData$6", "lambda$handleCubeUnload$7"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;setSectionDirtyWithNeighbors(III)V"), require = 2)
    private static void cubicsurface$redrawAfterLight(ClientLevel level, int x, int y, int z) {
        CubeRenderUpdates.queue(level, x, y, z);
    }
}
