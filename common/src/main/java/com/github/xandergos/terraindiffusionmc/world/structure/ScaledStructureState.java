package com.github.xandergos.terraindiffusionmc.world.structure;

/** Bound during Overworld load, before any new structure starts. */
public interface ScaledStructureState {
    void terrainDiffusion$bindSpacing(int worldScale, SettlementRiverPlan riverPlan);
    SettlementRiverPlan terrainDiffusion$riverPlan();
    void terrainDiffusion$bindSurfaceRivers(StructureRiverView rivers);
    StructureRiverView terrainDiffusion$surfaceRivers();
}
