package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.CubicViewIndex;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView", remap = false)
abstract class CubicViewBoundsMixin implements CubicViewIndex.Bounds {
    // Existing public bound accessors implement this interface.
}
