package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.geology.SpringOutlet;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.SpringFeature;
import net.minecraft.world.level.levelgen.feature.configurations.SpringConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpringFeature.class)
public abstract class NaturalSpringMixin {
    // Vanilla has already checked the source, roof, host and exits at this point.
    @Inject(method = "place", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/WorldGenLevel;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
            cancellable = true)
    private void terrainDiffusion$dryCliff(FeaturePlaceContext<SpringConfiguration> context,
                                            CallbackInfoReturnable<Boolean> result) {
        if (!(context.level() instanceof WorldGenRegion level) || !context.config().state.is(FluidTags.WATER)
                || !Realism.enabled(context.chunkGenerator())) return;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            var outlet = context.origin().relative(side);
            if (!level.isEmptyBlock(outlet)) continue;
            int x = outlet.getX(), z = outlet.getZ();
            // A cave roof raises both maps above the outlet. A wet landing separates them.
            if (SpringOutlet.suppress(outlet.getY(), level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z),
                    level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z))) {
                result.setReturnValue(false);
                return;
            }
        }
    }
}
