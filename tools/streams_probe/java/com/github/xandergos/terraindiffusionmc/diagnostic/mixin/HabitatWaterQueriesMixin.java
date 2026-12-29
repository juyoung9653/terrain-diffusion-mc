package com.github.xandergos.terraindiffusionmc.diagnostic.mixin;

import com.github.xandergos.terraindiffusionmc.diagnostic.HabitatWaterQueries;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = NaturalEcology.PlannedWaterLevels.class, remap = false)
public abstract class HabitatWaterQueriesMixin implements HabitatWaterQueries {
    @Unique private boolean tdProbe$watched;
    @Unique private int tdProbe$queries;

    @Override public void tdProbe$watchWaterQueries() {
        tdProbe$watched = true;
    }

    @Override public int tdProbe$waterQueries() {
        return tdProbe$watched ? tdProbe$queries : -1;
    }

    // Count local, nearestLevel and the WetlandSearch method reference at the same boundary.
    @Inject(method = "levelAt(II)I", at = @At("HEAD"))
    private void tdProbe$levelAt(int x, int z, CallbackInfoReturnable<Integer> callback) {
        if (tdProbe$watched) tdProbe$queries++;
    }
}
