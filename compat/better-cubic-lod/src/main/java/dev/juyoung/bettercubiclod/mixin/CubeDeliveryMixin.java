package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import dev.fallingcloud.bettercubicchunks.net.CubeDataPayload;
import dev.fallingcloud.bettercubicchunks.net.CubeUnloadPayload;
import dev.juyoung.bettercubiclod.CubicConfig;
import dev.juyoung.bettercubiclod.VoxyBridge;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.fml.ModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ClientCubeHandler.class, remap = false)
abstract class CubeDeliveryMixin {
    // Keep BCC's task count and ordering, then notify Voxy from the same
    // callback once the light data has been accepted.
    @WrapOperation(method = "handleCubeData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"))
    private static void bettercubiclod$queueLight(ClientLevel level, Runnable task, Operation<Void> original,
                                                  @Local(argsOnly = true) CubeDataPayload packet,
                                                  @Local LevelChunkSection section) {
        if (CubicConfig.voxyBridgeEnabled() && ModList.get().isLoaded("voxy")) {
            task = VoxyBridge.afterLighting(level, section, packet, task);
        }
        original.call(level, task);
    }

    // Vertical movement can unload a single cube while its column remains loaded.
    @Inject(method = "handleCubeUnload", at = @At(value = "INVOKE",
            target = "Ldev/fallingcloud/bettercubicchunks/chunk/ICubicColumn;bcc$dematerialize(I)V"))
    private static void bettercubiclod$leaving(CubeUnloadPayload packet, CallbackInfo ci,
                                               @Local ClientLevel level, @Local LevelChunk chunk) {
        if (CubicConfig.voxyBridgeEnabled() && ModList.get().isLoaded("voxy")) {
            VoxyBridge.leaving(level, chunk, packet.cubeKey());
        }
    }
}
