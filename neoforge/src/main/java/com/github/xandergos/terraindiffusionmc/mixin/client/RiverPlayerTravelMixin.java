package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.ClientRiverCurrents;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class RiverPlayerTravelMixin {
    // The first moveRelative is the water branch. Use its actual horizontal drag,
    // including sprinting, Depth Strider and Dolphin's Grace, before adding input.
    @Inject(method = "travel", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/world/entity/LivingEntity;moveRelative(FLnet/minecraft/world/phys/Vec3;)V"))
    private void terrainDiffusion$riverDrift(Vec3 input, CallbackInfo ci, @Local(ordinal = 0) float retention) {
        if ((Object) this instanceof LocalPlayer player) ClientRiverCurrents.drift(player, retention);
    }
}
