package dev.juyoung.asyncmaps.mixin;

import dev.juyoung.asyncmaps.AsyncMaps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MerchantOffer.class)
abstract class MerchantOfferMixin implements AsyncMaps.Result {
    @Shadow @Mutable @Final private ItemStack result;

    @Override
    public void asyncMaps$complete(ItemStack map) {
        this.result = map;
    }

    @Inject(method = "isOutOfStock", at = @At("HEAD"), cancellable = true)
    private void asyncMaps$pending(CallbackInfoReturnable<Boolean> cir) {
        if (AsyncMaps.pending(result)) cir.setReturnValue(true);
    }

    @Inject(method = "satisfiedBy", at = @At("HEAD"), cancellable = true)
    private void asyncMaps$reject(ItemStack first, ItemStack second, CallbackInfoReturnable<Boolean> cir) {
        if (AsyncMaps.pending(result)) cir.setReturnValue(false);
    }
}
