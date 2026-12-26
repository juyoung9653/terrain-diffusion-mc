package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.ecology.SubmergedPlantPlacementGuard;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Check the transformed targets before the bank template places any plants or support blocks. */
@Pseudo
@Mixin(targets = "dev.streamsreflowing.carve.bank.SeeAiNoticeConstant_002", remap = false)
public final class StreamsBankSeagrass300Mixin {
    @Inject(method = "proprietary1(Lnet/minecraft/world/level/WorldGenLevel;Ljava/util/List;"
            + "Ljava/util/List;Ljava/util/List;Ljava/util/List;)Z",
            at = @At("HEAD"), cancellable = true, require = 1, remap = false)
    private static void terrainDiffusion$guardBankTemplate(WorldGenLevel level,
                                                          List<BlockPos> positions, List<BlockState> plants,
                                                          List<BlockPos> supports, List<BlockState> supportStates,
                                                          CallbackInfoReturnable<Boolean> callback) {
        for (int index = 0; index < plants.size(); index++) {
            var plant = plants.get(index);
            boolean tall = plant.is(Blocks.TALL_SEAGRASS);
            if (!tall && !plant.is(Blocks.SEAGRASS)) continue;
            var pos = positions.get(index);
            var root = tall && plant.getValue(TallSeagrassBlock.HALF) == DoubleBlockHalf.UPPER ? pos.below() : pos;
            if (!SubmergedPlantPlacementGuard.allowsStreamsCoastalSeagrass(level, root)) {
                callback.setReturnValue(false);
                return;
            }
        }
    }
}
