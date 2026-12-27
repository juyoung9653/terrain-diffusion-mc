package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.ecology.WildlifeHabitat;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpawnPlacements.class)
public abstract class WildlifeHabitatMixin {
    @Inject(method = "checkSpawnRules", at = @At("RETURN"), cancellable = true, require = 1)
    private static void terrainDiffusion$animalHabitat(EntityType<?> type, ServerLevelAccessor level,
            MobSpawnType reason, BlockPos pos, RandomSource random, CallbackInfoReturnable<Boolean> result) {
        if ((reason == MobSpawnType.NATURAL || reason == MobSpawnType.CHUNK_GENERATION)
                && result.getReturnValueZ() && level instanceof WorldGenLevel world
                && !WildlifeHabitat.allows(type, world, pos)) result.setReturnValue(false);
    }
}
