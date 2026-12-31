package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.structure.StructurePieceOccupancy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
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
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Applies climate-driven soils before vegetation, including naturally flooded wetland beds. */
public final class EcoSurfaceFeature extends Feature<NoneFeatureConfiguration> {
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
        int reliefScale = Realism.enabled(generator) ? WorldScaleManager.getCurrentScale() : 0;
        var source = reliefScale > 0 ? TerrainDiffusionBiomeSources.find(generator.getBiomeSource()) : null;
        boolean independent = source != null && source.independentBiomes();
        int naturalProfile = independent ? source.naturalTerrainProfile() : 0;
        int habitatRevision = independent ? source.habitatRevision() : 0;
        boolean habitats = habitatRevision >= 1;
        boolean tracing = HabitatTrace.enabled();
        var pattern = tracing ? new FeatureEcologyMath.SoilTrace() : null;
        int startX = context.origin().getX();
        int startZ = context.origin().getZ();
        BoundedSurfaceSampler boundarySamples = new BoundedSurfaceSampler();
        NaturalEcology.PlannedWaterLevels plannedWater = NaturalEcology.plannedWaterLevels(generator);
        var water = plannedWater == null ? null : new FeatureEcologyMath.WetlandSearch(plannedWater::levelAt);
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
        List<StructureProtection> protectedStructurePieces = structurePieces(level, owner, chunkX, chunkZ);
        // A feature can also be invoked through /place or at an arbitrary offset.
        // Only inspect detached rocks in the chunk being generated at its own origin.
        List<BlockPos> hollowCaps = naturalProfile == 6 && level instanceof WorldGenRegion region
                && startX == region.getCenter().getMinBlockX() && startZ == region.getCenter().getMinBlockZ()
                ? new ArrayList<>() : null;
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int x = startX + localX;
                int z = startZ + localZ;
                int topY = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
                BlockPos top = new BlockPos(x, topY, z);
                boolean trace = tracing && HabitatTrace.watches(x, z);
                if (trace) HabitatTrace.record(x, topY, z, "soil.before", level.getBlockState(top)
                        + " above=" + level.getBlockState(top.above()) + " surfaceY=" + surfaceY);
                boolean waterCover = surfaceWaterCover(level, top, surfaceY);
                if (!level.getFluidState(top).isEmpty()) continue;
                NaturalEcology.SurfaceSample surfaceSample = NaturalEcology.reliefSample(generator, x, z, reliefScale);
                if (surfaceSample == null) continue;
                EcologyClassifier.Sample sample = surfaceSample.climate();
                int localWaterLevel = plannedWater == null ? 0 : plannedWater.levelAt(x, z);
                if (water != null) water.reset(x, z, localWaterLevel);
                boolean checkBank = !waterCover && localWaterLevel == 0
                        && water != null && sample.marineInfluence() < .35F && sample.slope() <= .35F
                        && isNaturalWetlandSedimentSoil(level.getBlockState(top));
                int shoulder = checkBank ? water.shoulder() : 0;
                int shoreTop = FeatureEcologyMath.freshwaterWetlandShoreTop(topY, shoulder,
                        shoulder == 0 ? 0 : water.distance(), sample.marineInfluence(), sample.slope(),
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
                        && ShoreClassifier.isGravel(surfaceSample.terrainBiomeId())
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
                boolean traceSoil = tracing && HabitatTrace.watchesSoil(x, z);
                float exposure = (trace || traceSoil) && source != null && source.ecologyShowcase().isEmpty()
                        ? NaturalEcology.sampleOpenWaterFraction(generator, x, z) : 0F;
                if (trace) HabitatTrace.record(x, topY, z, "soil.local", currentBiome + " " + sample
                        + " terrain=" + surfaceSample.terrainBiomeId() + " openWater=" + exposure
                        + " localWater=" + localWaterLevel + " bank=" + shoulder
                        + " distance=" + (water == null ? 0 : water.distance()));
                if (surfaceY > topY && !wetlandBiome && !modeledWetlandWater) continue;
                if (surfaceY > topY && !waterCover) continue;
                BlockState surface = level.getBlockState(top);
                if (hollowCaps != null && surfaceY == topY && topY > 63 && level.isEmptyBlock(top.below()))
                    hollowCaps.add(top);
                // Retained vanilla beach quart cells normally bypass the ecology
                // palette. Repair only an exposed grass pad already enclosed by
                // dry beach sand, then leave every other vanilla-beach material
                // to its original surface rule.
                boolean ordinaryBeachTurf = net.minecraft.world.level.biome.Biomes.BEACH.location().equals(currentBiome)
                        && surface.is(Blocks.GRASS_BLOCK);
                if (ordinaryBeachTurf && !dryShore && !dryOriginalLandBeach) {
                    if (intersectsStructureEnvelope(protectedStructurePieces, top)) continue;
                    if (narrowDryTurfProjection(level, top, true, dryShoreSurfaces))
                        changed |= placeSupportedSand(level, top, false);
                    continue;
                }
                if (!dryShore && !dryGravelShore && !dryOriginalLandBeach && !riverOverlay
                        && (currentBiome == null || !isEcologyBiomeId(currentBiome))) continue;
                boolean upland = reliefScale > 0 && !waterCover && localWaterLevel == 0 && !wetlandBiome
                        && !riverOverlay && !dryOriginalLandBeach && !dryShore && !dryGravelShore
                        && currentBiome != null && isEcologyBiomeId(currentBiome)
                        && !currentBiome.getPath().equals("ecology/reed_marsh");
                // Ice can overlie exposed stone, which deliberately bypasses the soil palette.
                if (sample.biomeId() == 19 && surfaceSample.terrainBiomeId() == 0
                        && currentBiome != null && isEcologyBiomeId(currentBiome)
                        && currentBiome.getPath().equals("ecology/glacial_highlands")
                        && surfaceY == topY && !waterCover && localWaterLevel == 0
                        && level.getBlockState(top.above()).isAir()) {
                    GlacialSurface.Column ice = GlacialSurface.column(sample, surfaceSample.snowRetention(),
                            surfaceSample.elevation(), level.getSeed(), x, z, WorldScaleManager.getCurrentScale());
                    if (ice.thickness() > 0 && placeGlacialCap(level, top, ice, protectedStructurePieces, reliefScale > 0)) {
                        changed = true;
                        if (upland && ice.cap() == GlacialSurface.Cap.MORAINE)
                            WeatheredSurface.shape(level, top, surfaceSample, reliefScale, protectedStructurePieces, false, naturalProfile);
                        continue;
                    }
                }
                if (upland && WeatheredSurface.rock(surface)) {
                    changed |= WeatheredSurface.shape(level, top, surfaceSample, reliefScale, protectedStructurePieces, false, naturalProfile);
                    if (trace) HabitatTrace.record(x, topY, z, "soil.weathered", level.getBlockState(top).toString());
                    continue;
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
                        level.getSeed(), x, z, WorldScaleManager.getCurrentScale(), pattern);
                var firstPalette = material;
                if (trace) HabitatTrace.record(x, topY, z, "soil.palette", material + " " + sample + " pattern="
                        + (dryGravelShore || dryShore || dryOriginalLandBeach ? "shore" : pattern.soil));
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
                    nearbyWaterLevel = habitats ? water.nearest() : plannedWater.nearestLevel(x, z, 8);
                FeatureEcologyMath.PlannedWetlandMargin wetlandMargin =
                        FeatureEcologyMath.plannedWetlandMargin(topY, nearbyWaterLevel);
                boolean preserveMineralShore = surface.is(Blocks.SAND)
                        || material == FeatureEcologyMath.SurfaceMaterial.SAND
                        || dryShore || dryGravelShore;
                String comparison = null;
                if (traceSoil
                        && (wetlandBiome || currentBiome != null && currentBiome.getPath().equals("ecology/reed_marsh")
                        || surfaceSample.climate().moisture() < .42f || dryShore || dryOriginalLandBeach)) {
                    var local = surfaceSample.climate();
                    boolean ground = surfaceY == topY && !waterCover
                            && (surface.is(Blocks.GRASS_BLOCK) || surface.is(Blocks.DIRT))
                            && level.getBlockState(top.above()).isAir();
                    boolean protectedTop = intersectsStructureEnvelope(protectedStructurePieces, top);
                    boolean dry = independent && upland && ground && !protectedTop && nearbyWaterLevel == 0
                            && surfaceSample.terrainBiomeId() == 0 && wetland.total() < .05f
                            && WetlandEcology.weights(local).total() < .05f && local.moisture() < .38f;
                    comparison = "land biome=" + currentBiome + " terrain=" + surfaceSample.terrainBiomeId()
                            + " id=" + local.biomeId() + " elevation=" + surfaceSample.elevation()
                            + " t=" + local.temperature() + " m=" + local.moisture()
                            + " slope=" + local.slope() + " trees=" + local.treeCover()
                            + " exposure=" + exposure + " wet=" + local.wetness()
                            + " dt=" + sample.temperature() + " dm=" + sample.moisture()
                            + " dtrees=" + sample.treeCover() + " donor=" + (sample != local)
                            + " soil=" + (dryShore || dryGravelShore || dryOriginalLandBeach ? "shore" : pattern.soil)
                            + " before=" + BuiltInRegistries.BLOCK.getKey(surface.getBlock())
                            + " base=" + firstPalette + " rim=" + material + " dry=" + dry + " protected=" + protectedTop
                            + " support=" + (dry && traceSandSupport(level, top, protectedStructurePieces))
                            + " water=" + nearbyWaterLevel + " localWater=" + localWaterLevel + " bank=" + checkBank
                            + (water == null ? "" : water.observedPlan());
                    if (dry) {
                        var terrain = surfaceSample.trace();
                        comparison += " marine=" + local.marineInfluence()
                                + " erosion=" + terrain.erosion() + " slide=" + terrain.slide()
                                + " sediment=" + terrain.sediment() + " coarse=" + terrain.coarse()
                                + " below=" + BuiltInRegistries.BLOCK.getKey(level.getBlockState(top.below()).getBlock())
                                + " protectedBelow=" + intersectsStructureEnvelope(protectedStructurePieces, top.below());
                    }
                    if (protectedTop && !(wetlandMargin == FeatureEcologyMath.PlannedWetlandMargin.MUD && !preserveMineralShore))
                        HabitatTrace.record(x, topY, z, "soil.compare", comparison + " skip=protected");
                }
                if (wetlandMargin == FeatureEcologyMath.PlannedWetlandMargin.MUD && !preserveMineralShore) {
                    // Dry wetland cores remain mud.  This happens before the
                    // climate palette so coastal mud reaches mineral sand without
                    // an artificial grass ribbon.
                    changed |= placeWetlandSediment(level, top, protectedStructurePieces);
                } else {
                    // Dry mineral and palette writes retain the conservative
                    // whole structure envelope.  Only wetland sediment may use
                    // a known Structory template's empty cells.
                    if (intersectsStructureEnvelope(protectedStructurePieces, top)) continue;
                    if (material == FeatureEcologyMath.SurfaceMaterial.SAND) {
                        changed |= placeSupportedSand(level, top, allowImmersiveWeatheringSandySoil);
                        if (trace) HabitatTrace.record(x, topY, z, "soil.placed", material + " actual=" + level.getBlockState(top));
                        if (upland && nearbyWaterLevel == 0 && sample.marineInfluence() < .05f)
                            changed |= WeatheredSurface.shape(level, top, surfaceSample, reliefScale, protectedStructurePieces, false, naturalProfile);
                    } else if (dryGravelShore) {
                        changed |= placeSupportedMineral(level, top, Blocks.GRAVEL.defaultBlockState(), Blocks.STONE.defaultBlockState());
                        if (trace) HabitatTrace.record(x, topY, z, "soil.placed", material + " actual=" + level.getBlockState(top));
                    } else {
                        if (independent && upland && nearbyWaterLevel == 0 && wetland.total() < .05f
                                && surfaceSample.terrainBiomeId() == 0 && material == FeatureEcologyMath.SurfaceMaterial.GRASS) {
                            var stand = StandClimate.at(surfaceSample.climate(), surfaceSample.elevation(),
                                    surfaceSample.hillslope(), level.getSeed(), x, z, reliefScale);
                            if (stand != null) {
                                material = stand.soil(material);
                                if (naturalProfile == 6 && stand.clearing() <= .5f)
                                    material = FeatureEcologyMath.warmForestFloor(material, surfaceSample.climate(),
                                            stand.patch(), level.getSeed(), x, z, reliefScale);
                            }
                        }
                        // Authorize the original cap before the palette replaces it.
                        // Reuse the bank search, without changing the water level used
                        // by forest soil, weathering or subsequent vegetation.
                        float deficit = 0;
                        if (habitatRevision == TerrainDiffusionBiomeSource.DRYLAND_HABITAT_REVISION
                                && upland && nearbyWaterLevel == 0
                                && surfaceSample.terrainBiomeId() == 0 && checkBank && water.distance() == 0
                                && material == FeatureEcologyMath.SurfaceMaterial.GRASS
                                && (surface.is(Blocks.GRASS_BLOCK) || surface.is(Blocks.DIRT))) {
                            deficit = DrylandSoil.deficit(surfaceSample.climate(), sample);
                        }
                        if (comparison != null) comparison += " stand=" + material + " deficit=" + deficit;
                        BlockState target = switch (material) {
                            case COARSE_DIRT -> Blocks.COARSE_DIRT.defaultBlockState();
                            case PODZOL -> Blocks.PODZOL.defaultBlockState();
                            case GRAVEL -> Blocks.GRAVEL.defaultBlockState();
                            case STONE -> Blocks.STONE.defaultBlockState();
                            default -> Blocks.GRASS_BLOCK.defaultBlockState();
                        };
                        changed |= replace(level, top, target);
                        if (trace) HabitatTrace.record(x, topY, z, "soil.placed", material + " actual=" + level.getBlockState(top));
                        if (upland && !preserveMineralShore && nearbyWaterLevel == 0)
                            changed |= WeatheredSurface.shape(level, top, surfaceSample, reliefScale,
                                    protectedStructurePieces, independent, naturalProfile, deficit, plannedWater,
                                    habitatRevision == TerrainDiffusionBiomeSource.DRYLAND_HABITAT_REVISION);
                    }
                }
                if (trace) HabitatTrace.record(x, topY, z, "soil.weathered", level.getBlockState(top)
                        + " chosen=" + material + " water=" + nearbyWaterLevel + " wetland=" + wetland.total());
                if (comparison != null) HabitatTrace.record(x, topY, z, "soil.compare",
                        comparison + " chosen=" + material + " after="
                        + BuiltInRegistries.BLOCK.getKey(level.getBlockState(top).getBlock()));
                // A neighbouring patch can arrive before this chunk paints its soil.
                // Use the same shaped-water factor as the later native Greeneries writer.
                if (GreeneriesSoilPolicy.nativeWorldgenPolicyEnabled()) {
                    int coverWaterLevel = nearbyWaterLevel > 0 || plannedWater == null
                            ? nearbyWaterLevel : habitats ? water.nearest() : plannedWater.nearestLevel(x, z, 8);
                    float chance = GreeneriesSoilPolicy.acceptance(level.getBlockState(top))
                            * FeatureEcologyMath.coldGroundcoverAcceptance(surfaceSample.climate().temperature())
                            * FeatureEcologyMath.plannedWetlandGroundcoverFactor(topY, coverWaterLevel);
                    if (!GreeneriesSoilPolicy.acceptsColumn(level.getSeed(), x, z, chance))
                        changed |= removeUnsupportedGrass(level, top.above());
                }
            }
        }
        // The carver can leave a single detached cap. Settle its final rock
        // material before vegetation, after all soil writes in the owner chunk.
        if (hollowCaps != null) for (BlockPos cap : hollowCaps)
            changed |= WeatheredSurface.settleFragment(level, cap, protectedStructurePieces);
        return changed;
    }

    private static ResourceLocation biomeId(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).unwrapKey()
                .map(key -> key.location())
                .orElse(null);
    }

    static List<StructureProtection> structurePieces(WorldGenLevel level, ChunkAccess owner,
                                                      int chunkX, int chunkZ) {
        List<StructureProtection> boxes = new ArrayList<>();
        int minX=chunkX<<4, minZ=chunkZ<<4;
        addStructurePieces(level, boxes, owner.getAllStarts().values(), minX, minZ);
        for (var entry : owner.getAllReferences().entrySet()) {
            for (long packedReference : entry.getValue()) {
                int referenceX = ChunkPos.getX(packedReference);
                int referenceZ = ChunkPos.getZ(packedReference);
                ChunkAccess source = referenceX == chunkX && referenceZ == chunkZ
                        ? owner : level.getChunk(referenceX, referenceZ, ChunkStatus.STRUCTURE_STARTS, false);
                if (source == null) continue;
                StructureStart start = source.getStartForStructure(entry.getKey());
                if (start != null) addStructurePieces(level, boxes, List.of(start), minX, minZ);
            }
        }
        return boxes;
    }

    private static void addStructurePieces(WorldGenLevel level, List<StructureProtection> boxes,
                                           Iterable<StructureStart> starts, int chunkMinX, int chunkMinZ) {
        for (StructureStart start : starts) {
            if (start == null || !start.isValid()) continue;
            ResourceLocation id = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .getKey(start.getStructure());
            boolean selectivelyUnprotectWetlandBed = STRUCTORY_SWAMP_RUIN.equals(id);
            for (StructurePiece piece : start.getPieces()) {
                var bounds=piece.getBoundingBox();
                if (bounds.maxX()<chunkMinX || bounds.minX()>chunkMinX+15
                        || bounds.maxZ()<chunkMinZ || bounds.minZ()>chunkMinZ+15) continue;
                var templateWrites=selectivelyUnprotectWetlandBed
                        ? StructurePieceOccupancy.templateWritePositions(piece) : null;
                boxes.add(new StructureProtection(piece, templateWrites));
            }
        }
    }

    /** The prior conservative guard for every non-sediment surface write. */
    static boolean intersectsStructureEnvelope(List<StructureProtection> boxes, BlockPos pos) {
        for (StructureProtection protection : boxes)
            if (protection.piece().getBoundingBox().isInside(pos)) return true;
        return false;
    }

    /** Narrow exception for natural wetland sediment inside an audited swamp ruin. */
    static boolean intersectsSedimentProtection(List<StructureProtection> boxes, BlockPos pos) {
        for (StructureProtection protection : boxes) {
            if (!protection.piece().getBoundingBox().isInside(pos)) continue;
            // Structory's swamp ruin has broad empty template bounds over this
            // wetland.  Preserve its authored writes, but let normal sediment
            // treatment reach an otherwise untouched bed within those bounds.
            if (protection.templateWrites()==null || protection.templateWrites().contains(pos.asLong())) return true;
        }
        return false;
    }

    record StructureProtection(StructurePiece piece, java.util.Set<Long> templateWrites) { }

    private static boolean isEcologyBiomeId(ResourceLocation id) {
        return id.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID) && id.getPath().startsWith("ecology/");
    }

    private static boolean isWetlandBiomeId(ResourceLocation id) {
        return id != null && id.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID)
                && (id.getPath().equals("ecology/freshwater_swamp")
                || id.getPath().equals("ecology/mangrove_swamp"));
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

    /** Observation only. Do not project a sand layer across a protected cell or an unstable floor. */
    private static boolean traceSandSupport(WorldGenLevel level, BlockPos top, List<StructureProtection> pieces) {
        if (intersectsStructureEnvelope(pieces, top.below()) || intersectsStructureEnvelope(pieces, top.below(2)))
            return false;
        BlockPos cursor = top;
        for (int i = 0; i < 3 && isExposedSoil(level.getBlockState(cursor))
                && level.getFluidState(cursor).isEmpty(); i++) cursor = cursor.below();
        return level.getBlockState(cursor).isFaceSturdy(level, cursor, Direction.UP);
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

    private static boolean grassOrFern(BlockState plant) {
        return plant.is(Blocks.SHORT_GRASS) || plant.is(Blocks.TALL_GRASS)
                || plant.is(Blocks.FERN) || plant.is(Blocks.LARGE_FERN) || plant.is(GRASS) || plant.is(FERN);
    }

    /** Only a complete, dry patch from earlier decoration can yield to the owner's terrain. */
    static int earlyGrassHeight(WorldGenLevel level, BlockPos pos, List<StructureProtection> structures) {
        BlockState plant = level.getBlockState(pos);
        if (!grassOrFern(plant) || !plant.getFluidState().isEmpty()
                || intersectsStructureEnvelope(structures, pos)) return 0;
        if (!plant.hasProperty(DoublePlantBlock.HALF)) return 1;
        if (plant.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER) return 0;
        BlockPos high = pos.above();
        BlockState upper = level.getBlockState(high);
        return upper.is(plant.getBlock()) && upper.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER
                && upper.getFluidState().isEmpty() && !intersectsStructureEnvelope(structures, high) ? 2 : 0;
    }

    static boolean removeUnsupportedGrass(WorldGenLevel level, BlockPos pos) {
        BlockState plant = level.getBlockState(pos);
        if (!grassOrFern(plant)) return false;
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
                                           List<StructureProtection> structures, boolean foldedBeds) {
        // Validate the entire column and its support before changing anything.
        // Leave shallow cave roofs, water, ores and structure foundations intact.
        if (top.getY() - ice.thickness() < level.getMinBuildHeight()) return false;
        for (int depth = 0; depth <= ice.thickness(); depth++) {
            BlockPos pos = top.below(depth);
            BlockState state = level.getBlockState(pos);
            if (!(state.is(Blocks.STONE) || state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                    || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.GRAVEL)
                    || state.is(Blocks.ANDESITE) || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE)
                    || foldedBeds && state.is(Blocks.TUFF))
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
