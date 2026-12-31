package dev.juyoung.asyncmaps.mixin;

import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.trading.MerchantOffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

// Visible Traders' public getter returns a flattened copy. Failure must remove only
// our own entry from the real list without changing the number of locked ranks.
@Mixin(value = Villager.class, priority = 900)
public interface LockedOffersAccess {
    @Accessor(value = "visibleTraders_NeoForge$lockedOffers", remap = false)
    List<MerchantOffers> asyncMaps$locked();
}
