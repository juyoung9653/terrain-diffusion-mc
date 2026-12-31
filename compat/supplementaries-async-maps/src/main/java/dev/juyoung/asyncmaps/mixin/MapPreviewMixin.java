package dev.juyoung.asyncmaps.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.juyoung.asyncmaps.MapPreview;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MapItem.class)
abstract class MapPreviewMixin {
    @WrapOperation(method = "renderBiomePreviewMap", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getBiome(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;"))
    private static Holder<Biome> asyncMaps$sample(ServerLevel level, BlockPos pos, Operation<Holder<Biome>> original) {
        MapPreview preview = MapPreview.current();
        return preview == null ? original.call(level, pos) : preview.at(pos);
    }
}
