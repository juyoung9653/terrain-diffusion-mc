package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.IceWriteTrace;
import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatWaterTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ProtoChunk.class)
public abstract class ProtoChunkIceTraceMixin {
    @Inject(method = "setBlockState", at = @At("HEAD"))
    private void tdProbe$traceIce(BlockPos pos, BlockState state, boolean moving,
                                  CallbackInfoReturnable<BlockState> callback) {
        IceWriteTrace.record((ProtoChunk) (Object) this, pos, state);
    }

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void tdProbe$afterWrite(BlockPos pos, BlockState state, boolean moving,
                                   CallbackInfoReturnable<BlockState> callback) {
        HabitatWaterTrace.written((ProtoChunk) (Object) this, pos, callback.getReturnValue(), state);
    }

    @Inject(method = "setPersistedStatus", at = @At("RETURN"))
    private void tdProbe$afterStep(ChunkStatus status, CallbackInfo callback) {
        HabitatWaterTrace.completed((ProtoChunk) (Object) this, status);
    }
}
