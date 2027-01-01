package com.github.xandergos.terraindiffusionmc.world.structure;

import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Bound during Overworld load, before any new structure starts. */
public interface ScaledStructureState {
    Map<Structure, Set<Holder<Biome>>> terrainDiffusion$structureBiomes();

    static Set<Holder<Biome>> destinations(Object state, Structure structure) {
        return state instanceof ScaledStructureState td
                ? td.terrainDiffusion$structureBiomes().getOrDefault(structure, Set.of()) : Set.of();
    }

    void terrainDiffusion$bindSpacing(int worldScale, SettlementRiverPlan riverPlan);
    SettlementRiverPlan terrainDiffusion$riverPlan();
}
