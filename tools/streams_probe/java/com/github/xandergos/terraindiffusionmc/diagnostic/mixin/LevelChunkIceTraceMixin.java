package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.IceWriteTrace;
import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatWaterTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelChunk.class)
public abstract class LevelChunkIceTraceMixin {
    @Inject(method = "setBlockState", at = @At("HEAD"))
    private void tdProbe$traceIce(BlockPos pos, BlockState state, boolean moving,
                                  CallbackInfoReturnable<BlockState> callback) {
        IceWriteTrace.record((LevelChunk) (Object) this, pos, state);
    }

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void tdProbe$afterWrite(BlockPos pos, BlockState state, boolean moving,
                                   CallbackInfoReturnable<BlockState> callback) {
        HabitatWaterTrace.written((LevelChunk) (Object) this, pos, callback.getReturnValue(), state);
    }

    @Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
            at = @At("RETURN"))
    private void tdProbe$promoted(CallbackInfo callback) {
        HabitatWaterTrace.snapshot((LevelChunk) (Object) this, "water.promoted");
    }

    @Inject(method = "postProcessGeneration", at = @At("HEAD"))
    private void tdProbe$beforePostProcess(CallbackInfo callback) {
        HabitatWaterTrace.snapshot((LevelChunk) (Object) this, "water.beforePostProcess");
    }

    @Inject(method = "postProcessGeneration", at = @At("RETURN"))
    private void tdProbe$afterPostProcess(CallbackInfo callback) {
        HabitatWaterTrace.snapshot((LevelChunk) (Object) this, "water.afterPostProcess");
    }
}
