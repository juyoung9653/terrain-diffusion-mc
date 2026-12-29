package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.compat.snow.RestoredSurface;
import net.minecraft.server.level.WorldGenRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(WorldGenRegion.class)
public abstract class RestoredSurfaceMixin implements RestoredSurface.Holder {
    @Unique private RestoredSurface terrainDiffusion$surface;

    @Override public RestoredSurface terrainDiffusion$surface() {
        return terrainDiffusion$surface;
    }

    @Override public void terrainDiffusion$setSurface(RestoredSurface surface) {
        terrainDiffusion$surface = surface;
    }
}
