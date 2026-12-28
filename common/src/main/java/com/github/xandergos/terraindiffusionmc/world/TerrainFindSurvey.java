package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.InferenceExecutor;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel;
import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundGeneration;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceLakes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static com.github.xandergos.terraindiffusionmc.world.TerrainFindSearch.*;

/** A single worker's bounded terrain reads. Never holds a level, chunk or ticket. */
final class TerrainFindSurvey {
    private static final int COLD_LIMIT = 3, CACHE_LIMIT = 10, RESULTS = 16;
    record Hit(int x, int y, int z, int top, int adjacent, double quality, boolean broad) {}
    private record Tile(int x, int z) {}
    private record Hint(Tile tile, int x, int z, float mean, float low, double rank) {}

    private final Kind kind;
    private final Area area;
    private final long seed;
    private final int scale, minY, maxY, profile, size = TerrainDiffusionConfig.tileSize();
    private final LocalTerrainProvider provider;
    private final GeologyModel geology;
    private final boolean regionalStrata;
    private final BooleanSupplier live;
    private final List<Hit> hits = new ArrayList<>();
    private final Set<Tile> visited = new HashSet<>();
    volatile int sampled, requests;

    TerrainFindSurvey(Kind kind, Area area, long seed, int scale, int minY, int maxY, int profile,
                      LocalTerrainProvider provider, BooleanSupplier live) {
        this.kind = kind;
        this.area = area;
        this.seed = seed;
        this.scale = scale;
        this.minY = minY;
        this.maxY = maxY;
        this.profile = profile;
        regionalStrata = WorldScaleManager.naturalTerrainProfile() == 5;
        this.provider = provider;
        this.live = live;
        geology = kind.cave() ? GeologyModel.realistic(seed, minY, scale) : null;
    }

    List<Hit> search(List<SurfaceLakes.Lake> lakes) throws Exception {
        if (kind == Kind.LAKE) {
            // Only already prepared lake plans. Never trigger a river atlas request.
            for (var lake : lakes) if (area.contains(lake.x(), lake.z()))
                consider(new Hit(lake.x(), lake.waterY(), lake.z(), lake.waterY(), 0, 1, false));
        } else {
            provider.withPriority(InferenceExecutor.Priority.BACKGROUND, () -> {
                survey();
                return null;
            });
        }
        hits.sort(Comparator.comparingDouble(this::rank).reversed());
        return List.copyOf(hits);
    }

    private Tile tile(int x, int z) { return new Tile(Math.floorDiv(x, size) * size, Math.floorDiv(z, size) * size); }

    private void survey() throws Exception {
        Tile start = tile(area.x(), area.z());
        for (int ring = 0; ring <= 2 && hits.isEmpty(); ring++) {
            for (int i = -ring; i <= ring; i++) for (int j = -ring; j <= ring; j++) {
                if (Math.max(Math.abs(i), Math.abs(j)) != ring || sampled >= CACHE_LIMIT) continue;
                if (!live.getAsBoolean()) return;
                Tile t = new Tile(start.x + i * size, start.z + j * size);
                int px = Math.clamp(area.x(), t.x, t.x + size - 1);
                int pz = Math.clamp(area.z(), t.z, t.z + size - 1);
                if (!area.contains(px, pz)) continue;
                HeightmapData data = provider.peekHeightmap(t.z, t.x, t.z + size, t.x + size);
                if (data != null) scan(t, data);
            }
        }
        if (!hits.isEmpty() || !live.getAsBoolean()) return;
        int r = area.radius(), x = area.x(), z = area.z();
        var overview = provider.locateOverview(x - r, z - r, x + r + 1, z + r + 1, scale, 1, kind.cave());
        int cell = 32 * WorldPipelineModelConfig.latentCompression() * scale;
        var hints = new ArrayList<Hint>();
        int step = Math.max(1, Math.max(size / 2, r / 24));
        for (int dx = -r; dx <= r; dx += step) for (int dz = -r; dz <= r; dz += step) {
            int px = x + dx, pz = z + dz;
            if (!area.contains(px, pz)) continue;
            float mean = coarse(overview.raw().data, overview.column(), overview.row(), overview.width(),
                    overview.height(), cell, px, pz, 0);
            float low = coarse(overview.raw().data, overview.column(), overview.row(), overview.width(),
                    overview.height(), cell, px, pz, 1);
            var climate = kind.cave() ? overview.climate().sample(px, pz) : null;
            double strength = hint(kind, mean, low, climate == null ? 0 : climate.temperature(),
                    climate == null ? 0 : climate.precipitation());
            double rank = strength / (1 + area.distance(px, pz) / r);
            if (rank > 0) hints.add(new Hint(tile(px, pz), px, pz, mean, low, rank));
        }
        hints.sort(Comparator.comparingDouble(Hint::rank).reversed());
        // Always include the origin if a small radius missed all coarse lattice points.
        hints.add(new Hint(start, x, z, 0, 0, 0));
        for (Hint h : hints) {
            if (!live.getAsBoolean() || !hits.isEmpty()) return;
            Tile t = h.tile;
            if (!visited.add(t)) continue;
            if (requests >= COLD_LIMIT) {
                // A relief hint is not a cave prediction. No such fallback for underground searches.
                if (h.rank > .2 && broadCandidate(kind, h.mean, h.low)) {
                    int y = ground((short) Math.min(10_000, h.mean));
                    if (y > 62 && y < maxY) consider(new Hit(h.x, y, h.z, y, 0, h.rank, true));
                }
                continue;
            }
            HeightmapData data = provider.peekHeightmap(t.z, t.x, t.z + size, t.x + size);
            if (data == null) {
                requests++;
                data = provider.fetchHeightmap(t.z, t.x, t.z + size, t.x + size);
            }
            if (data != null && live.getAsBoolean()) scan(t, data);
            if (sampled >= CACHE_LIMIT + COLD_LIMIT) return;
        }
    }

    private int ground(short metres) {
        return HeightConverter.convertToMinecraftHeight(metres, scale, profile) - 1;
    }

    private void scan(Tile t, HeightmapData data) {
        visited.add(t);
        sampled++;
        if (kind.cave() && data.ecology == null) return;
        Heights heights = (x, z) -> x < t.x || z < t.z || x >= t.x + size || z >= t.z + size
                ? UNKNOWN : ground(data.heightmap[z - t.z][x - t.x]);
        int step = Math.max(2, size / (kind.cave() ? 72 : 128));
        for (int z = t.z; z < t.z + size && live.getAsBoolean(); z += step)
            for (int x = t.x; x < t.x + size; x += step) {
                if (!area.contains(x, z)) continue;
                int y = heights.at(x, z);
                if (y <= minY + 32 || y >= maxY - 2) continue;
                if (!kind.cave()) {
                    double quality = shape(kind, heights, x, z, scale);
                    if (quality > 0) consider(new Hit(x, y, z, y, 0, quality, false));
                    continue;
                }
                var column = UndergroundGeneration.climateColumn(geology, data, t.x, t.z, seed, scale, x, z, y, regionalStrata);
                if (kind == Kind.UNDERGROUND_LAKE) {
                    int water = column.waterY();
                    if (column.cavity(water - 1) != 2 || column.cavity(water) != 2 || column.cavity(water + 1) != 1)
                        continue;
                    int wet = 0;
                    for (int d = 0; d < 8; d += 2) {
                        int px = x + DX[d], pz = z + DZ[d], top = heights.at(px, pz);
                        if (top == UNKNOWN) continue;
                        var neighbour = UndergroundGeneration.climateColumn(geology, data, t.x, t.z,
                                seed, scale, px, pz, top, regionalStrata);
                        if (neighbour.cavity(water) == 2 && neighbour.cavity(water + 1) == 1) wet++;
                    }
                    if (wet >= 3) consider(new Hit(x, water, z, y, water + 1, wet, false));
                } else {
                    for (var marker : column.caveMarkers()) if (marker.material() == kind.mineral)
                        consider(new Hit(x, marker.y(), z, y, marker.airY(), 1, false));
                }
            }
    }

    private double rank(Hit hit) {
        return hit.quality / (1 + area.distance(hit.x, hit.z) / Math.min(1024, area.radius()));
    }

    private void consider(Hit hit) {
        if (hit.y <= minY || hit.y >= maxY) return;
        double score = rank(hit);
        int worst = 0;
        for (int i = 0; i < hits.size(); i++) {
            Hit old = hits.get(i);
            if (old.x >> 4 == hit.x >> 4 && old.z >> 4 == hit.z >> 4) {
                if (score > rank(old)) hits.set(i, hit);
                return;
            }
            if (rank(old) < rank(hits.get(worst))) worst = i;
        }
        if (hits.size() < RESULTS) hits.add(hit);
        else if (score > rank(hits.get(worst))) hits.set(worst, hit);
    }
}
