package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.RiverCrest;
import com.github.xandergos.terraindiffusionmc.client.RiverOcean;
import com.github.xandergos.terraindiffusionmc.client.RiverOceanMesh;
import it.unimi.dsi.fastutil.shorts.Short2ObjectMap;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.diebuddies.physics.ocean.OceanProcessor", remap = false)
public abstract class RiverOceanProcessorMixin implements RiverOcean.Processor {
    @Shadow public abstract void queueEvent(Runnable task);
    @Shadow public abstract Short2ObjectMap<?> getOceanLayers();
    @Unique private RiverOcean terrainDiffusion$river;
    @Unique private final RiverOceanMesh terrainDiffusion$mesh = new RiverOceanMesh();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void terrainDiffusion$bind(@Coerce Object world, int min, int max, Vector4f bounds, CallbackInfo ci) {
        if (RiverCrest.ENABLED) terrainDiffusion$river = RiverOcean.attach(world, this);
    }

    @Override public RiverOcean terrainDiffusion$riverOcean() { return terrainDiffusion$river; }
    @Override public RiverOceanMesh terrainDiffusion$riverMesh() { return terrainDiffusion$mesh; }

    @Override public void terrainDiffusion$changed(int x, int z, int[] cells) {
        queueEvent(() -> {
            // A marker may arrive after the original mesh was uploaded. Never create missing layers.
            for (var entry : getOceanLayers().short2ObjectEntrySet()) {
                if (!(entry.getValue() instanceof RiverOceanMesh.Surface surface)) continue;
                int y = entry.getShortKey();
                for (int i = 0; i < cells.length; i++) {
                    if (cells[i] == 0 || cells[i] >> 16 != y) continue;
                    if (!surface.terrainDiffusion$hasWater(x + (i & 15), z + (i >> 4))) continue;
                    surface.terrainDiffusion$refresh(x + 8, z + 8);
                    break;
                }
            }
        });
    }
}
