package com.github.xandergos.terraindiffusionmc.world.ecology;

import java.util.Map;

/** Vanilla 1.21.1 disk placements after eco_surface and before eco_trees.
 * In the independent palette the step-6 union includes ore_copper_large
 * (dripstone caves) and ore_clay (lush caves) before the three disks. */
enum SedimentDisks {
    SAND("sand", 28, 3, 6, 2),
    CLAY("clay", 29, 1, 3, 1),
    GRAVEL("gravel", 30, 1, 5, 2);

    private final String block;
    private final int index, count, maxRadius, halfHeight;

    SedimentDisks(String block, int index, int count, int maxRadius, int halfHeight) {
        this.block = block;
        this.index = index;
        this.count = count;
        this.maxRadius = maxRadius;
        this.halfHeight = halfHeight;
    }

    static void apply(SeedBlocks w, byte[] volume, Map<String, Integer> palette) {
        if (!palette.containsKey("water")) return;
        int dirt = palette.getOrDefault("dirt", -1), turf = palette.getOrDefault("grass_block", -1);
        for (int z = Math.floorDiv(w.z0, 16)*16; z < w.z0+w.n; z += 16)
            for (int x = Math.floorDiv(w.x0, 16)*16; x < w.x0+w.n; x += 16)
                for (var disk : values()) disk.place(w, volume, palette, x, z, dirt, turf);
    }

    private void place(SeedBlocks w, byte[] volume, Map<String, Integer> palette,
                       int x, int z, int dirt, int turf) {
        int n = w.n, area = n*n;
        var rng = new PlacementRandom(w.seed, x, z, 6, index);
        for (int i = 0; i < count; i++) {
            int u = x - w.x0 + rng.nextInt(16), v = z - w.z0 + rng.nextInt(16);
            if (u < 0 || u >= n || v < 0 || v >= n) continue;
            var cell = w.cells[v*n+u];
            // OCEAN_FLOOR_WG selects the first block above the bed. Radius
            // consumes a draw only after both the water and biome filters pass.
            if (cell.water() == SeedBlocks.DRY || cell.wetlandDisk() && this != CLAY) continue;
            int y = cell.ground() - SeedBlocks.LOW + 1;
            int radius = 2 + rng.nextInt(maxRadius - 1);
            for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                if (dx*dx + dz*dz > radius*radius || u+dx < 0 || u+dx >= n || v+dz < 0 || v+dz >= n) continue;
                int column = (v+dz)*n + u+dx;
                for (int row = Math.min(y+halfHeight, volume.length/area-1); row >= y-halfHeight; row--) {
                    int pos = row*area + column;
                    int current = Byte.toUnsignedInt(volume[pos]);
                    if (current != dirt && (this == CLAY || current != turf)) continue;
                    String target = this == SAND && volume[pos-area] == 0 ? "sandstone" : block;
                    volume[pos] = palette.computeIfAbsent(target, key -> palette.size()).byteValue();
                }
            }
        }
    }
}
