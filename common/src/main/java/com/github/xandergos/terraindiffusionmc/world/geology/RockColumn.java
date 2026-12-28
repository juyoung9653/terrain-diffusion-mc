package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.pipeline.RegionalStrata;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Folded upper units shared by cliff faces, the solid roof and buried ore hosts.
 * Horizontal coordinates use the same native grid as erosion. No per-voxel noise. */
public final class RockColumn {
    private final float datum, perBlock, resistance;
    private final long seed;
    private final int base;
    private final RegionalStrata regional;

    public RockColumn(long seed, int x, int z, int scale, float metresPerBlock, int minY) {
        this(seed, x, z, scale, metresPerBlock, minY, false);
    }

    public RockColumn(long seed, int x, int z, int scale, float metresPerBlock, int minY, boolean regionalStrata) {
        int nx = Math.floorDiv(x, scale), nz = Math.floorDiv(z, scale);
        this.seed = seed;
        regional = regionalStrata ? RegionalStrata.at(seed, nx, nz) : null;
        int limit = 10 * (minY == -64 ? 1 : scale);
        if (regional != null) {
            perBlock = metresPerBlock;
            datum = resistance = 0;
            base = SEA_LEVEL - Math.clamp(Math.round((245 + 190 * (regional.strength(-245) - .5f))
                    / metresPerBlock), 2, limit);
            return;
        }
        // layerCoordinate is affine in elevation. Measure the spacing once per column.
        datum = RealisticTerrain.layerCoordinate(seed, nx, nz, 0);
        perBlock = (RealisticTerrain.layerCoordinate(seed, nx, nz, 4096) - datum) * (metresPerBlock / 4096);
        // Quarter phase removes the cyclic hard/soft term and leaves regional resistance.
        resistance = RealisticTerrain.hardness(seed, nx, nz, .25f);
        // Follow a folded contact below sea level. Stop above deep alteration zones even
        // in the compact -64 world, whose basement is compressed independently of scale.
        base = SEA_LEVEL - Math.clamp(Math.round((2 + datum) / perBlock), 2, limit);
    }

    public int base() { return base; }

    /** Profile 5 weathering samples the same interval centre as the visible block. */
    public float regionalStrength(int y) {
        return regional.strength((y - (SEA_LEVEL - 1) + .5f) * perBlock);
    }

    /** A zero host delegates the lower sequence to the existing basement model. */
    public int host(int y) {
        if (y < base) return 0;
        if (regional != null) return switch (regional.rock((y - (SEA_LEVEL - 1) + .5f) * perBlock)) {
            case TUFF -> ROCK_TUFF;
            case STONE -> ROCK_STONE;
            case ANDESITE -> ANDESITE;
            case GRANITE -> ROCK_GRANITE;
        };
        // TD heights are exclusive boundaries. Sample at the centre of the elevation
        // interval that would expose this block at y = 62 + floor(metres / resolution).
        float layer = datum + (y - (SEA_LEVEL - 1) + .5f) * perBlock;
        int bed = (int) Math.floor(layer);
        // Offset each three-bed contact by up to one bed. The offsets depend only on
        // stratigraphic depth, so a unit stays continuous across slopes and chunk edges.
        int unit = Math.floorDiv(bed, 3);
        if (bed == 3 * unit && mix(unit) < 0) unit--;
        long bits = mix(unit + 0x151);
        float facies = .18f + resistance * .72f + ((bits >>> 40) * 0x1.0p-24f - .5f) * .8f;
        // Keep the exposed succession within the base-stone palette used by river and ore features.
        if (facies < .32f) return ROCK_TUFF;
        if (facies < .59f) return ROCK_STONE;
        if (facies < 1.13f) return ANDESITE;
        return ROCK_GRANITE;
    }

    private long mix(int unit) {
        long h = seed + 0x9e3779b97f4a7c15L * unit;
        h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L;
        return h ^ h >>> 27;
    }
}
