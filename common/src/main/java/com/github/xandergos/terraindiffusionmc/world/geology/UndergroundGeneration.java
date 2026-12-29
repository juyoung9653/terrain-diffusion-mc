package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceLakes;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.List;

/** Deep legacy settings run at SURFACE. The new natural preset leaves native carving unobstructed. */
public final class UndergroundGeneration {
    public static final ResourceKey<NoiseGeneratorSettings> SETTINGS = ResourceKey.create(
            Registries.NOISE_SETTINGS, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "underground"));
    public static final ResourceKey<NoiseGeneratorSettings> V2_SETTINGS = ResourceKey.create(
            Registries.NOISE_SETTINGS, ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "underground_v2"));
    private static final BlockState AIR = Blocks.CAVE_AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState[] MATERIALS = new BlockState[32];
    static {
        MATERIALS[GeologyModel.ROCK_STONE] = Blocks.STONE.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_SANDSTONE] = Blocks.SANDSTONE.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_CALCITE] = Blocks.CALCITE.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_TUFF] = Blocks.TUFF.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_GRANITE] = Blocks.GRANITE.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_DIORITE] = Blocks.DIORITE.defaultBlockState();
        MATERIALS[GeologyModel.ROCK_DEEPSLATE] = Blocks.DEEPSLATE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_COAL] = Blocks.COAL_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_COPPER] = Blocks.COPPER_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_IRON] = Blocks.IRON_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_GOLD] = Blocks.GOLD_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_REDSTONE] = Blocks.DEEPSLATE_REDSTONE_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_LAPIS] = Blocks.DEEPSLATE_LAPIS_ORE.defaultBlockState();
        MATERIALS[GeologyModel.ORE_DIAMOND] = Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState();
    }

    private UndergroundGeneration() {}

    public static boolean isEnabled(NoiseBasedChunkGenerator generator) {
        return (generator.generatorSettings().is(SETTINGS) || generator.generatorSettings().is(V2_SETTINGS))
                && TerrainDiffusionBiomeSources.isTerrainDiffusion(generator.getBiomeSource());
    }

    public static void validateProfile(NoiseBasedChunkGenerator generator) {
        if (!isEnabled(generator)) return;
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        int expected = generator.generatorSettings().is(V2_SETTINGS) ? 2 : 1;
        if (source.undergroundProfileVersion() != expected)
            throw new IllegalStateException("Saved underground geology and ocean settings use different profiles");
    }

    public static void apply(WorldGenRegion region, StructureManager structures,
                             NoiseBasedChunkGenerator generator, ChunkAccess chunk) {
        if (isEnabled(generator) && !Realism.enabled(generator))
            generate(region, structures, generator, chunk, false);
    }

    public static void afterCarvers(WorldGenRegion region, StructureManager structures,
                                    NoiseBasedChunkGenerator generator, ChunkAccess chunk) {
        if (Realism.enabled(generator)) generate(region, structures, generator, chunk, true);
    }

    private static void generate(WorldGenRegion region, StructureManager structures,
                                 NoiseBasedChunkGenerator generator, ChunkAccess chunk, boolean realistic) {
        if (com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle.isPreviewServer(region.getLevel().getServer())) return;
        int minY = chunk.getMinBuildHeight();
        if (minY > -64 || minY == -64 && !realistic) return;
        var terrainSource = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        boolean regional = realistic && terrainSource.independentBiomes() && terrainSource.naturalTerrainProfile() >= 5;
        int scale = terrainSource.underground() ? terrainSource.boundUndergroundScale() : WorldScaleManager.getCurrentScale();
        GeologyModel geology = realistic ? GeologyModel.realistic(region.getSeed(), minY, scale)
                : new GeologyModel(region.getSeed(), minY, scale, terrainSource.undergroundProfileVersion());
        int startX = chunk.getPos().getMinBlockX(), startZ = chunk.getPos().getMinBlockZ();
        // Starts/references already exist at SURFACE. Protect each piece plus its support,
        // rather than masking an entire settlement's aggregate bounding box.
        List<BoundingBox> protectedPieces = protectedPieces(structures, chunk);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // Read the same aligned tile as getNoiseBiome. The regular tile covers the entire chunk.
        var lakes = realistic ? SurfaceRiverService.lakesForCarving(region.getLevel(), startX, startZ)
                : SurfaceLakes.EMPTY;
        int size = realistic ? LocalTerrainProvider.sampleTileSize() : 0;
        float resolution = realistic ? WorldPipelineModelConfig.nativeResolution() / scale : 0;
        LocalTerrainProvider.HeightmapData tile = null;
        int originX = 0, originZ = 0;
        boolean traceCaves = realistic && HabitatTrace.enabled();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int worldX = startX + x, worldZ = startZ + z;
            int ground = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
            int top = Math.min(chunk.getMaxBuildHeight() - 1, ground - GeologyModel.MIN_ROOF - 1);
            if (top < minY + 6) continue;
            if (realistic && (tile == null || worldX < originX || worldX >= originX + size || worldZ >= originZ + size)) {
                originX = Math.floorDiv(worldX, size) * size;
                originZ = Math.floorDiv(worldZ, size) * size;
                tile = LocalTerrainProvider.getInstance().fetchBiomeHeightmap(originZ, originX, originZ + size, originX + size);
                if (tile == null || tile.ecology == null) throw new IllegalStateException("Missing groundwater climate tile");
            }
            RockColumn beds = realistic && ground > GeologyModel.SEA_LEVEL
                    ? new RockColumn(region.getSeed(), worldX, worldZ, scale, resolution, minY, regional) : null;
            int watchY = traceCaves ? HabitatTrace.caveY(worldX, worldZ) : Integer.MIN_VALUE;
            BlockPos watch = watchY >= minY && watchY < chunk.getMaxBuildHeight()
                    ? new BlockPos(worldX, watchY, worldZ) : null;
            if (watch != null) HabitatTrace.record(worldX, watchY, worldZ, "cave.afterNative",
                    chunk.getBlockState(watch) + " ground=" + ground + " first=" + (minY + 6) + " last=" + top);
            var column = realistic ? climateColumn(geology, tile, originX, originZ, region.getSeed(), scale, worldX, worldZ, ground, beds, lakes, watch)
                    : geology.column(worldX, worldZ, ground);
            List<BoundingBox> columnPieces = protectedPieces.isEmpty() ? List.of() : protectedPieces.stream()
                    .filter(b -> worldX >= b.minX() && worldX <= b.maxX()
                            && worldZ >= b.minZ() && worldZ <= b.maxZ()).toList();
            for (int y = minY + 6; y <= top; y++) {
                if (realistic && !columnPieces.isEmpty() && protectedAt(columnPieces, y)) continue;
                pos.set(worldX, y, worldZ);
                BlockState old = chunk.getBlockState(pos);
                if (!old.is(Blocks.STONE) && !old.is(Blocks.DEEPSLATE)) continue;
                int cavity = column.cavity(y);
                if (!realistic && cavity != 0 && protectedAt(columnPieces, y)) cavity = 0;
                // Keep a stone seal under a native fluid pocket or above an existing void.
                // Bottom-up iteration lets groundwater fill contiguous planned water columns.
                if (realistic && cavity == 1 && !chunk.getFluidState(pos.above()).isEmpty()) continue;
                if (realistic && cavity == 2 && chunk.getBlockState(pos.below()).isAir()) continue;
                BlockState state;
                if (cavity == 1) state = AIR;
                else if (cavity == 2) state = WATER;
                else {
                    int id = column.material(y);
                    state = realistic && GeologyModel.isOre(id)
                            ? GeologicalPalette.vein(id, column.rock(y), material(id)) : material(id);
                }
                if (state != old) {
                    chunk.setBlockState(pos, state, false);
                    if (cavity == 2) chunk.markPosForPostprocessing(pos);
                }
            }
            // Continue only solid beds through the 24-block cave seal. Leave the
            // cap and its first three subsoil blocks for rivers, ice and weathering.
            if (beds != null) for (int y = Math.max(top + 1, beds.base()); y <= ground - 4; y++) {
                pos.set(worldX, y, worldZ);
                if (!chunk.getBlockState(pos).is(Blocks.STONE)
                        || !columnPieces.isEmpty() && protectedAt(columnPieces, y)) continue;
                BlockState state = material(beds.host(y));
                if (!state.is(Blocks.STONE)) chunk.setBlockState(pos, state, false);
            }
            if (watch != null) HabitatTrace.record(worldX, watchY, worldZ, "cave.afterGeology",
                    chunk.getBlockState(watch) + " protected=" + protectedAt(columnPieces, watchY));
        }
    }

    public static BlockState exposedRock(RockColumn beds, int y) {
        int host = beds.host(y);
        return host == 0 ? Blocks.STONE.defaultBlockState() : material(host);
    }

    private static BlockState material(int id) {
        return MATERIALS[id] != null ? MATERIALS[id] : GeologicalPalette.state(id);
    }

    public static BlockState caveMarkerState(int material) {
        if (material < GeologyModel.ICE || material > GeologyModel.GLOW)
            throw new IllegalArgumentException("Not a cave marker: " + material);
        return GeologicalPalette.state(material);
    }

    /** Predict markers in unvisited terrain. No lake plan is loaded for a search. */
    public static GeologyModel.Column climateColumn(GeologyModel geology, LocalTerrainProvider.HeightmapData tile,
                                                     int originX, int originZ, long seed, int scale, int x, int z,
                                                     int ground, boolean regional) {
        RockColumn beds = ground > GeologyModel.SEA_LEVEL
                ? new RockColumn(seed, x, z, scale, WorldPipelineModelConfig.nativeResolution() / scale,
                        geology.floor(), regional) : null;
        return climateColumn(geology, tile, originX, originZ, seed, scale, x, z, ground, beds, SurfaceLakes.EMPTY, null);
    }

    private static GeologyModel.Column climateColumn(GeologyModel geology, LocalTerrainProvider.HeightmapData tile,
                                                      int originX, int originZ,
                                                      long seed, int scale, int x, int z, int ground, RockColumn beds,
                                                      SurfaceLakes lakes, BlockPos watch) {
        var climate = tile.ecology.sample(x - originX, z - originZ);
        float elevation = tile.heightmap[z - originZ][x - originX];
        // Undo the classifier's moisture normalization to estimate effective rainfall after drainage.
        float rain = climate.moisture() * (500 + 20 * Math.max(0, climate.temperature()));
        float depth = RealisticTerrain.waterTableDepthMeters(seed, Math.floorDiv(x, scale), Math.floorDiv(z, scale),
                elevation, climate.slope(), climate.temperature(), rain);
        float recharged = lakes.rechargedDepth(x, z, depth);
        var column = geology.column(x, z, ground, climate.temperature(), recharged, beds == null ? null : beds::host);
        if (watch != null) HabitatTrace.record(x, watch.getY(), z, "cave.plan",
                "depthMetres=" + depth + " waterY=" + geology.caveSite(x, z, ground, depth).waterY()
                + " rechargedMetres=" + recharged + " finalWaterY=" + column.waterY()
                + " cavity=" + column.cavity(watch.getY()));
        return column;
    }

    static List<BoundingBox> protectedPieces(StructureManager structures, ChunkAccess chunk) {
        int startX = chunk.getPos().getMinBlockX(), startZ = chunk.getPos().getMinBlockZ();
        List<BoundingBox> result = new ArrayList<>();
        for (var start : structures.startsForStructure(chunk.getPos(), ignored -> true)) {
            for (var piece : start.getPieces()) {
                var b = piece.getBoundingBox();
                if (b.maxX() + 4 < startX || b.minX() - 4 > startX + 15
                        || b.maxZ() + 4 < startZ || b.minZ() - 4 > startZ + 15) continue;
                result.add(new BoundingBox(b.minX() - 4, b.minY() - 8, b.minZ() - 4,
                        b.maxX() + 4, b.maxY() + 4, b.maxZ() + 4));
            }
        }
        return result;
    }

    private static boolean protectedAt(List<BoundingBox> boxes, int y) {
        for (var box : boxes) if (y >= box.minY() && y <= box.maxY()) return true;
        return false;
    }
}
