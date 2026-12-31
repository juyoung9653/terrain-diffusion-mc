package dev.juyoung.bettercubiclod.mixin;

import dev.juyoung.bettercubiclod.CubicConfig;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.fml.ModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(CreateWorldScreen.class)
abstract class CreateWorldScreenMixin {
    // openFresh runs once per new world. Re-create, returning from other screens and resizing skip it.
    @ModifyArg(method = "openFresh", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"), index = 0)
    private static Screen bettercubiclod$selectDefault(Screen screen) {
        if (!(screen instanceof CreateWorldScreen create) || !CubicConfig.defaultCubic()
                || !ModList.get().isLoaded("terrain_diffusion_mc")) return screen;

        var state = create.getUiState();
        var selected = state.getWorldType().preset();
        if (selected == null || !selected.is(WorldPresets.NORMAL)) return screen;

        var terrain = ResourceKey.create(Registries.WORLD_PRESET,
                ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "terrain_diffusion"));
        state.getNormalPresetList().stream()
                .filter(entry -> entry.preset() != null && entry.preset().is(terrain))
                .findFirst().ifPresent(state::setWorldType);
        return screen;
    }
}
