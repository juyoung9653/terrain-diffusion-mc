package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;

/** Read-only v3 plan for one world. Lookups run only during STRUCTURE_STARTS. */
public interface StructureRiverView {
    record Bank(double distance, int waterY) { }

    Bank NO_BANK = new Bank(Double.POSITIVE_INFINITY, Integer.MIN_VALUE);

    default boolean realisticSettlements() { return false; }
    boolean touchesChunk(int chunkX, int chunkZ);
    RiverGeometry.Column column(int x, int z);
    Bank bank(int x, int z);
    int ground(int x, int z);
}
