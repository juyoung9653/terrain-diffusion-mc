package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/**
 * The quart biome describes a volume of rock, not a claim that a passage exists.
 * Sample the host and confined water head without requesting terrain or populating
 * the passage cache. Lake recharge and the exposure test run later, during carving.
 */
public final class CaveEcology {
    public enum Habitat { STONE, ICE, EVAPORITE, SULFUR, FUNGAL, AQUIFER, LUSH, DRIPSTONE, DEEP_DARK }

    private final float resolution;
    private final boolean regionalStrata;
    private final boolean dryBasement;
    // One 4x4 quart footprint, private to a sampling thread. Minecraft revisits
    // these columns at every altitude. Never retain a source, tile or world.
    private final Site[] sites = new Site[16];
    private GeologyModel model;
    private long seed;
    private int scale, minY;

    public CaveEcology(float resolution) { this(resolution, false); }

    public CaveEcology(float resolution, boolean regionalStrata) {
        this(resolution, regionalStrata, false);
    }

    public CaveEcology(float resolution, boolean regionalStrata, boolean dryBasement) {
        this.resolution = resolution;
        this.regionalStrata = regionalStrata;
        this.dryBasement = dryBasement;
    }

    public Habitat select(long seed, int x, int y, int z, int scale, int minY, int groundY,
                          float temperature, float moisture, float slope, short metres) {
        if (groundY - y <= MIN_ROOF || y < minY) return null;
        if (model == null || this.seed != seed || this.scale != scale || this.minY != minY) {
            this.model = GeologyModel.realistic(seed, minY, scale);
            this.seed = seed;
            this.scale = scale;
            this.minY = minY;
            java.util.Arrays.fill(sites, null);
        }
        int i = (z & 12) | ((x >> 2) & 3);
        Site s = sites[i];
        if (s == null || s.x != x || s.z != z || s.ground != groundY || s.metres != metres ||
                s.temperature != temperature || s.moisture != moisture || s.slope != slope) {
            float rain = moisture * (500 + 20 * Math.max(0, temperature));
            float depth = RealisticTerrain.waterTableDepthMeters(seed, Math.floorDiv(x, scale),
                    Math.floorDiv(z, scale), metres, slope, temperature, rain);
            var beds = groundY > SEA_LEVEL
                    ? new RockColumn(seed, x, z, scale, resolution / scale, minY, regionalStrata) : null;
            s = sites[i] = new Site(x, z, groundY, metres, temperature, moisture, slope, depth, beds,
                    model.caveSite(x, z, groundY, depth));
        }
        return s.habitat(y, minY == -64 ? 1 : scale, model.normalizedY(y), dryBasement);
    }

    private record Site(int x, int z, int ground, short metres, float temperature, float moisture, float slope,
                        float depth, RockColumn beds, CaveSite site) {
        Habitat habitat(int y, int scale, double gy, boolean dryBasement) {
            int above = y - site.waterY(), cover = ground - y;
            double fracture = site.rock().fracture(gy);
            int host = beds == null ? 0 : beds.host(y);
            if (host == 0) host = site.rock().rock(gy);
            if (above > 0) {
                if (temperature < -2 && cover < 84 * scale) return Habitat.ICE;
                int mineral = dryMineral(host, gy, fracture, site.alteration(), temperature, depth);
                if (mineral == SALT || mineral == GYPSUM) return Habitat.EVAPORITE;
                if (mineral == SULFUR) return Habitat.SULFUR;
            }
            // Restrict the sculk biome to massive, poorly fractured basement in dry provinces.
            // A dry surface can sit on a flooded basement. Keep one quart above
            // the local head and follow uplifted deepslate into the dry zone.
            if (host == ROCK_DEEPSLATE && depth > 27 && fracture < .15
                    && (dryBasement ? metres >= 0 && above >= 4 && gy < -210 && site.rock().facies() < -.15
                                    : gy < -295 && site.rock().facies() < -.35)) return Habitat.DEEP_DARK;
            if (above <= 0 || metres < 0) return Habitat.AQUIFER;
            if (depth < 18 && above < 20 * scale && site.alteration() > .14) return Habitat.FUNGAL;
            // Prefer mineral-rich seepage on carbonate beds, roots and vines in
            // warm, permeable, well-watered rock within reach of the surface.
            if (host == ROCK_CALCITE && depth < 32 && temperature > -2) return Habitat.DRIPSTONE;
            if (cover < 96 * scale && temperature > 5 && moisture > .85f && depth < 24
                    && (fracture > .22 || site.rock().facies() > .12)) return Habitat.LUSH;
            return Habitat.STONE;
        }
    }
}
