package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlacedFeature.class)
public abstract class HabitatSnowTraceMixin {
    @Inject(method = "placeWithBiomeCheck", at = @At("HEAD"))
    private void tdProbe$scheduled(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos,
                                   CallbackInfoReturnable<Boolean> callback) {
        if (!HabitatTrace.watches(pos.getX(), pos.getZ())) return;
        PlacedFeature placed = (PlacedFeature) (Object) this;
        if (placed.feature().value().feature() == Feature.FREEZE_TOP_LAYER)
            HabitatTrace.record(pos.getX(), pos.getY(), pos.getZ(), "snow.scheduled",
                    "key=" + level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getKey(placed));
    }
}
