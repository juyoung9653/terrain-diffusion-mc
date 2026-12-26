package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.ecology.SubmergedPlantPlacementGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Preserves the native candidate selection while guarding the two direct seagrass writes. */
@Pseudo
@Mixin(targets = "dev.streamsreflowing.carve.ProprietaryNiceJohn_006", remap = false)
public final class StreamsSeagrassFeature300Mixin {
    @Inject(method = "proprietary1(Lnet/minecraft/world/level/WorldGenLevel;J"
            + "Lnet/minecraft/core/BlockPos$MutableBlockPos;IIII)Z", at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/DoublePlantBlock;placeAt("
                    + "Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/core/BlockPos;I)V"),
            @At(value = "INVOKE", target = "Lnet/minecraft/world/level/WorldGenLevel;setBlock("
                    + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z")
    }, cancellable = true, require = 2, expect = 2, remap = false)
    private void terrainDiffusion$guardCoastalSeagrass(WorldGenLevel level, long salt, BlockPos.MutableBlockPos pos,
                                                    int x, int bedY, int z, int chance,
                                                    CallbackInfoReturnable<Boolean> callback) {
        if (!SubmergedPlantPlacementGuard.allowsStreamsCoastalSeagrass(level, pos)) {
            callback.setReturnValue(false);
        }
    }
}
