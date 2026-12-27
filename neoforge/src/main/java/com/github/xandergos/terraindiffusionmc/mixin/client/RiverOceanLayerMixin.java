package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.RiverOcean;
import com.github.xandergos.terraindiffusionmc.client.RiverOceanMesh;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Pseudo
@Mixin(targets = "net.diebuddies.physics.ocean.OceanLayer", remap = false)
public abstract class RiverOceanLayerMixin implements RiverOceanMesh.Surface {
    @Shadow public abstract short getLayerPosY();
    @Shadow public abstract int getOcean(int x, int z);
    @Shadow public abstract boolean isWaterlogged(int x, int z);
    @Shadow public abstract void causeLayerUpdate(int x, int z);
    @Unique private RiverOcean.Processor terrainDiffusion$processor;
    @Unique private RiverOceanMesh terrainDiffusion$active;
    @Unique private int terrainDiffusion$reported;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void terrainDiffusion$bind(@Coerce Object processor, short y, CallbackInfo ci) {
        if (processor instanceof RiverOcean.Processor p && p.terrainDiffusion$riverOcean() != null)
            terrainDiffusion$processor = p;
    }

    @Override public boolean terrainDiffusion$hasWater(int x, int z) {
        return getOcean(x, z) != 0 && !isWaterlogged(x, z);
    }
    @Override public void terrainDiffusion$refresh(int x, int z) { causeLayerUpdate(x, z); }

    // v188k constructs the CPU texture immediately before emitting the affected GPU meshes.
    // Its measured depths, light, water membership and conservative mesh bounds stay native.
    @ModifyArgs(method = "generateMesh()Lnet/diebuddies/physics/ocean/OceanSurface;",
            at = @At(value = "INVOKE", target = "Lnet/diebuddies/physics/ocean/OceanSurface;<init>([BIIIILnet/diebuddies/physics/ocean/ProxyOceanLayer;)V"))
    private void terrainDiffusion$prepare(Args args) {
        if (terrainDiffusion$processor == null) return;
        var mesh = terrainDiffusion$processor.terrainDiffusion$riverMesh();
        var river = terrainDiffusion$processor.terrainDiffusion$riverOcean();
        terrainDiffusion$active = mesh.prepare(river.chunks, this, getLayerPosY(), args.get(0),
                args.get(1), args.get(2), args.get(3), args.get(4)) ? mesh : null;
    }

    @ModifyReturnValue(method = "calculateVertexWaviness", at = @At("RETURN"))
    private float terrainDiffusion$vertex(float value, @Local(argsOnly = true, ordinal = 0) int x,
                                           @Local(argsOnly = true, ordinal = 1) int z) {
        return terrainDiffusion$active == null ? value : terrainDiffusion$active.vertex(value, x, z);
    }

    @Inject(method = "generateMesh()Lnet/diebuddies/physics/ocean/OceanSurface;", at = @At("RETURN"))
    private void terrainDiffusion$finish(CallbackInfoReturnable<Object> cir) {
        var mesh = terrainDiffusion$active;
        terrainDiffusion$active = null;
        if (mesh == null || mesh.samples == 0 || terrainDiffusion$reported >= 2) return;
        terrainDiffusion$reported++;
        LoggerFactory.getLogger("terrain-diffusion-mc").info(
                "TD river Physics mesh y={} vertexWrites={} meanFactor={} -> {} maxFactor={} -> {}",
                getLayerPosY(), mesh.samples, mesh.before / mesh.samples, mesh.after / mesh.samples,
                mesh.maxBefore, mesh.maxAfter);
    }
}
