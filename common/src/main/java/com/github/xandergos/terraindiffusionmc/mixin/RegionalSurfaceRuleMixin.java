package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.RegionalSurfaceRules;
import com.github.xandergos.terraindiffusionmc.world.RegionalSurfaceSystem;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(SurfaceSystem.class)
public abstract class RegionalSurfaceRuleMixin implements RegionalSurfaceSystem {
    @Unique private volatile RegionalSurfaceRules.Binding terrainDiffusion$regionalRule;
    @Unique private volatile TerrainDiffusionBiomeSource terrainDiffusion$regionalSource;

    @Override
    public void terrainDiffusion$bindRegionalSource(TerrainDiffusionBiomeSource source) {
        terrainDiffusion$regionalSource = source.hasRegionalModBiomes() ? source : null;
        terrainDiffusion$regionalRule = null;
    }

    @ModifyVariable(method = "buildSurface(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/core/Registry;ZLnet/minecraft/world/level/levelgen/WorldGenerationContext;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1, allow = 1)
    private SurfaceRules.RuleSource terrainDiffusion$regionalFloor(SurfaceRules.RuleSource base) {
        var td = terrainDiffusion$regionalSource;
        if (td == null) return base;
        var maple = td.regionalMapleFloor();
        var cached = terrainDiffusion$regionalRule;
        if (cached == null || cached.base() != base || cached.maple() != maple) {
            cached = new RegionalSurfaceRules.Binding(base, maple, RegionalSurfaceRules.compose(base, maple));
            terrainDiffusion$regionalRule = cached;
        }
        return cached.combined();
    }
}
