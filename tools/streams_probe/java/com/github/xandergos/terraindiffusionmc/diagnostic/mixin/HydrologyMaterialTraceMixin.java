package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.compat.streams.StreamsBankMaterialPolicy;
import com.github.xandergos.terraindiffusionmc.diagnostic.HydrologyObservations;

import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = StreamsBankMaterialPolicy.class, remap = false)
public abstract class HydrologyMaterialTraceMixin {
    @Inject(method = "climateBankTop2173", at = @At("HEAD"), require = 0, remap = false)
    private static void tdProbe$begin(
            WorldGenLevel level,
            int x,
            int y,
            int z,
            BlockState proposed,
            CallbackInfoReturnable<BlockState> cir) {
        HydrologyObservations.beginCap(x, y, z);
    }

    @Inject(method = "climateBankTop2173", at = @At("RETURN"), require = 0, remap = false)
    private static void tdProbe$cap(
            WorldGenLevel level,
            int x,
            int y,
            int z,
            BlockState proposed,
            CallbackInfoReturnable<BlockState> cir) {
        HydrologyObservations.endCap(proposed, cir.getReturnValue());
    }
}
