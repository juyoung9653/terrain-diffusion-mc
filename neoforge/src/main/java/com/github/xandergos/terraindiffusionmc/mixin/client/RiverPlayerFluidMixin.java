package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.ClientRiverCurrents;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Entity.class)
abstract class RiverPlayerFluidMixin {
    // NeoForge computes all fluid heights and pushes together here, before travel.
    // Keep the measured heights and exact vertical push, including at a drop.
    @WrapOperation(method = "updateInWaterStateAndDoWaterCurrentPushing", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;updateFluidHeightAndDoFluidPushing(Lnet/minecraft/tags/TagKey;D)Z"))
    private boolean terrainDiffusion$waterPush(Entity entity, TagKey<Fluid> tag, double motionScale,
                                               Operation<Boolean> original) {
        if (!(entity instanceof LocalPlayer player)) return original.call(entity, tag, motionScale);
        var before = player.getDeltaMovement();
        boolean wet = original.call(entity, tag, motionScale);
        var after = player.getDeltaMovement();
        if (wet && (after.x != before.x || after.z != before.z) && ClientRiverCurrents.atFeet(player) != null)
            player.setDeltaMovement(before.x, after.y, before.z);
        return wet;
    }
}
