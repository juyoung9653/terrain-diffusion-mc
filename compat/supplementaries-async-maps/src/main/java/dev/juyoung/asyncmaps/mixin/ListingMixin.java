package dev.juyoung.asyncmaps.mixin;

import dev.juyoung.asyncmaps.AsyncMaps;
import net.mehvahdjukaar.supplementaries.common.entities.trades.RandomAdventurerMapListing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = RandomAdventurerMapListing.class, remap = false)
abstract class ListingMixin {
    // Let Supplementaries roll its own price and construct the ordinary trade.
    @Redirect(method = "getOffer", at = @At(value = "INVOKE", target =
            "Lnet/mehvahdjukaar/supplementaries/common/entities/trades/AdventurerMapsHandler;createMapOrQuill(" +
            "Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/HolderSet;" +
            "IZILnet/minecraft/resources/ResourceLocation;Ljava/lang/String;IZ)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack asyncMaps$defer(ServerLevel level, BlockPos origin, HolderSet<Structure> structures,
            int radius, boolean unexplored, int zoom, ResourceLocation icon, String name, int tint, boolean quill,
            Entity entity, RandomSource random) {
        return AsyncMaps.prepare(entity, level, origin, structures, radius, unexplored, zoom, icon, name, tint, quill);
    }

    @Inject(method = "getOffer", at = @At("RETURN"))
    private void asyncMaps$queue(Entity entity, RandomSource random, CallbackInfoReturnable<MerchantOffer> cir) {
        if (cir.getReturnValue() != null) AsyncMaps.enqueue(entity, cir.getReturnValue());
    }
}
