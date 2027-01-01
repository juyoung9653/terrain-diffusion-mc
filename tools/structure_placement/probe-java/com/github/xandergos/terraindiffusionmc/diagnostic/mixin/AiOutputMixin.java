package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import ai.onnxruntime.OrtEnvironment;
import com.github.xandergos.terraindiffusionmc.diagnostic.AiOutputCache;
import com.github.xandergos.terraindiffusionmc.pipeline.OnnxModel;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = OnnxModel.class, remap = false)
public abstract class AiOutputMixin {
    @Shadow @Final private String name;
    @Shadow @Final private String sourceDigest;
    @Shadow @Final private OrtEnvironment env;
    @Shadow private byte[] optimizedModelBytes;
    @Shadow private volatile boolean closed;
    @Shadow private static String sha256Hex(byte[] input) { throw new AssertionError(); }
    @Unique private String td$model;

    // The session can release these bytes immediately, or replace them on a failed load.
    @Inject(method = "usePreparedModel", at = @At("RETURN"))
    private void td$identifyModel(CallbackInfo ci) {
        td$model = name + "/" + sourceDigest + "/" + sha256Hex(optimizedModelBytes);
    }

    @WrapMethod(method = "runLocked", remap = false)
    private float[] td$prediction(Object[][] inputs, Operation<float[]> original) {
        String provider = OnnxModel.getResolvedInferenceProvider();
        // Offloaded models may not have selected a device yet. Let the first call bind it.
        String runtime = AiOutputCache.runtime(provider, env.getVersion());
        if (closed || runtime == null
                || ("decoder".equals(name) && !System.getProperty("td.inference.decoderGraphDll", "").isBlank())) {
            AiOutputCache.skip();
            return original.call((Object) inputs);
        }
        String model = td$model;
        byte[] key = AiOutputCache.key(model, runtime, inputs);
        float[] output = AiOutputCache.read(key);
        if (output != null) return output;
        output = original.call((Object) inputs);
        if (model.equals(td$model)) AiOutputCache.write(key, output);
        return output;
    }
}
