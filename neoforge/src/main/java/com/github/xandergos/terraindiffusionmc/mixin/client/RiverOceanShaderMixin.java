package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.RiverCrest;
import com.github.xandergos.terraindiffusionmc.client.RiverOceanShader;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/** Physics Mod fills both stages after the Iris constructor, just before requireValid(). */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.programs.ProgramSource", remap = false)
abstract class RiverOceanShaderMixin {
    @Inject(method = "requireValid()Ljava/util/Optional;", at = @At("RETURN"), cancellable = true, require = 0)
    private void terrainDiffusion$riverShader(CallbackInfoReturnable<Optional<Object>> cir) {
        if (!RiverCrest.ENABLED || cir.getReturnValue().isEmpty()) return;
        try {
            Object program = RiverOceanShader.adapt(this);
            if (program != this) {
                cir.setReturnValue(Optional.of(program));
                LoggerFactory.getLogger(RiverOceanShader.class).info("TD downstream river shader prepared");
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unsupported) {
            LoggerFactory.getLogger(RiverOceanShader.class).warn("TD river shader skipped, preserving Iris program", unsupported);
        }
    }
}
