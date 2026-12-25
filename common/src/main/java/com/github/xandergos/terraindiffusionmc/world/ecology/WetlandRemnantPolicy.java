package com.github.xandergos.terraindiffusionmc.world.ecology;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Detached caps at the former wetland waterline. Never follows a bank beyond its owner chunk. */
final class WetlandRemnantPolicy {
    enum Cell { AIR, PLANT, CANE, SOIL, SOURCE, FLOW, FALLING, SOLID }

    interface Grid {
        int waterLevel(int x, int z);
        Cell cell(int x, int y, int z);
        boolean mud(int x, int y, int z);
        boolean generatedWetMudSlab(int x, int y, int z);
        void drainSlab(int x, int y, int z);
        boolean protectedAt(int x, int y, int z);
        boolean lowerRiver(int x, int y, int z, int maxDrop);
        boolean lowerBank(int x, int y, int z);
        boolean clear(int x, int y, int z);
    }

    private record Column(int x, int z) {}
    private static final int[][] SIDES = {{1,0}, {-1,0}, {0,1}, {0,-1}};

    private WetlandRemnantPolicy() {}

    static boolean clean(Grid grid, int startX, int startZ, int seaLevel) {
        boolean changed = false;
        // A cap can enclose a pair of perched sources. Check sources after removing the caps.
        List<Column> sources = new ArrayList<>();
        Set<Column> removedSoil = new HashSet<>();
        for (int z = startZ; z < startZ + 16; z++) for (int x = startX; x < startX + 16; x++) {
            int level = grid.waterLevel(x, z);
            if (level <= seaLevel) continue;
            // WetlandFluidPicker fills at most three cells, strictly below the exclusive level.
            int y = level - 1;
            Cell cell = grid.cell(x, y, z);
            if (cell != Cell.SOIL && cell != Cell.SOURCE || !unsupported(grid.cell(x, y - 1, z), cell)) continue;
            if (cell == Cell.SOURCE) sources.add(new Column(x, z));
            else changed |= removeGroup(grid, new Column(x, z), y, cell, removedSoil);
        }
        for (Column c : sources) {
            int y = grid.waterLevel(c.x, c.z) - 1;
            if (grid.cell(c.x, y, c.z) == Cell.SOURCE)
                changed |= removeGroup(grid, c, y, Cell.SOURCE, removedSoil);
        }
        // Only consider ledges directly exposed by this pass. An ordinary spring on a mud
        // shelf has the same support and drop, but no adjacent detached wetland caps.
        for (Column cap : removedSoil) {
            int y = grid.waterLevel(cap.x, cap.z) - 1;
            for (int[] side : SIDES) {
                int x = cap.x + side[0], z = cap.z + side[1];
                // The complete footprint must be known in this chunk, including all four sides.
                if (x <= startX || x >= startX + 15 || z <= startZ || z >= startZ + 15) continue;
                if (grid.cell(x, y, z) != Cell.SOURCE) continue;
                boolean slab = grid.generatedWetMudSlab(x, y - 1, z);
                if (strandedOnMud(grid, x, y, z, removedSoil, slab) && grid.clear(x, y, z)) {
                    // Terrain Slabs can waterlog a new bottom slab from the stranded source
                    // above even if this cell held dry grass. Keep the actual slab.
                    if (slab) grid.drainSlab(x, y - 1, z);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean strandedOnMud(Grid grid, int x, int y, int z, Set<Column> removedSoil, boolean slab) {
        if (grid.waterLevel(x, z) != y + 1 || grid.protectedAt(x, y, z)
                || grid.cell(x, y + 1, z) != Cell.AIR || !grid.mud(x, slab ? y - 2 : y - 1, z)
                || grid.protectedAt(x, y - 1, z)) return false;
        int drops = 0;
        for (int[] side : SIDES) {
            int sx = x + side[0], sz = z + side[1];
            Cell beside = grid.cell(sx, y, sz);
            // Before fluid ticks, an outward spill has no water at its destination yet.
            // Keep all adjoining sources, existing flows, banks and waterlogged blocks.
            if (beside != Cell.AIR && beside != Cell.PLANT || grid.cell(sx, y + 1, sz) != Cell.AIR
                    || grid.protectedAt(sx, y, sz) || grid.protectedAt(sx, y - 1, sz)) return false;
            if (grid.mud(sx, y - 1, sz)) continue;
            Cell gap = grid.cell(sx, y - 1, sz);
            if (gap != Cell.AIR && gap != Cell.PLANT || !grid.mud(sx, y - 2, sz)) return false;
            if (removedSoil.contains(new Column(sx, sz)) && grid.waterLevel(sx, sz) == y + 1) drops++;
        }
        return drops >= 2 && grid.lowerRiver(x, y, z, 4);
    }

    private static boolean unsupported(Cell below, Cell cap) {
        return below == Cell.AIR || below == Cell.PLANT || below == Cell.FALLING
                || cap == Cell.SOIL && below == Cell.FLOW;
    }

    private static boolean removeGroup(Grid grid, Column first, int y, Cell kind, Set<Column> removedSoil) {
        int limit = kind == Cell.SOIL ? 8 : 2;
        List<Column> group = new ArrayList<>(limit);
        int[] tops = new int[limit];
        group.add(first);
        for (int i = 0; i < group.size(); i++) {
            Column c = group.get(i);
            if (grid.waterLevel(c.x, c.z) != y + 1 || !unsupported(grid.cell(c.x, y - 1, c.z), kind)
                    || grid.protectedAt(c.x, y, c.z)) return false;
            int top = y;
            Cell above = grid.cell(c.x, y + 1, c.z);
            if (kind == Cell.SOIL && (above == Cell.PLANT || above == Cell.CANE)) {
                top++;
                while (top < y + 3 && grid.cell(c.x, top + 1, c.z) == above) top++;
                for (int h = y + 1; h <= top; h++) if (grid.protectedAt(c.x, h, c.z)) return false;
            }
            if (grid.cell(c.x, top + 1, c.z) != Cell.AIR) return false;
            tops[i] = top;
            for (int[] side : SIDES) {
                int x = c.x + side[0], z = c.z + side[1];
                if ((x >> 4) != (first.x >> 4) || (z >> 4) != (first.z >> 4)) {
                    // A neighbour may still be at CARVERS. Use only the original water table
                    // and the immutable plan for the adjoining bank, never its live blocks.
                    boolean wet = grid.waterLevel(x, z) == y + 1;
                    if (kind == Cell.SOURCE) {
                        if (!wet || !unsupported(grid.cell(c.x, y - 2, c.z), kind)) return false;
                    } else if (!wet && !grid.lowerBank(x, y, z)) return false;
                    continue;
                }
                Cell sideCell = grid.cell(x, y, z);
                if (sideCell == kind) {
                    Column next = new Column(x, z);
                    if (!group.contains(next)) {
                        if (group.size() == limit) return false;
                        group.add(next);
                    }
                } else if (sideCell == Cell.SOLID || sideCell == Cell.SOIL || sideCell == Cell.CANE
                        || kind == Cell.SOURCE && (sideCell == Cell.FALLING
                        || grid.cell(x, y + 1, z) != Cell.AIR)) {
                    return false;
                }
            }
        }
        if (group.stream().noneMatch(c -> grid.lowerRiver(c.x, y, c.z, 8))) return false;
        boolean changed = false;
        for (int i = 0; i < group.size(); i++) {
            Column c = group.get(i);
            // Only remove vegetation rooted on the discarded soil, never the plants below it.
            for (int h = tops[i]; h > y; h--) changed |= grid.clear(c.x, h, c.z);
            if (grid.clear(c.x, y, c.z)) {
                changed = true;
                if (kind == Cell.SOIL) removedSoil.add(c);
            }
        }
        return changed;
    }
}
