package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import java.util.List;

/**
 * Late, once-per-chunk treatment of the shore and shallow marine apron.
 * The source is a fixed kernel over immutable ecology data, so quart biome
 * ownership and pre-existing sand/dirt cannot make one-block material checks.
 */
public final class EcoCoastalSedimentFeature extends Feature<NoneFeatureConfiguration> {
    private static final ResourceLocation GRAVEL_BEACH =
            ResourceLocation.fromNamespaceAndPath("terralith", "gravel_beach");
    private static final ResourceLocation IMMERSIVE_WEATHERING_SILT =
            ResourceLocation.fromNamespaceAndPath("immersive_weathering", "silt");

    public EcoCoastalSedimentFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        WorldGenLevel level = context.level();
        ChunkGenerator generator = context.chunkGenerator();
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        if (source == null || !source.naturalBiomes() || !source.ecologyShowcase().isEmpty()) return false;
        int startX = context.origin().getX();
        int startZ = context.origin().getZ();
        int chunkX = Math.floorDiv(startX, 16);
        int chunkZ = Math.floorDiv(startZ, 16);
        ChunkAccess owner = level.getChunk(chunkX, chunkZ);
        List<EcoSurfaceFeature.StructureProtection> protectedPieces =
                EcoSurfaceFeature.structurePieces(level, owner, chunkX, chunkZ);
        CoastalContext samples = new CoastalContext(generator);
        // Keep the feature load-order safe for worlds without Immersive
        // Weathering: clay is the closest vanilla non-falling fine sediment.
        BlockState silt = BuiltInRegistries.BLOCK.getOptional(IMMERSIVE_WEATHERING_SILT)
                .orElse(Blocks.CLAY).defaultBlockState();
        int seaLevel = generator.getSeaLevel();
        boolean independent = source.independentBiomes();
        boolean shelf = independent && source.naturalTerrainProfile() == 6;
        boolean preserveRiverSand = WorldSurfaceRiverState.version(level.getLevel()) >= 9;
        boolean changed = StreamsWetlandCleanup.clean(level, generator, startX, startZ, protectedPieces);
        for (int localZ = 0; localZ < 16; localZ++) for (int localX = 0; localX < 16; localX++) {
            int x = startX + localX, z = startZ + localZ;
            Bed bed = shallowBed(level, x, z, seaLevel, silt, shelf ? 6 : 4);
            if (bed == null) bed = bareShore(level, x, z, seaLevel, independent);
            if (bed == null || EcoSurfaceFeature.intersectsSedimentProtection(protectedPieces, bed.pos())) continue;
            if (independent && bed.depth() > 0 && SurfaceRiverCurrents.get(owner, localX, localZ) != null) continue;
            if (bed.depth() == 0 || bed.state().is(Blocks.GRAVEL) || bed.depth() > 4) {
                // Only extend the mineral apron. Mud, clay, mangrove and other beds
                // beyond the former limit retain their original ownership.
                if (bed.depth() <= 4 || bed.state().is(Blocks.SAND) || bed.state().is(Blocks.GRAVEL))
                    changed |= dressMineral(level, samples, bed, protectedPieces, independent, shelf);
                continue;
            }
            CoastalContext.Sample support = samples.sedimentSample(x, z, level.getSeed());
            // Mangrove habitat can extend inland. Its presence alone does not
            // turn an enclosed forest pool into a marine sand apron.
            if (!support.sedimentMarineBed()) {
                // A cave carver can open a riparian grass cap to aquifer water.
                // Dress only its exposed soil (or the single-block sand veneer
                // on soil); keep deep mineral deposits and natural gravel/clay.
                if (isForestPoolBed(level, bed)) {
                    float fines = FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x504f4e44434c4159L, x, z, 7);
                    BlockState target = fines > .71F ? Blocks.CLAY.defaultBlockState() : Blocks.MUD.defaultBlockState();
                    changed |= level.setBlock(bed.pos(), target, 2);
                }
                continue;
            }
            long seed = level.getSeed();
            FeatureEcologyMath.CoastalSediment material = sedimentAt(support, bed.depth(), seed, x, z);
            if (material == FeatureEcologyMath.CoastalSediment.NONE) {
                if (!bed.state().is(Blocks.SAND)) continue;
                // Surface rivers use source water too. Check the carver's mark
                // only for mineral dressing, after mangrove sediment has priority.
                if (preserveRiverSand) {
                    var river = SurfaceRiverCurrents.get(owner, localX, localZ);
                    if (river != null && CoastalSubstrate.matchesRiverBed(bed.pos().getY(), bed.depth(),
                            river.bedY(), river.waterY())) continue;
                }
                changed |= dressMineral(level, samples, bed, protectedPieces, independent, shelf);
                continue;
            }
            int sx = x + FeatureEcologyMath.contactOffset(seed ^ 0x53414e4458L, x, z);
            int sz = z + FeatureEcologyMath.contactOffset(seed ^ 0x53414e445aL, x, z);
            if (sx != x || sz != z) {
                CoastalContext.Sample nearby = samples.sedimentSample(sx, sz, seed);
                if (nearby.sedimentMarineBed()) {
                    // Use the destination depth on both samples. Dither the horizontal
                    // contact without importing a deep- or dry-bed material.
                    material = FeatureEcologyMath.mixSandContact(material,
                            sedimentAt(nearby, bed.depth(), seed, sx, sz));
                }
            }
            BlockState target = switch (material) {
                case MUD -> Blocks.MUD.defaultBlockState();
                case SILT -> silt;
                case SAND -> Blocks.SAND.defaultBlockState();
                case NONE -> throw new IllegalStateException("handled coastal sediment");
            };
            // Use the actual falling-block rule: mud supports sand despite its
            // recessed top face, while air, fluid and replaceable cells do not.
            if (target.getBlock() instanceof net.minecraft.world.level.block.FallingBlock && net.minecraft.world.level.block.FallingBlock.isFree(
                    level.getBlockState(bed.pos().below()))) continue;
            if (!bed.state().equals(target)) changed |= level.setBlock(bed.pos(), target, 2);
        }
        return changed;
    }

    private static Bed bareShore(WorldGenLevel level, int x, int z, int seaLevel, boolean independent) {
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        if (y < seaLevel - 1 || y > seaLevel + 6) return null;
        BlockPos pos = new BlockPos(x, y, z);
        BlockState cap = level.getBlockState(pos);
        if (!cap.is(Blocks.SAND) && !cap.is(Blocks.GRAVEL)
                && !(independent && (cap.is(Blocks.GRASS_BLOCK) || cap.is(Blocks.DIRT) || cap.is(Blocks.COARSE_DIRT)))) return null;
        return level.getBlockState(pos.above()).isAir() ? new Bed(pos, cap, 0) : null;
    }

    private static boolean dressMineral(WorldGenLevel level, CoastalContext samples, Bed bed,
                                        List<EcoSurfaceFeature.StructureProtection> pieces, boolean independent, boolean shelf) {
        BlockPos pos = bed.pos();
        if (EcoSurfaceFeature.intersectsStructureEnvelope(pieces, pos)) return false;
        var biome = level.getBiome(pos);
        boolean water = biome.is(Biomes.OCEAN) || biome.is(Biomes.COLD_OCEAN);
        boolean shore = biome.is(Biomes.STONY_SHORE) || biome.is(Biomes.BEACH)
                || (independent ? biome.is(Biomes.SNOWY_BEACH)
                : biome.unwrapKey().map(key -> GRAVEL_BEACH.equals(key.location())).orElse(false));
        if (independent) water |= biome.is(Biomes.LUKEWARM_OCEAN) || biome.is(Biomes.WARM_OCEAN)
                || biome.is(Biomes.FROZEN_OCEAN);
        if (!shore && !water) return false;
        // Leave flowing water and covered columns alone.
        if (bed.depth() > 0) {
            if (!level.getBlockState(pos.above(bed.depth() + 1)).isAir()) return false;
            for (int step = 1; step <= bed.depth(); step++)
                if (!level.getFluidState(pos.above(step)).isSource()) return false;
        }
        int x = pos.getX(), z = pos.getZ();
        NaturalEcology.SurfaceSample original = samples.surface(x, z);
        if (original == null || original.climate().biomeId() != 0) return false;
        short id = original.terrainBiomeId();
        CoastalSubstrate.Zone zone = null;
        if (independent) {
            if (id >= 0 || ShoreClassifier.isIndependentOcean(id) && bed.depth() == 0) return false;
        } else if (id == ShoreClassifier.STONY_SHORE) zone = CoastalSubstrate.Zone.ROCK;
        else if (ShoreClassifier.isGravel(id)) zone = CoastalSubstrate.Zone.SHINGLE;
        else if (id == ShoreClassifier.BEACH) zone = CoastalSubstrate.Zone.BEACH;
        else if (water && bed.depth() > 0 && id == 0 && original.elevation() < 0)
            zone = biome.is(Biomes.COLD_OCEAN) ? CoastalSubstrate.Zone.COLD : CoastalSubstrate.Zone.TEMPERATE;
        else return false;

        long seed = level.getSeed();
        var support = samples.sedimentSample(x, z, seed);
        if (support.peak() > .03F || !support.nextToMarineBed()) return false;
        var material = shelf
                ? CoastalSubstrate.shelf(id, support.rockFraction(), support.gravelFraction(), bed.depth(),
                        original.climate().slope(), seed, x, z)
                : independent
                ? CoastalSubstrate.independent(id, support.rockFraction(), support.gravelFraction(), bed.depth(), seed, x, z)
                : CoastalSubstrate.select(zone, support.rockFraction(), support.gravelFraction(), bed.depth(), seed, x, z);
        BlockState target = switch (material) {
            case KEEP -> bed.state();
            case SAND -> Blocks.SAND.defaultBlockState();
            case GRAVEL -> Blocks.GRAVEL.defaultBlockState();
            case STONE -> Blocks.STONE.defaultBlockState();
            case ANDESITE -> Blocks.ANDESITE.defaultBlockState();
        };
        if (target.equals(bed.state()) || net.minecraft.world.level.block.FallingBlock.isFree(
                level.getBlockState(pos.below()))) return false;
        return level.setBlock(pos, target, 2);
    }

    private static FeatureEcologyMath.CoastalSediment sedimentAt(CoastalContext.Sample support, int depth,
                                                                  long seed, int x, int z) {
        return FeatureEcologyMath.ditheredCoastalSediment(support.weighted(), support.peak(), depth,
                support.concavity(), FeatureEcologyMath.broadPatch(seed ^ 0x434F4153544CL, x, z, 48),
                seed, x, z);
    }

    private static boolean isForestPoolBed(WorldGenLevel level, Bed bed) {
        BlockState soil = bed.state().is(Blocks.SAND) ? level.getBlockState(bed.pos().below()) : bed.state();
        if (!soil.is(Blocks.DIRT) && !soil.is(Blocks.GRASS_BLOCK)
                && !soil.is(Blocks.COARSE_DIRT) && !soil.is(Blocks.PODZOL)) return false;
        return level.getBiome(bed.pos()).unwrapKey().map(key -> key.location())
                .filter(id -> id.getNamespace().equals(TerrainDiffusionLifecycle.MOD_ID))
                .map(id -> switch (id.getPath()) {
                    case "ecology/riparian_forest", "ecology/freshwater_swamp", "ecology/mangrove_swamp" -> true;
                    default -> false;
                }).orElse(false);
    }

    private static Bed shallowBed(WorldGenLevel level, int x, int z, int seaLevel, BlockState silt, int maxDepth) {
        // Sea level is the exclusive top boundary: generated ocean water ends at seaLevel - 1.
        if (level.getBlockState(new BlockPos(x, seaLevel, z)).is(Blocks.WATER)) return null;
        for (int y = seaLevel - 2; y >= seaLevel - 1 - maxDepth; y--) {
            BlockPos bed = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(bed);
            if (!naturalSoftBed(state, silt) && !state.is(Blocks.GRAVEL)) continue;
            boolean water = true;
            for (int waterY = y + 1; waterY < seaLevel; waterY++) {
                // Waterlogged roots/logs are deliberately not water here: they cover the bed.
                if (!level.getBlockState(new BlockPos(x, waterY, z)).is(Blocks.WATER)) {
                    water = false;
                    break;
                }
            }
            if (water) return new Bed(bed, state, seaLevel - 1 - y);
        }
        return null;
    }

    private static boolean naturalSoftBed(BlockState state, BlockState silt) {
        return state.is(Blocks.MUD) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL) || state.is(Blocks.SAND)
                || state.is(Blocks.CLAY) || state.is(silt.getBlock());
    }

    private record Bed(BlockPos pos, BlockState state, int depth) { }
}
