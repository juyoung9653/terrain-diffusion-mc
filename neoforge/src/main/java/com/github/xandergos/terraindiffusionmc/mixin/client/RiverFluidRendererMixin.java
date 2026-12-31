package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.ClientRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.client.RiverCrest;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Change only the sprite/UV choice. Physics Mod separately tests getFlow to own still water. */
@Pseudo
@Mixin(targets = {
        "net.minecraft.client.renderer.block.LiquidBlockRenderer",
        "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer"
}, remap = false)
public abstract class RiverFluidRendererMixin {
    // In both renderers the first BlockPos is absolute. Sodium's second one is region-relative.
    @ModifyExpressionValue(method = {"tesselate", "render"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;getFlow(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;"),
            require = 0, remap = false)
    private Vec3 terrainDiffusion$surfaceFlow(Vec3 vanilla, @Local(argsOnly = true) BlockState state,
                                            @Local(argsOnly = true, ordinal = 0) BlockPos pos) {
        if (!RiverCrest.ENABLED || !SurfaceRiverCurrents.carriesWater(state)) return vanilla;
        var current = ClientRiverCurrents.get(pos);
        if (current == null || current.waterY() != pos.getY()) return vanilla;
        return new Vec3(current.flowX(), vanilla.y, current.flowZ());
    }
}
