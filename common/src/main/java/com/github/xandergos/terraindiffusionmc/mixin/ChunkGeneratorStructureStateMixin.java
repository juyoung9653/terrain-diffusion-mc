package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.RingBiomeSourcePolicy;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import com.github.xandergos.terraindiffusionmc.world.structure.UnifiedVillageSets;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureRiverView;
import com.github.xandergos.terraindiffusionmc.world.structure.LushCaveRuinsCompatibility;
import com.github.xandergos.terraindiffusionmc.world.structure.InstanceStructureCompatibility;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.List;
import java.util.Map;

import java.util.function.Predicate;

@Mixin(ChunkGeneratorStructureState.class)
public class ChunkGeneratorStructureStateMixin implements com.github.xandergos.terraindiffusionmc.world.structure.ScaledStructureState {
    @Shadow @Final private BiomeSource biomeSource;
    @Shadow @Final @Mutable private List<Holder<StructureSet>> possibleStructureSets;
    @Shadow @Final private Map<Structure, List<StructurePlacement>> placementsForStructure;
    @org.spongepowered.asm.mixin.Unique
    private Map<StructureSet, StructurePlacement> terrainDiffusion$scaled = Map.of();
    @org.spongepowered.asm.mixin.Unique
    private com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan terrainDiffusion$rivers =
            com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan.EMPTY;
    @org.spongepowered.asm.mixin.Unique
    private volatile StructureRiverView terrainDiffusion$surfaceRivers;

    @Override
    public void terrainDiffusion$bindSurfaceRivers(StructureRiverView rivers) {
        terrainDiffusion$surfaceRivers = rivers;
    }

    @Override
    public StructureRiverView terrainDiffusion$surfaceRivers() {
        return terrainDiffusion$surfaceRivers;
    }

    @Override
    public com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan terrainDiffusion$riverPlan() {
        return terrainDiffusion$rivers;
    }

    @Override
    public void terrainDiffusion$bindSpacing(int worldScale, com.github.xandergos.terraindiffusionmc.world.structure.SettlementRiverPlan riverPlan) {
        terrainDiffusion$rivers = riverPlan;
        if (worldScale == 2 || !terrainDiffusion$scaled.isEmpty()) return;
        var scaled = new java.util.IdentityHashMap<StructureSet, StructurePlacement>();
        var sets = new java.util.ArrayList<Holder<StructureSet>>(possibleStructureSets.size());
        for (var original : possibleStructureSets) {
            var replacement = UnifiedVillageSets.scaleSpacing(original, worldScale);
            sets.add(replacement);
            if (replacement != original) scaled.put(original.value(), replacement.value().placement());
        }
        if (scaled.isEmpty()) return;
        terrainDiffusion$scaled = scaled;
        possibleStructureSets = List.copyOf(sets);
        terrainDiffusion$includeHistoricalPlacements();
    }

    // Maps and /locate must still find valid starts recorded on the previous spacing grid.
    @org.spongepowered.asm.mixin.Unique
    private void terrainDiffusion$includeHistoricalPlacements() {
        terrainDiffusion$scaled.forEach((original, current) -> original.structures().forEach(entry -> {
            var placements = placementsForStructure.get(entry.structure().value());
            if (placements != null) {
                if (!placements.contains(current)) placements.add(current);
                if (!placements.contains(original.placement())) placements.add(original.placement());
            }
        }));
    }

    @Redirect(method="hasStructureChunkInRange", at=@At(value="INVOKE", target=
            "Lnet/minecraft/world/level/levelgen/structure/StructureSet;placement()Lnet/minecraft/world/level/levelgen/structure/placement/StructurePlacement;"))
    private StructurePlacement terrainDiffusion$exclusionPlacement(StructureSet original) {
        return terrainDiffusion$scaled.getOrDefault(original, original.placement());
    }

    @Inject(method="hasBiomesForStructureSet", at=@At("RETURN"), cancellable=true, require=1)
    private static void terrainDiffusion$lushRuinsSet(StructureSet set, BiomeSource source,
                                                      CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue() && (LushCaveRuinsCompatibility.retainsSet(set, source)
                || InstanceStructureCompatibility.retainsSet(set, source)))
            cir.setReturnValue(true);
    }

    @Inject(method="generatePositions", at=@At("TAIL"), require=1)
    private void terrainDiffusion$lushRuinsPlacements(CallbackInfo ci) {
        LushCaveRuinsCompatibility.addPlacements(biomeSource, possibleStructureSets, placementsForStructure);
        InstanceStructureCompatibility.addPlacements(biomeSource, possibleStructureSets, placementsForStructure);
        terrainDiffusion$includeHistoricalPlacements();
    }

    @Inject(method="<init>",at=@At("RETURN"))
    private void terrainDiffusion$unifiedVillages(CallbackInfo ci) {
        possibleStructureSets=UnifiedVillageSets.rewrite(biomeSource,possibleStructureSets);
    }

    // The invocation lives in an async synthetic lambda. Match its unique callsite
    // rather than a lambda name that changes between Mojang and Fabric mappings.
    @Redirect(method = "*", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/biome/BiomeSource;findBiomeHorizontal(IIIILjava/util/function/Predicate;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/biome/Climate$Sampler;)Lcom/mojang/datafixers/util/Pair;"), require = 1, allow = 1)
    private Pair<BlockPos, Holder<Biome>> terrainDiffusion$findRingBiome(BiomeSource source,
            int x, int y, int z, int radius, Predicate<Holder<Biome>> preferred,
            RandomSource random, Climate.Sampler sampler) {
        if (RingBiomeSourcePolicy.skipRelocation(source)) {
            // Null retains the original ring position in Minecraft's caller. Do
            // not query terrain here: even bounded searches generate distant AI
            // terrain during world startup. Ordinary biome searches bypass this
            // callsite and remain available, including /locate biome.
            return null;
        }
        return source.findBiomeHorizontal(x, y, z, radius, preferred, random, sampler);
    }
}
