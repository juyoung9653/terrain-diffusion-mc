package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.OrogenyRiverWaterPlacer;
import com.github.xandergos.terraindiffusionmc.world.structure.StructurePieceOccupancy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Applies climate-driven soils before vegetation, including naturally flooded wetland beds. */
public final class EcoSurfaceFeature extends Feature<NoneFeatureConfiguration> {
    private static final short GRAVEL_BEACH = (short) (com.github.xandergos.terraindiffusionmc.pipeline.TerralithBiomeClassifier
            .biomeNames().indexOf("terralith:gravel_beach") + 1);
    private static final TagKey<Block> GRASS = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath("greeneries", "grass"));
    private static final TagKey<Block> FERN = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath("greeneries", "fern"));
    private static final ResourceLocation IW_SANDY_DIRT =
            ResourceLocation.fromNamespaceAndPath("immersive_weathering", "sandy_dirt");
    private static final ResourceLocation IW_GRASSY_SANDY_DIRT =
            ResourceLocation.fromNamespaceAndPath("immersive_weathering", "grassy_sandy_dirt");
    private static final ResourceLocation STRUCTORY_SWAMP_RUIN =
            ResourceLocation.fromNamespaceAndPath("structory", "swamp_ruin");
    public EcoSurfaceFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        WorldGenLevel level = context.level();
        ChunkGenerator generator = context.chunkGenerator();
        int startX = context.origin().getX();
        int startZ = context.origin().getZ();
        BoundedSurfaceSampler boundarySamples = new BoundedSurfaceSampler();
        NaturalEcology.PlannedWaterLevels plannedWater = NaturalEcology.plannedWaterLevels(generator);
        boolean stands = NaturalEcology.stands(level);
        var protectedWater = OrogenyRiverWaterPlacer.activeTile(level, startX, startZ);
        // Wetland water is now shaped with the terrain density before carvers and
        // surface generation. Do not add post-surface single-chunk pools here:
        // they cannot cross a chunk edge and make a biome-sized water table look
        // like repeated decoration.
        boolean changed = false;
        int chunkX = Math.floorDiv(startX, 16);
        int chunkZ = Math.floorDiv(startZ, 16);
        ChunkAccess owner = level.getChunk(chunkX, chunkZ);
        DryShoreSurfaceSnapshot dryShoreSurfaces = new DryShoreSurfaceSnapshot();
        // A structure reference covers the whole chunk in its bookkeeping, but
        // its pieces do not.  Protect only actual template cells: an underground
        // reference must not leave a 16-by-16 natural wetland bed unpainted.
        List<StructureProtection> protectedStructurePieces = structurePieces(level, owner, chunkX, chunkZ, true);
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int x = startX + localX;
                int z = startZ + localZ;
                int topY = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
                BlockPos top = new BlockPos(x, topY, z);
                if (OrogenyRiverWaterPlacer.inChannel(protectedWater, top)) continue;
                boolean waterCover = surfaceWaterCover(level, top, surfaceY);
                if (!level.getFluidState(top).isEmpty()) continue;
                NaturalEcology.SurfaceSample surfaceSample = NaturalEcology.surfaceSample(generator, x, z);
                if (surfaceSample == null) continue;
                EcologyClassifier.Sample sample = surfaceSample.climate();
                int localWaterLevel = plannedWater == null ? 0 : plannedWater.levelAt(x, z);
                FreshwaterWetlandShoulder shoulder = !waterCover && localWaterLevel == 0
                        && plannedWater != null && sample.marineInfluence() < .35F && sample.slope() <= .35F
                        && isNaturalWetlandSedimentSoil(level.getBlockState(top))
                        ? freshwaterWetlandShoulder(plannedWater, x, z) : FreshwaterWetlandShoulder.NONE;
                int shoreTop = FeatureEcologyMath.freshwaterWetlandShoreTop(topY, shoulder.level(),
                        shoulder.distance(), sample.marineInfluence(), sample.slope(),
                        FeatureEcologyMath.broadPatch(level.getSeed(), x, z, 5));
                if (shoreTop < topY && lowerFreshwaterWetlandShore(level, x, z, shoreTop, topY,
                        level.getBlockState(top), protectedStructurePieces)) {
                    changed = true;
                    topY = shoreTop;
                    surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
                    top = new BlockPos(x, topY, z);
                    waterCover = surfaceWaterCover(level, top, surfaceY);
                }
                boolean dryShore = surfaceSample.terrainBiomeId() == ShoreClassifier.BEACH
                        && FeatureEcologyMath.dryMineralShore(sample.temperature(), sample.moisture());
                boolean dryGravelShore = com.github.xandergos.terraindiffusionmc.world.river.WorldNaturalRiverState.version(level.getLevel()) >= 10
                        && surfaceSample.terrainBiomeId() == GRAVEL_BEACH
                        && FeatureEcologyMath.dryMineralShore(sample.temperature(), sample.moisture());
                ResourceLocation currentBiome = biomeId(level, top);
                boolean wetlandBiome = isWetlandBiomeId(currentBiome);
                boolean modeledWetlandWater = localWaterLevel > 0
                        && modeledWetlandWater(level, top, localWaterLevel);
                // Quart biome assignment and boundary dithering can select a beach
                // over a column whose original climate is arid land. Keep this
                // exact beach mineral without reclassifying inland ecotones.
                boolean dryOriginalLandBeach = surfaceSample.terrainBiomeId() == 0
                        && sample.biomeId() != 0
                        && net.minecraft.world.level.biome.Biomes.BEACH.location().equals(currentBiome)
                        && FeatureEcologyMath.dryMineralShore(sample.temperature(), sample.moisture());
                // River biomes occupy quart cells and can cover adjacent dry land.
                // Resolve those columns from their original land climate, without
                // repainting retained ocean/shore biomes or any submerged surface.
                boolean riverOverlay = com.github.xandergos.terraindiffusionmc.world.river.WorldNaturalRiverState.version(level.getLevel()) >= 10
                        && surfaceSample.terrainBiomeId() == 0 && sample.biomeId() != 0
                        && level.getBiome(top).is(net.minecraft.tags.BiomeTags.IS_RIVER);
                if (surfaceY > topY && !wetlandBiome && !modeledWetlandWater) continue;
                if (surfaceY > topY && !waterCover) continue;
                BlockState surface = level.getBlockState(top);
                // Retained vanilla beach quart cells normally bypass the ecology
                // palette. Repair only an exposed grass pad already enclosed by
                // dry beach sand, then leave every other vanilla-beach material
                // to its original surface rule.
                boolean ordinaryBeachTurf = net.minecraft.world.level.biome.Biomes.BEACH.location().equals(currentBiome)
                        && surface.is(Blocks.GRASS_BLOCK);
                if (ordinaryBeachTurf && !dryShore && !dryOriginalLandBeach) {
                    DryGround ground = dryGround(protectedStructurePieces, top);
                    if (ground == DryGround.PROTECTED) continue;
                    if (narrowDryTurfProjection(level, top, true, dryShoreSurfaces)) {
                        if (ground == DryGround.SURFACE_ONLY)
                            changed |= paintStructureGround(level, top, surfaceY, surface, Blocks.SAND);
                        else changed |= placeSupportedSand(level, top, false);
                    }
                    continue;
                }
                if (!dryShore && !dryGravelShore && !dryOriginalLandBeach && !riverOverlay
                        && (currentBiome == null || !isEcologyBiomeId(currentBiome))) continue;
                // Ice can overlie exposed stone, which deliberately bypasses the soil palette.
                if (sample.biomeId() == 19 && surfaceSample.terrainBiomeId() == 0
                        && currentBiome != null && isEcologyBiomeId(currentBiome)
                        && currentBiome.getPath().equals("ecology/glacial_highlands")
                        && surfaceY == topY && !waterCover && localWaterLevel == 0
                        && level.getBlockState(top.above()).isAir()) {
                    GlacialSurface.Column ice = GlacialSurface.column(sample, surfaceSample.snowRetention(),
                            surfaceSample.elevation(), level.getSeed(), x, z, WorldScaleManager.getCurrentScale());
                    if (ice.thickness() > 0 && placeGlacialCap(level, top, ice, protectedStructurePieces)) {
                        changed = true;
                        continue;
                    }
                }
                if (!isExposedSoil(surface, true)) continue;
                // Water in a labelled wetland is part of its shaped habitat.
                // Repaint every natural submerged bed, including a three-block
                // coastal or river-connected column; the old one/two-block gate
                // left ordinary grass and dirt visibly underwater.
                if ((wetlandBiome && waterCover) || modeledWetlandWater) {
                    changed |= placeWetlandSediment(level, top, protectedStructurePieces);
                    continue;
                }
                if (!dryShore && !dryOriginalLandBeach && !riverOverlay && surfaceSample.terrainBiomeId() == 0) {
                    sample = boundaryClimate(level, top, currentBiome, surfaceSample,
                            boundarySamples, level.getSeed());
                }
                FeatureEcologyMath.SurfaceMaterial material = dryGravelShore ? FeatureEcologyMath.SurfaceMaterial.GRAVEL
                        : (dryShore || dryOriginalLandBeach) ? FeatureEcologyMath.SurfaceMaterial.SAND
                        : FeatureEcologyMath.surfaceMaterial(
                        sample.temperature(), sample.moisture(), sample.slope(), sample.treeCover(), surfaceSample.elevation(),
                        level.getSeed(), x, z, WorldScaleManager.getCurrentScale());
                // The base terrain owns the coast shape.  Only remove a dry, one-cell
                // turf finger when its already-painted horizontal contact says it is
                // surrounded by the mineral apron.  This deliberately excludes water,
                // wetlands, broad grass banks, and non-marine terrain.
                if (material == FeatureEcologyMath.SurfaceMaterial.GRASS
                        && surfaceSample.terrainBiomeId() == 0
                        && !wetlandBiome
                        && sample.marineInfluence() >= .45F
                        && narrowDryTurfProjection(level, top, false, dryShoreSurfaces))
                    material = FeatureEcologyMath.SurfaceMaterial.SAND;
                // IW raw soil can occur on either side of the beach quart
                // boundary. Only admit it where the existing ecology policy
                // itself selects the mineral sandy surface.
                boolean allowImmersiveWeatheringSandySoil = material == FeatureEcologyMath.SurfaceMaterial.SAND;
                if (!isExposedSoil(surface, allowImmersiveWeatheringSandySoil)) continue;
                WetlandEcology.Weights wetland = WetlandEcology.weights(sample);
                int nearbyWaterLevel = localWaterLevel;
                if (nearbyWaterLevel <= 0 && plannedWater != null
                        && (wetlandBiome || FeatureEcologyMath.wetlandSedimentCore(
                        wetland.freshwaterSwamp(), wetland.mangrove(), sample.wetness(), sample.slope())))
                    nearbyWaterLevel = plannedWater.nearestLevel(x, z, 8);
                FeatureEcologyMath.PlannedWetlandMargin wetlandMargin =
                        FeatureEcologyMath.plannedWetlandMargin(topY, nearbyWaterLevel);
                boolean preserveMineralShore = surface.is(Blocks.SAND)
                        || material == FeatureEcologyMath.SurfaceMaterial.SAND
                        || dryShore || dryGravelShore;
                if (wetlandMargin == FeatureEcologyMath.PlannedWetlandMargin.MUD && !preserveMineralShore) {
                    // Dry wetland cores remain mud.  This happens before the
                    // climate palette so coastal mud reaches mineral sand without
                    // an artificial grass ribbon.
                    changed |= placeWetlandSediment(level, top, protectedStructurePieces);
                } else {
                    DryGround ground = dryGround(protectedStructurePieces, top);
                    if (ground == DryGround.PROTECTED) continue;
                    if (stands && material == FeatureEcologyMath.SurfaceMaterial.GRASS && !waterCover
                            && !wetlandBiome && localWaterLevel == 0 && surfaceSample.terrainBiomeId() == 0
                            && sample.marineInfluence() < .12f && sample.slope() < .26f
                            && level.getBlockState(top.above()).isAir()
                            && (surface.is(Blocks.GRASS_BLOCK) || surface.is(Blocks.DIRT))) {
                        float drift = .68f * FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x534F494CL, x, z, 13)
                                + .32f * FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x53544EL, x, z, 5);
                        if (sample.treeCover() > .48f && sample.moisture() > .78f
                                && sample.temperature() > -5 && drift < .46f
                                && StandEcology.age(sample, level.getSeed(), x, z, WorldScaleManager.getCurrentScale()) > .68f) {
                            material = FeatureEcologyMath.SurfaceMaterial.PODZOL;
                        }
                    }
                    Block targetBlock = switch (material) {
                        case SAND -> Blocks.SAND;
                        case COARSE_DIRT -> Blocks.COARSE_DIRT;
                        case PODZOL -> Blocks.PODZOL;
                        case GRAVEL -> Blocks.GRAVEL;
                        case STONE -> Blocks.STONE;
                        default -> Blocks.GRASS_BLOCK;
                    };
                    if (ground == DryGround.SURFACE_ONLY) {
                        changed |= paintStructureGround(level, top, surfaceY, surface, targetBlock);
                        continue; // No support edits or groundcover cleanup through a piece.
                    }
                    if (material == FeatureEcologyMath.SurfaceMaterial.SAND) {
                        changed |= placeSupportedSand(level, top, allowImmersiveWeatheringSandySoil);
                    } else if (dryGravelShore) {
                        changed |= placeSupportedMineral(level, top, Blocks.GRAVEL.defaultBlockState(), Blocks.STONE.defaultBlockState());
                    } else {
                        BlockState target = targetBlock.defaultBlockState();
                        boolean painted = replace(level, top, target);
                        changed |= painted;
                        // The legacy surface palette is unchanged. Only clear pre-existing dry
                        // grass/ferns when our own inland mineral write invalidates their support.
                        if (painted && (target.is(Blocks.STONE) || target.is(Blocks.GRAVEL))
                                && !waterCover && !riverOverlay && !wetlandBiome && localWaterLevel == 0
                                && surfaceSample.terrainBiomeId() == 0 && sample.marineInfluence() < .12f
                                && wetland.total() < .05f && sample.wetness() < .17f
                                && level.getFluidState(top.above()).isEmpty()
                                && level.getFluidState(top.above(2)).isEmpty()
                                && !intersectsStructureEnvelope(protectedStructurePieces, top.above())
                                && !intersectsStructureEnvelope(protectedStructurePieces, top.above(2)))
                            changed |= removeUnsupportedGrass(level, top.above());
                    }
                }
                // A neighbouring patch can arrive before this chunk paints its soil.
                // Use the same shaped-water factor as the later native Greeneries writer.
                if (GreeneriesSoilPolicy.nativeWorldgenPolicyEnabled()) {
                    int coverWaterLevel = nearbyWaterLevel > 0 || plannedWater == null
                            ? nearbyWaterLevel : plannedWater.nearestLevel(x, z, 8);
                    float chance = GreeneriesSoilPolicy.acceptance(level.getBlockState(top))
                            * FeatureEcologyMath.coldGroundcoverAcceptance(surfaceSample.climate().temperature())
                            * FeatureEcologyMath.plannedWetlandGroundcoverFactor(topY, coverWaterLevel);
                    if (!GreeneriesSoilPolicy.acceptsColumn(level.getSeed(), x, z, chance))
                        changed |= removeUnsupportedGrass(level, top.above());
                }
            }
        }
        return changed;
    }

    private static ResourceLocation biomeId(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey()
                .map(key -> key.location())
                .orElse(null);
    }

    static List<StructureProtection> structurePieces(WorldGenLevel level, ChunkAccess owner,
                                                      int chunkX, int chunkZ) {
        return structurePieces(level, owner, chunkX, chunkZ, false);
    }

    private static List<StructureProtection> structurePieces(WorldGenLevel level, ChunkAccess owner,
                                                             int chunkX, int chunkZ, boolean dryPalette) {
        List<StructureProtection> boxes = new ArrayList<>();
        int minX=chunkX<<4, minZ=chunkZ<<4;
        addStructurePieces(level, boxes, owner.getAllStarts().values(), minX, minZ, dryPalette);
        for (var entry : owner.getAllReferences().entrySet()) {
            for (long packedReference : entry.getValue()) {
                int referenceX = ChunkPos.getX(packedReference);
                int referenceZ = ChunkPos.getZ(packedReference);
                ChunkAccess source = referenceX == chunkX && referenceZ == chunkZ
                        ? owner : level.getChunk(referenceX, referenceZ, ChunkStatus.STRUCTURE_STARTS, false);
                if (source == null) continue;
                StructureStart start = source.getStartForStructure(entry.getKey());
                if (start != null) addStructurePieces(level, boxes, List.of(start), minX, minZ, dryPalette);
            }
        }
        return boxes;
    }

    private static void addStructurePieces(WorldGenLevel level, List<StructureProtection> boxes,
                                           Iterable<StructureStart> starts, int chunkMinX, int chunkMinZ,
                                           boolean dryPalette) {
        for (StructureStart start : starts) {
            if (start == null || !start.isValid()) continue;
            ResourceLocation id = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .getKey(start.getStructure());
            boolean selectivelyUnprotectWetlandBed = STRUCTORY_SWAMP_RUIN.equals(id);
            var step = start.getStructure().step();
            for (StructurePiece piece : start.getPieces()) {
                var bounds=piece.getBoundingBox();
                if (bounds.maxX()<chunkMinX || bounds.minX()>chunkMinX+15
                        || bounds.maxZ()<chunkMinZ || bounds.minZ()>chunkMinZ+15) continue;
                // Only the dry pass needs early masks. Unknown processors and
                // projections return null and retain the entire placed envelope.
                var templateWrites=selectivelyUnprotectWetlandBed || (dryPalette && !pending(step))
                        ? StructurePieceOccupancy.templateWritePositions(piece) : null;
                boxes.add(new StructureProtection(bounds, templateWrites, step, selectivelyUnprotectWetlandBed));
            }
        }
    }

    enum DryGround { NORMAL, SURFACE_ONLY, PROTECTED }

    private static boolean pending(GenerationStep.Decoration step) {
        // Both eco_surface aliases run at LOCAL_MODIFICATIONS. Structures run
        // before features within a step, so equality is already too late.
        return step.ordinal() > GenerationStep.Decoration.LOCAL_MODIFICATIONS.ordinal();
    }

    /** Later pieces (including terrain-matching streets) have not written any
     * blocks yet. Give their native placement the local soil, not a grass pad.
     * Any already placed piece wins overlaps, independent of registry order. */
    static DryGround dryGround(List<StructureProtection> boxes, BlockPos top) {
        DryGround result = DryGround.NORMAL;
        for (StructureProtection protection : boxes) {
            var box = protection.bounds();
            if (box.isInside(top)) {
                if (!pending(protection.step()) && (protection.templateWrites() == null
                        || protection.templateWrites().contains(top.asLong()))) return DryGround.PROTECTED;
                result = DryGround.SURFACE_ONLY;
            } else if (!pending(protection.step()) && box.intersects(top.getX(), top.getZ(), top.getX(), top.getZ())
                    && top.getY() - 2 <= box.maxY() && top.getY() + 2 >= box.minY()) {
                // A three-deep mineral profile or double-plant cleanup could
                // reach an earlier structure even when the top lies outside.
                result = DryGround.SURFACE_ONLY;
            }
        }
        return result;
    }

    static boolean paintStructureGround(WorldGenLevel level, BlockPos top, int surfaceY,
                                        BlockState surface, Block target) {
        // WG heightmaps can predate neighbouring decoration. Check actual cover
        // and support too; never clear a plant or stabilize a ledge here.
        if (surfaceY != top.getY() || surface.is(target) || !isExposedSoil(surface, target == Blocks.SAND)
                || !surface.getFluidState().isEmpty() || surface.hasBlockEntity()
                || !level.getBlockState(top.above()).isAir()) return false;
        BlockPos below = top.below();
        if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) return false;
        return replace(level, top, target.defaultBlockState());
    }

    /** Retain the full envelope for vegetation, terrain shaping and ice. */
    static boolean intersectsStructureEnvelope(List<StructureProtection> boxes, BlockPos pos) {
        for (StructureProtection protection : boxes)
            if (protection.bounds().isInside(pos)) return true;
        return false;
    }

    /** Narrow exception for natural wetland sediment inside an audited swamp ruin. */
    static boolean intersectsSedimentProtection(List<StructureProtection> boxes, BlockPos pos) {
        for (StructureProtection protection : boxes) {
            if (!protection.bounds().isInside(pos)) continue;
            // Structory's swamp ruin has broad empty template bounds over this
            // wetland.  Preserve its authored writes, but let normal sediment
            // treatment reach an otherwise untouched bed within those bounds.
            if (!protection.selectiveWetland() || protection.templateWrites()==null
                    || protection.templateWrites().contains(pos.asLong())) return true;
        }
        return false;
    }

    record StructureProtection(BoundingBox bounds, java.util.Set<Long> templateWrites,
                               GenerationStep.Decoration step, boolean selectiveWetland) { }

    private static boolean isEcologyBiomeId(ResourceLocation id) {
        return id.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID) && id.getPath().startsWith("ecology/");
    }

    private static boolean isWetlandBiomeId(ResourceLocation id) {
        return id != null && id.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID)
                && (id.getPath().equals("ecology/freshwater_swamp")
                || id.getPath().equals("ecology/mangrove_swamp"));
    }

    /**
     * Finds the closest planned freshwater cells in a bounded dry-side band.
     * The plan and climate samples are canonical provider data, not live blocks,
     * so the result is invariant to feature and neighbouring-chunk generation order.
     */
    private static FreshwaterWetlandShoulder freshwaterWetlandShoulder(
            NaturalEcology.PlannedWaterLevels plannedWater, int x, int z) {
        for (int distance = 1; distance <= 4; distance++) {
            int level = 0;
            for (int dx = -distance; dx <= distance; dx++) {
                int dz = distance - Math.abs(dx);
                for (int side = 1; side >= (dz == 0 ? 1 : -1); side -= 2) {
                    int next = plannedWater.levelAt(x + dx, z + side * dz);
                    if (next == 0) continue;
                    // Tidal plans use sea level (63). Never cut the divide
                    // between competing water planes at the same distance.
                    if (next <= 63 || (level != 0 && level != next)) return FreshwaterWetlandShoulder.NONE;
                    level = next;
                }
            }
            if (level != 0) return new FreshwaterWetlandShoulder(level, distance);
        }
        return FreshwaterWetlandShoulder.NONE;
    }

    private record FreshwaterWetlandShoulder(int level, int distance) {
        private static final FreshwaterWetlandShoulder NONE = new FreshwaterWetlandShoulder(0, 0);
    }

    /** Removes only a short exposed natural-soil wall above the dry rim. */
    private static boolean lowerFreshwaterWetlandShore(WorldGenLevel level, int x, int z,
                                                        int shoreTop, int oldTop, BlockState originalCap, List<StructureProtection> protectedPieces) {
        BlockPos rim = new BlockPos(x, shoreTop, z);
        if (!isNaturalWetlandSedimentSoil(level.getBlockState(rim)) || !level.getFluidState(rim).isEmpty()
                || !level.getBlockState(rim.below()).isFaceSturdy(level, rim.below(), net.minecraft.core.Direction.UP)
                || intersectsStructureEnvelope(protectedPieces, rim)) return false;
        for (int y = shoreTop + 1; y <= oldTop; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            if (!isNaturalWetlandSedimentSoil(level.getBlockState(pos)) || !level.getFluidState(pos).isEmpty()
                    || intersectsStructureEnvelope(protectedPieces, pos)) return false;
        }
        BlockPos cover = new BlockPos(x, oldTop + 1, z);
        if (!level.getFluidState(cover).isEmpty() || intersectsStructureEnvelope(protectedPieces, cover)) return false;
        BlockState above = level.getBlockState(cover);
        if (!above.isAir() && !removeUnsupportedGrass(level, cover)) return false;
        boolean changed = false;
        for (int y = oldTop; y > shoreTop; y--)
            changed |= level.setBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState(), 2);
        if (changed) level.setBlock(rim, originalCap, 2);
        removeUnsupportedGrass(level, rim.above());
        return changed;
    }

    /** True for a continuous surface-connected water column over the target bed.
     * The caller still confines its use to an actual TD wetland biome, so this
     * never claims an ordinary river, aquifer, or ocean bed.
     */
    private static boolean surfaceWaterCover(WorldGenLevel level, BlockPos bed, int surfaceY) {
        int depth = surfaceY - bed.getY();
        if (depth < 1) return false;
        for (int y = bed.getY() + 1; y <= surfaceY; y++) {
            var fluid = level.getFluidState(new BlockPos(bed.getX(), y, bed.getZ()));
            if (!fluid.is(net.minecraft.world.level.material.Fluids.WATER)) return false;
        }
        return true;
    }

    /** Confirms that a modeled wetland table is still an exposed actual water column. */
    private static boolean modeledWetlandWater(WorldGenLevel level, BlockPos bed, int exclusiveWaterLevel) {
        for (int y = bed.getY() + 1; y < exclusiveWaterLevel; y++) {
            if (!level.getBlockState(new BlockPos(bed.getX(), y, bed.getZ())).is(Blocks.WATER)) return false;
        }
        return !level.getBlockState(new BlockPos(bed.getX(), exclusiveWaterLevel, bed.getZ())).is(Blocks.WATER);
    }

    private static EcologyClassifier.Sample boundaryClimate(WorldGenLevel level, BlockPos target,
                                                              ResourceLocation targetBiome,
                                                              NaturalEcology.SurfaceSample targetSample,
                                                              BoundedSurfaceSampler samples, long seed) {
        SurfaceBoundaryDither.Offset offset = SurfaceBoundaryDither.offset(seed, target.getX(), target.getZ());
        if (offset.x() == 0 && offset.z() == 0) return targetSample.climate();
        int donorX = target.getX() + offset.x(), donorZ = target.getZ() + offset.z();
        ResourceLocation donorBiome = biomeId(level, new BlockPos(donorX, target.getY(), donorZ));
        boolean crossesLandBoundary = donorBiome != null && isEcologyBiomeId(donorBiome)
                && !donorBiome.equals(targetBiome);
        if (!crossesLandBoundary) return targetSample.climate();

        NaturalEcology.SurfaceSample donor = SurfaceBoundaryDither.sampleDonorWithinReferenceTile(
                target.getX(), target.getZ(), donorX, donorZ, TerrainDiffusionConfig.tileSize(),
                () -> samples.sample(donorX, donorZ));
        if (donor == null || donor.terrainBiomeId() != 0 || donor.climate().biomeId() == 0)
            return targetSample.climate();
        return SurfaceBoundaryDither.selectClimate(true, targetSample.climate(), targetSample.elevation(),
                donor.climate(), donor.elevation());
    }

    /**
     * Reuses the same aligned biome/ecology tiles requested by the biome source. The caller rejects
     * cross-reference-tile donors before this cache can request them.
     */
    private static final class BoundedSurfaceSampler {
        private final int tileSize = LocalTerrainProvider.sampleTileSize();
        private final Map<Long, LocalTerrainProvider.HeightmapData> tiles = new HashMap<>();

        NaturalEcology.SurfaceSample sample(int x, int z) {
            int startX = Math.floorDiv(x, tileSize) * tileSize;
            int startZ = Math.floorDiv(z, tileSize) * tileSize;
            long key = ((long) startX << 32) ^ (startZ & 0xffffffffL);
            LocalTerrainProvider.HeightmapData data = tiles.get(key);
            if (data == null) {
                data = LocalTerrainProvider.getInstance().fetchBiomeHeightmap(
                        startZ, startX, startZ + tileSize, startX + tileSize);
                tiles.put(key, data);
            }
            if (data == null || data.ecology == null)
                throw new IllegalStateException("Natural ecology boundary tile unavailable");
            int localX = x - startX, localZ = z - startZ;
            return new NaturalEcology.SurfaceSample(data.ecology.sample(localX, localZ),
                    data.ecology.terrainBiomeId(localX, localZ), data.heightmap[localZ][localX],
                    data.ecology.snowRetention(localX, localZ));
        }
    }

    private static boolean placeSupportedSand(WorldGenLevel level, BlockPos top,
                                              boolean allowImmersiveWeatheringSandySoil) {
        return placeSupportedMineral(level, top, Blocks.SAND.defaultBlockState(),
                Blocks.SANDSTONE.defaultBlockState(), allowImmersiveWeatheringSandySoil);
    }

    private static boolean placeSupportedMineral(WorldGenLevel level, BlockPos top, BlockState mineral, BlockState rock) {
        return placeSupportedMineral(level, top, mineral, rock, false);
    }

    private static boolean placeSupportedMineral(WorldGenLevel level, BlockPos top, BlockState mineral,
                                                  BlockState rock, boolean allowImmersiveWeatheringSandySoil) {
        int layers = 0;
        BlockPos cursor = top;
        while (layers < 3 && isExposedSoil(level.getBlockState(cursor), allowImmersiveWeatheringSandySoil)
                && level.getFluidState(cursor).isEmpty()) {
            layers++;
            cursor = cursor.below();
        }
        if (layers == 0) return false;
        BlockState support = level.getBlockState(cursor);
        boolean sandstoneBase = !support.isFaceSturdy(level, cursor, Direction.UP);
        if (sandstoneBase && (com.github.xandergos.terraindiffusionmc.world.river.WorldNaturalRiverState.version(level.getLevel()) < 10
                || !support.isAir())) return false;
        boolean changed = false;
        cursor = top;
        for (int layer = 0; layer < layers; layer++) {
            // Keep a carved roof's existing shape: stabilize its lowest soil cell,
            // never fill the cave below it or leave a green roof in a mineral biome.
            // A one-cell roof exposes sandstone, as a natural rock overhang would.
            changed |= replace(level, cursor, sandstoneBase && layer == layers - 1
                    ? rock : mineral);
            cursor = cursor.below();
        }
        // Neighbour decoration can spill here before this chunk's surface pass.
        // WG heightmaps stop updating after CARVERS; flags=2 does not run plant survival.
        // Remove only unsupported grass/ferns, never desert shrubs or aquatic plants.
        if (level.getBlockState(top).equals(mineral) || level.getBlockState(top).equals(rock))
            changed |= removeUnsupportedGrass(level, top.above());
        return changed;
    }

    /**
     * Saturated wetland sediment has a shallow profile rather than a one-block
     * cosmetic cap.  This stays deliberately narrower than mineral surface
     * painting: it only follows already selected mud columns and only replaces
     * contiguous natural soft soil beneath their surface.
     */
    private static boolean placeWetlandSediment(WorldGenLevel level, BlockPos top,
                                                List<StructureProtection> protectedStructurePieces) {
        boolean changed = false;
        BlockPos cursor = top;
        for (int layer = 0; layer < 3; layer++) {
            if (intersectsSedimentProtection(protectedStructurePieces, cursor)
                    || !isNaturalWetlandSedimentSoil(level.getBlockState(cursor))
                    || !level.getFluidState(cursor).isEmpty()) break;
            changed |= replace(level, cursor, Blocks.MUD.defaultBlockState());
            cursor = cursor.below();
        }
        return changed;
    }

    private static boolean removeUnsupportedGrass(WorldGenLevel level, BlockPos pos) {
        BlockState plant = level.getBlockState(pos);
        if (!(plant.is(Blocks.SHORT_GRASS) || plant.is(Blocks.TALL_GRASS)
                || plant.is(Blocks.FERN) || plant.is(Blocks.LARGE_FERN) || plant.is(GRASS) || plant.is(FERN)))
            return false;
        if (plant.hasProperty(DoublePlantBlock.HALF)
                && plant.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
            BlockState upper = level.getBlockState(pos.above());
            if (upper.is(plant.getBlock()) && upper.hasProperty(DoublePlantBlock.HALF)
                    && upper.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER)
                level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), 2);
        }
        return level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
    }

    private static boolean placeGlacialCap(WorldGenLevel level, BlockPos top, GlacialSurface.Column ice,
                                           List<StructureProtection> structures) {
        // Validate the entire column and its support before changing anything.
        // Leave shallow cave roofs, water, ores and structure foundations intact.
        if (top.getY() - ice.thickness() < level.getMinBuildHeight()) return false;
        for (int depth = 0; depth <= ice.thickness(); depth++) {
            BlockPos pos = top.below(depth);
            BlockState state = level.getBlockState(pos);
            if (!(state.is(Blocks.STONE) || state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                    || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.GRAVEL)
                    || state.is(Blocks.ANDESITE) || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE))
                    || intersectsStructureEnvelope(structures, pos)) return false;
        }
        for (int depth = ice.thickness() - 1; depth >= 0; depth--) {
            Block block;
            if (depth < ice.cut()) block = Blocks.AIR;
            else if (ice.cap() == GlacialSurface.Cap.MORAINE) block = Blocks.GRAVEL;
            else if (depth == 0 && ice.cap() == GlacialSurface.Cap.FIRN) block = Blocks.SNOW_BLOCK;
            else if (depth >= 3 || ice.cut() > 0) block = Blocks.BLUE_ICE;
            else block = Blocks.PACKED_ICE;
            replace(level, top.below(depth), block.defaultBlockState());
        }
        return true;
    }

    private static boolean isExposedSoil(BlockState state) {
        return isExposedSoil(state, false);
    }

    private static boolean isExposedSoil(BlockState state, boolean allowImmersiveWeatheringSandySoil) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.PODZOL) || state.is(Blocks.SAND)
                || allowImmersiveWeatheringSandySoil && isImmersiveWeatheringSandySoil(state);
    }

    private static boolean isNaturalWetlandSedimentSoil(BlockState state) {
        return state.is(Blocks.MUD) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL);
    }

    private static boolean isImmersiveWeatheringSandySoil(BlockState state) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return IW_SANDY_DIRT.equals(id) || IW_GRASSY_SANDY_DIRT.equals(id);
    }

    private static boolean narrowDryTurfProjection(WorldGenLevel level, BlockPos top,
                                                    boolean ordinaryBeachTurf,
                                                    DryShoreSurfaceSnapshot surfaces) {
        if (!level.getFluidState(top).isEmpty() || !level.getFluidState(top.above()).isEmpty())
            return false;
        int mineral = 0, organic = 0;
        surfaces.capture(level, top);
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            SurfaceCell neighbour = surfaces.get(level, top.getX() + direction.getStepX(),
                    top.getZ() + direction.getStepZ());
            if (Math.abs(neighbour.y() - top.getY()) > 1 || neighbour.wet()) continue;
            if (neighbour.state().is(Blocks.SAND)) mineral++;
            else if (isDryOrganicSoil(neighbour.state())) organic++;
        }
        return ordinaryBeachTurf
                ? ShoreTurfPolicy.replaceVanillaBeachTurf(true, false, mineral, organic)
                : ShoreTurfPolicy.replaceNarrowDryTurfProjection(true, mineral, organic);
    }

    private static boolean isDryOrganicSoil(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL);
    }

    /** Captures a surface cell before this feature can repaint it during this pass. */
    private static final class DryShoreSurfaceSnapshot {
        private final Map<Long, SurfaceCell> cells = new HashMap<>();

        void capture(WorldGenLevel level, BlockPos pos) {
            get(level, pos.getX(), pos.getZ());
        }

        SurfaceCell get(WorldGenLevel level, int x, int z) {
            long key = ((long) x << 32) ^ (z & 0xffffffffL);
            SurfaceCell cached = cells.get(key);
            if (cached != null) return cached;
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
            BlockPos pos = new BlockPos(x, y, z);
            SurfaceCell sampled = new SurfaceCell(y, level.getBlockState(pos),
                    !level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.above()).isEmpty());
            cells.put(key, sampled);
            return sampled;
        }
    }

    private record SurfaceCell(int y, BlockState state, boolean wet) { }

    private static boolean replace(WorldGenLevel level, BlockPos pos, BlockState state) {
        if (level.getBlockState(pos).equals(state)) return false;
        return level.setBlock(pos, state, 2);
    }
}
