package dev.juyoung.bettercubiclod.mixin;

import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.fallingcloud.bettercubicchunks.core.CubicDimensions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value=SurfaceRiverCurrents.class,remap=false)
abstract class CurrentWaterMixin {
    // When a completed cube arrives the original source may already be in a slab.
    @WrapOperation(method="record", at=@At(value="INVOKE",target="Lnet/minecraft/world/level/block/state/BlockState;is(Lnet/minecraft/world/level/block/Block;)Z"))
    private static boolean bettercubiclod$source(BlockState state, Block target, Operation<Boolean> original,
                                                @Local(argsOnly=true) ChunkAccess chunk) {
        if (original.call(state,target)) return true;
        return target==Blocks.WATER && state.getBlock() instanceof SlabBlock
            && state.getValue(BlockStateProperties.SLAB_TYPE)==SlabType.BOTTOM
            && state.getFluidState().is(FluidTags.WATER) && state.getFluidState().isSource()
            && chunk instanceof LevelChunk live && live.getLevel() instanceof ServerLevel level
            && WorldOrogenyRiverState.enabled(level) && CubicDimensions.isCubic(level);
    }
}
