package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.fallingcloud.bettercubicchunks.core.CubicDimensions;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.ishland.c2me.rewrites.chunksystem.common.statuses.ServerBlockTicking", remap = false)
abstract class C2meFluidFilterMixin {
    @Unique private static final ShortList[] bettercubiclod$noFiltering = new ShortList[0];

    // CubeApplier may drain the same list on the server thread. Only skip C2ME's
    // optional worker-side pruning. Neither the chunk nor its pending ticks change.
    @WrapOperation(method = "filterFluidTicks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/LevelChunk;getPostProcessing()[Lit/unimi/dsi/fastutil/shorts/ShortList;"))
    private static ShortList[] bettercubiclod$filterOnlyColumns(LevelChunk chunk, Operation<ShortList[]> original) {
        return CubicDimensions.isCubic(chunk.getLevel()) ? bettercubiclod$noFiltering : original.call(chunk);
    }
}
