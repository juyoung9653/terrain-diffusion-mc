package dev.juyoung.asyncmaps.mixin;

import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.item.trading.MerchantOffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractVillager.class)
public interface VillagerAccess {
    // getOffers() would generate a fresh list after a profession change.
    @Accessor("offers") MerchantOffers asyncMaps$offers();
}
