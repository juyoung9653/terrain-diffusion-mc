package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.RiverPreviewService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** SURFACE/CARVERS writers for ordinary and deep TD. Each invocation writes only its own protochunk. */
public final class RegionalLandformGeneration {
    // Keep the marine shapes available to validation worlds until a native positive has been reviewed.
    private static final boolean MARINE_CAVES = Boolean.getBoolean("td.worldgen.experimentalMarineCaves");
    private static final boolean MOUNTAIN_CAVITIES = Boolean.getBoolean("td.worldgen.experimentalMountainCavities");
    private static final boolean CLIFF_STRATA = Boolean.getBoolean("td.worldgen.experimentalCliffStrata");
    private static final boolean TALUS = Boolean.getBoolean("td.worldgen.experimentalTalus");

    private RegionalLandformGeneration() {}

    public static void surface(WorldGenRegion region, StructureManager structures, NoiseBasedChunkGenerator generator,
                               RandomState random, ChunkAccess chunk) {
        if (!TALUS && !CLIFF_STRATA) return;
        Samples samples = samples(region, generator, random, chunk);
        if (samples == null) return;
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        var pos = new BlockPos.MutableBlockPos();
        List<BoundingBox> protectedPieces = null;
        for (int z = z0; z < z0 + 16; z++) for (int x = x0; x < x0 + 16; x++) {
            int top = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
            if (top < samples.sea + 9 || chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15) > top)
                continue;
            boolean talusCandidate = TALUS && rock(chunk.getBlockState(pos.set(x, top, z)));
            boolean dry = CLIFF_STRATA && top >= samples.sea + 32
                    && dry(chunk.getNoiseBiome(x >> 2, top >> 2, z >> 2));
            if (!talusCandidate && !dry) continue;
            if (protectedPieces == null) protectedPieces = UndergroundGeneration.protectedPieces(structures, chunk);
            if (protectedAt(protectedPieces, x, top - 12, top, z)) continue;
            int north = samples.ground(x, z - 7), south = samples.ground(x, z + 7);
            int east = samples.ground(x + 7, z), west = samples.ground(x - 7, z);
            int uphill = Math.max(Math.max(north, south), Math.max(east, west)) - top;
            int downhill = top - Math.min(Math.min(north, south), Math.min(east, west));
            int bed = RiverPreviewService.preparedBedY(region.getLevel(), x, z);
            if (talusCandidate && samples.model.talus(x, z, uphill, downhill)
                    && !RiverPreviewService.protectsBed(bed, top)
                    && rock(chunk.getBlockState(pos.set(x, top - 1, z)))) {
                var rubble = samples.model.band(x, top, z) == 2 ? Blocks.ANDESITE : Blocks.GRAVEL;
                chunk.setBlockState(pos.set(x, top, z), rubble.defaultBlockState(), false);
            }
            if (!dry || downhill < 5) continue;
            int faceBottom = Math.min(Math.min(samples.ground(x - 1, z), samples.ground(x + 1, z)),
                    Math.min(samples.ground(x, z - 1), samples.ground(x, z + 1))) + 1;
            // Only paint the exposed face beneath its cap. Gentle, covered slopes keep their soil.
            for (int y = Math.max(top - 12, faceBottom); y < top; y++) {
                if (RiverPreviewService.protectsBed(bed, y) || !rock(chunk.getBlockState(pos.set(x, y, z)))) continue;
                int band = samples.model.band(x, y, z);
                if (band != 0) chunk.setBlockState(pos, (band == 1 ? Blocks.SANDSTONE : Blocks.TERRACOTTA)
                        .defaultBlockState(), false);
            }
        }
    }

    public static void carve(WorldGenRegion region, StructureManager structures, NoiseBasedChunkGenerator generator,
                             RandomState random, ChunkAccess chunk) {
        if (!MOUNTAIN_CAVITIES && !MARINE_CAVES) return;
        Samples samples = samples(region, generator, random, chunk);
        if (samples == null) return;
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int ground = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, lx, lz);
            low = Math.min(low, ground);
            high = Math.max(high, ground);
        }
        if (high < samples.sea) return;
        var candidates = samples.model.shapes(samples, x0, z0, MOUNTAIN_CAVITIES && high >= samples.sea + 24,
                MARINE_CAVES && low < samples.sea + 70);
        if (candidates.isEmpty()) return;
        var boxes = UndergroundGeneration.protectedPieces(structures, chunk);
        var pos = new BlockPos.MutableBlockPos();
        for (var shape : candidates) {
            int reach = shape.length() + 5;
            for (int z = Math.max(z0, shape.z() - reach); z <= Math.min(z0 + 15, shape.z() + reach); z++)
                for (int x = Math.max(x0, shape.x() - reach); x <= Math.min(x0 + 15, shape.x() + reach); x++) {
                    int ground = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
                    if (chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15) > ground) continue;
                    int from = Math.max(samples.sea, shape.y() - shape.height() - 1);
                    int to = Math.min(ground - (shape.marine() ? 0 : shape.roof()), shape.y() + shape.height() + 1);
                    if (from > to || protectedAt(boxes, x, from, to, z)) continue;
                    int bed = RiverPreviewService.preparedBedY(region.getLevel(), x, z);
                    for (int y = from; y <= to; y++) {
                        if (!shape.contains(x, y, z, ground) || RiverPreviewService.protectsBed(bed, y)
                                || !rock(chunk.getBlockState(pos.set(x, y, z)))) continue;
                        BlockState ceiling = chunk.getBlockState(pos.set(x, y + 1, z));
                        if (!ceiling.getFluidState().isEmpty() || ceiling.getBlock() instanceof FallingBlock) continue;
                        chunk.setBlockState(pos.set(x, y, z), Blocks.CAVE_AIR.defaultBlockState(), false);
                    }
                }
        }
    }

    private static boolean protectedAt(List<BoundingBox> pieces, int x, int low, int high, int z) {
        for (var b : pieces) if (x >= b.minX() && x <= b.maxX() && z >= b.minZ() && z <= b.maxZ()
                && high >= b.minY() && low <= b.maxY()) return true;
        return false;
    }

    private static boolean rock(BlockState state) {
        return state.is(Blocks.STONE) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.GRANITE) || state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE)
                || state.is(Blocks.TUFF) || state.is(Blocks.CALCITE) || state.is(Blocks.TERRACOTTA);
    }

    private static boolean dry(Holder<Biome> biome) {
        if (!biome.value().hasPrecipitation() || biome.is(BiomeTags.IS_BADLANDS)) return true;
        return biome.unwrapKey().map(key -> {
            var id = key.location();
            return id.getNamespace().equals("terrain-diffusion-mc") && switch (id.getPath()) {
                case "ecology/dry_woodland", "ecology/steppe", "ecology/dry_grassland", "ecology/desert" -> true;
                default -> false;
            };
        }).orElse(false);
    }

    private static Samples samples(WorldGenRegion region, NoiseBasedChunkGenerator generator, RandomState random,
                                   ChunkAccess chunk) {
        TerrainDiffusionBiomeSource source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        if (source == null || TerrainDiffusionLifecycle.isPreviewServer(region.getLevel().getServer())) return null;
        int scale = source.underground() ? source.boundUndergroundScale() : WorldScaleManager.getCurrentScale();
        return new Samples(region.getSeed(), scale, source.undergroundProfileVersion(), generator, random, chunk);
    }

    private static final class Samples implements RegionalLandforms.Terrain {
        final int sea, scale, profile, size = LocalTerrainProvider.sampleTileSize();
        final NoiseBasedChunkGenerator generator;
        final RandomState random;
        final ChunkAccess chunk;
        final RegionalLandforms model;
        final Map<Long, LocalTerrainProvider.HeightmapData> tiles = new HashMap<>();
        long lastKey;
        LocalTerrainProvider.HeightmapData lastTile;

        Samples(long seed, int scale, int profile, NoiseBasedChunkGenerator generator, RandomState random, ChunkAccess chunk) {
            this.generator = generator;
            this.random = random;
            this.chunk = chunk;
            this.scale = scale;
            this.profile = profile;
            sea = generator.getSeaLevel();
            model = new RegionalLandforms(seed, scale, sea, profile);
        }

        @Override public int ground(int x, int z) {
            int x0 = Math.floorDiv(x, size) * size, z0 = Math.floorDiv(z, size) * size;
            long key = ((long) x0 << 32) | (z0 & 0xffffffffL);
            var data = key == lastKey && lastTile != null ? lastTile : tiles.get(key);
            if (data == null) {
                data = LocalTerrainProvider.getInstance().fetchGroundHeightmap(z0, x0, z0 + size, x0 + size);
                if (data == null || data.heightmap == null) throw new IllegalStateException("TD ground tile unavailable");
                tiles.put(key, data);
            }
            lastKey = key;
            lastTile = data;
            return HeightConverter.convertToMinecraftHeight(data.heightmap[z - z0][x - x0], scale, profile) - 1;
        }

        @Override public boolean oceanWater(int x, int z) {
            return generator.getBiomeSource().getNoiseBiome(x >> 2, (sea - 1) >> 2, z >> 2, random.sampler())
                    .is(BiomeTags.IS_OCEAN)
                    && generator.getBaseColumn(x, z, chunk, random).getBlock(sea - 1).getFluidState().is(FluidTags.WATER);
        }
    }
}
