package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer;
import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer.Comparison;
import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer.Surface;
import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer.SurfaceReader;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceLakes;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** World-scoped adapter. Predictions use the preview provider; actual samples only use generated data. */
public final class ExplorerWorldBiomes implements ExplorerServer.WorldBiomes {
    private final ServerLevel world;
    private final BiomeSource biomeSource;
    private final TerrainDiffusionBiomeSource terrain;
    private final Climate.Sampler sampler;
    private final Path regionDirectory;
    private final int markerScale;

    /** Called on the server thread with the active overworld. Non-TD worlds retain the normal explorer. */
    public static ExplorerWorldBiomes bind(ServerLevel overworld) {
        var source = overworld.getChunkSource().getGenerator().getBiomeSource();
        var terrain = TerrainDiffusionBiomeSources.find(source);
        return terrain == null ? null : new ExplorerWorldBiomes(overworld, source, terrain);
    }

    private ExplorerWorldBiomes(ServerLevel world, BiomeSource source, TerrainDiffusionBiomeSource terrain) {
        this.world = world;
        this.biomeSource = source;
        this.terrain = terrain;
        markerScale = terrain.naturalTerrainProfile() >= 3 ? WorldScaleManager.getCurrentScale() : 0;
        sampler = world.getChunkSource().randomState().sampler();
        regionDirectory = world.getServer().getWorldPath(LevelResource.ROOT).resolve("region");
    }

    @Override public long worldSeed() { return world.getSeed(); }

    @Override public int markerScale() { return markerScale; }

    /** Only thread-safe completed snapshots. This HTTP path never touches a chunk or schedules a plan. */
    @Override public List<ExplorerServer.Marker> markers() {
        if (markerScale == 0) return List.of();
        var list = new ArrayList<ExplorerServer.Marker>();
        var hit = TerrainFindCommand.forExplorer(world.getServer(), markerScale);
        if (hit != null) list.add(new ExplorerServer.Marker(hit.kind(), hit.x(), hit.y(), hit.z(),
                hit.evidence(), hit.distance()));
        SurfaceRiverService.knownLakes(world).stream()
                .sorted(Comparator.comparingInt(SurfaceLakes.Lake::area).reversed()
                        .thenComparingInt(SurfaceLakes.Lake::x).thenComparingInt(SurfaceLakes.Lake::z))
                .filter(l -> hit == null || !hit.kind().equals("lake") || hit.x() != l.x() || hit.z() != l.z())
                .map(l -> new ExplorerServer.Marker("lake", l.x(), l.waterY(), l.z(), "model", null))
                .distinct().limit(64).forEach(list::add);
        return list;
    }

    @Override public SurfaceReader openReader() {
        // Cache terrain height reads within the request. Don't bypass an injecting biome source.
        return new SurfaceReader() {
            private final LocalTerrainProvider provider = LocalTerrainProvider.getInstance();
            private final int size = LocalTerrainProvider.sampleTileSize();
            private int x0, z0;
            private LocalTerrainProvider.HeightmapData tile;

            @Override public Surface at(int x, int z) {
                int tx = Math.floorDiv(x, size) * size, tz = Math.floorDiv(z, size) * size;
                if (tile == null || x0 != tx || z0 != tz) {
                    tile = provider.fetchBiomeHeightmap(tz, tx, tz + size, tx + size);
                    x0 = tx; z0 = tz;
                }
                int row = z - z0, col = x - x0;
                int boundary = Math.max(world.getSeaLevel(), terrain.terrainBoundaryY(tile.heightmap[row][col]));
                if (tile.wetlandWaterLevels != null) boundary = Math.max(boundary, tile.wetlandWaterLevels[row][col]);
                int y = Mth.clamp(boundary - 1, world.getMinBuildHeight(), world.getMaxBuildHeight() - 1);
                var id = biomeSource.getNoiseBiome(x >> 2, y >> 2, z >> 2, sampler).unwrapKey().orElseThrow();
                return new Surface(y, id.location().toString());
            }
        };
    }

    @Override public Comparison compare(int x, int z) throws Exception {
        Surface predicted = openReader().at(x, z);
        ChunkPos pos = new ChunkPos(x >> 4, z >> 4);
        // getChunkNow is main-thread-only. Do not move prediction, IO or a blocking wait into this task.
        Comparison loaded = world.getServer().submit(() -> {
            var chunk = world.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) return null;
            int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
            if (y < world.getMinBuildHeight()) return new Comparison(predicted, null, "unavailable");
            var id = chunk.getNoiseBiome(x >> 2, y >> 2, z >> 2).unwrapKey().orElseThrow();
            return new Comparison(predicted, new Surface(y, id.location().toString()), "loaded");
        }).get();
        if (loaded != null) return loaded;

        // RegionFileStorage may create an empty .mca on read. Don't open absent regions.
        Path region = regionDirectory.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca");
        if (Files.notExists(region)) return new Comparison(predicted, null, "missing");
        var tag = world.getChunkSource().chunkMap.read(pos).get();
        if (tag.isEmpty()) return new Comparison(predicted, null, "missing");
        Surface saved = savedSurface(tag.get(), x, z, world.getMinBuildHeight(), world.getHeight());
        return new Comparison(predicted, saved, saved == null ? "unavailable" : "saved");
    }

    /** Read the stored raw quart palette at the highest occupied block (not the biome zoom blend).
     * No chunk deserialization, tickets, heightmap priming or biome-source fallback. */
    static Surface savedSurface(CompoundTag tag, int x, int z, int minY, int height) {
        if (!"minecraft:full".equals(tag.getString("Status")) || !tag.contains("xPos", Tag.TAG_INT)
                || !tag.contains("zPos", Tag.TAG_INT) || !tag.contains("yPos", Tag.TAG_INT)
                || tag.getInt("xPos") != (x >> 4) || tag.getInt("zPos") != (z >> 4) || tag.getInt("yPos") != (minY >> 4)) return null;
        long[] heights = tag.getCompound("Heightmaps").getLongArray("WORLD_SURFACE");
        int bits = Mth.ceillog2(height + 1);
        if (heights.length != Mth.positiveCeilDiv(256, 64 / bits)) return null;
        int offset = new SimpleBitStorage(bits, 256, heights).get((z & 15) * 16 + (x & 15));
        if (offset <= 0 || offset > height) return null;
        int y = minY + offset - 1;
        for (var entry : tag.getList("sections", Tag.TAG_COMPOUND)) {
            var section = (CompoundTag) entry;
            if (!section.contains("Y", Tag.TAG_BYTE) || section.getByte("Y") != (y >> 4)) continue;
            var biomes = section.getCompound("biomes");
            var ids = biomes.getList("palette", Tag.TAG_STRING);
            if (ids.isEmpty() || ids.size() > 64) return null;
            int i = 0;
            if (ids.size() > 1) {
                int b = Mth.ceillog2(ids.size());
                long[] values = biomes.getLongArray("data");
                if (values.length != Mth.positiveCeilDiv(64, 64 / b)) return null;
                i = new SimpleBitStorage(b, 64, values).get(((y & 15) >> 2) * 16 + ((z & 15) >> 2) * 4 + ((x & 15) >> 2));
            }
            if (i >= ids.size()) return null;
            ResourceLocation id = ResourceLocation.tryParse(ids.getString(i));
            return id == null ? null : new Surface(y, id.toString());
        }
        return null;
    }
}
