package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.greeneries.GreeneriesPlacementGuard;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.feature.BlockColumnFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.BlockColumnConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Vanilla cactus and sugar cane use a single constant layer. Reject the entire stem at its base. */
@Mixin(BlockColumnFeature.class)
public abstract class NativePlantColumnFeatureMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void terrainDiffusion$checkStem(FeaturePlaceContext<BlockColumnConfiguration> context,
                                             CallbackInfoReturnable<Boolean> callback) {
        if (!(context.level() instanceof WorldGenRegion region)) return;
        var layers = context.config().layers();
        if (layers.size() != 1 || layers.getFirst().state().getClass() != SimpleStateProvider.class) return;
        // SimpleStateProvider returns its stored block without drawing from the feature's random source.
        var state = layers.getFirst().state().getState(context.random(), context.origin());
        if ((state.is(Blocks.SUGAR_CANE) || state.is(Blocks.CACTUS))
                && !GreeneriesPlacementGuard.allowsHabitat(region, context.origin(), state)) {
            callback.setReturnValue(false);
        }
    }
}
