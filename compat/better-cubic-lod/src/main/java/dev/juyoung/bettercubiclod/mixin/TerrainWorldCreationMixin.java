package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.juyoung.bettercubiclod.CubicConfig;
import dev.juyoung.bettercubiclod.TerrainDimensions;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CreateWorldScreen.class)
abstract class TerrainWorldCreationMixin {
    @Shadow private boolean recreated;

    // Wait for TD's customization screen to finish choosing the scale and biome profile.
    @ModifyExpressionValue(method = "onCreate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/WorldCreationContext;selectedDimensions()Lnet/minecraft/world/level/levelgen/WorldDimensions;"))
    private WorldDimensions bettercubiclod$useTerrainCubes(WorldDimensions original) {
        if (recreated || !CubicConfig.defaultCubic()) return original;
        var context = ((CreateWorldScreen) (Object) this).getUiState().getSettings();
        return TerrainDimensions.forNewWorld(original, context.worldgenLoadContext());
    }
}
