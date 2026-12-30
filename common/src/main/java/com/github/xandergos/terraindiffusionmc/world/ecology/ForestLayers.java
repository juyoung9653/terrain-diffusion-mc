package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;

import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.coordinateChance;

/** Small growth forms that do not require new block types or ticking entities. */
final class ForestLayers {
    private ForestLayers() {}

    private static List<EcoSurfaceFeature.StructureProtection> protectedPieces(WorldGenLevel level, BlockPos root) {
        return EcoSurfaceFeature.structurePieces(level, level.getChunk(root),
                root.getX() >> 4, root.getZ() >> 4);
    }

    private static boolean clear(WorldGenLevel level, BlockPos root, BlockPos base, int bottom, int top,
                                 List<EcoSurfaceFeature.StructureProtection> pieces) {
        if (!level.ensureCanWrite(base)) return false;
        if (pieces == null || root.getX() >> 4 != base.getX() >> 4 || root.getZ() >> 4 != base.getZ() >> 4) {
            if (!level.getChunk(base).getAllReferences().isEmpty()) return false;
        }
        for (int y = bottom; y <= top; y++) {
            BlockPos cell = base.above(y);
            if (!level.getBlockState(cell).isAir()
                    || pieces != null && EcoSurfaceFeature.intersectsStructureEnvelope(pieces, cell)) return false;
        }
        return true;
    }

    static boolean windPrunedSpruce(WorldGenLevel level, BlockPos root, float variant,
                                    CanopyPolicy.Crown crown) {
        int height = CanopyPolicy.shortSpruceHeight(variant);
        if (level.isOutsideBuildHeight(root.above(height + 1))) return false;
        var pieces = protectedPieces(level, root);
        for (int dx = -1; dx <= 2; dx++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos base = root.offset(crown.x(dx, dz), 0, crown.z(dx, dz));
            if (!clear(level, root, base, dx == 0 && dz == 0 ? 0 : 1, height + 1, pieces)) return false;
        }
        for (int y = 0; y < height; y++)
            if (!level.setBlock(root.above(y), Blocks.SPRUCE_LOG.defaultBlockState(), 2)) return y > 0;
        // Each leaf has a face-connected route to a log, including after rotation.
        for (int y = 1; y <= height + 1; y++) {
            int fromTop = height - y;
            for (int dx = -1; dx <= 2; dx++) for (int dz = -1; dz <= 1; dz++) {
                int distance = crown.leaf(dx, dz, fromTop);
                if (distance == 0) continue;
                level.setBlock(root.offset(crown.x(dx, dz), y, crown.z(dx, dz)), Blocks.SPRUCE_LEAVES.defaultBlockState()
                        .setValue(LeavesBlock.DISTANCE, distance), 2);
            }
        }
        return true;
    }

    /** Only read crowns already placed in the decorated chunk. Neighbour chunks may still lack trees.
     * Shrubs and new saplings are below the canopy cutoff. */
    private static float shade(WorldGenLevel level, BlockPos pos, Sample climate, boolean estimateEdges) {
        int x = pos.getX(), z = pos.getZ(), shaded = 0, count = 0;
        for (int i = 0; i < 5; i++) {
            int px = x + (i == 1 ? -2 : i == 2 ? 2 : 0);
            int pz = z + (i == 3 ? -2 : i == 4 ? 2 : 0);
            if ((px >> 4) != (x >> 4) || (pz >> 4) != (z >> 4)) continue;
            int weight = i == 0 ? 2 : 1;
            count += weight;
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, px, pz) - 1;
            if (top >= pos.getY() + 2 && level.getBlockState(new BlockPos(px, top, pz)).is(BlockTags.LEAVES))
                shaded += weight;
        }
        return ForestFloor.shade(shaded, count, climate.treeCover(), estimateEdges);
    }

    static boolean inland(WorldGenLevel level, BlockPos pos, String biome, NaturalEcology.SurfaceSample surface) {
        if (biome == null || surface.terrainBiomeId() != 0) return false;
        switch (biome) {
            case "ecology/boreal_forest", "ecology/boreal_woodland", "ecology/snowy_boreal_forest",
                    "ecology/snowy_boreal_woodland", "ecology/montane_forest", "ecology/temperate_forest",
                    "ecology/temperate_woodland", "ecology/temperate_rainforest", "ecology/tropical_forest",
                    "ecology/tropical_woodland" -> { }
            default -> { return false; }
        }
        var s = surface.climate();
        if (s.wetness() >= .17f || s.marineInfluence() >= .12f || WetlandEcology.weights(s).total() >= .05f)
            return false;
        var below = pos.below();
        if (!level.getBlockState(below).is(BlockTags.DIRT) || level.getBlockState(below).is(Blocks.MUD)
                || !level.getFluidState(below).isEmpty() || !level.getFluidState(pos).isEmpty()) return false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (!level.getFluidState(below.relative(side)).isEmpty()
                    || !level.getFluidState(pos.relative(side)).isEmpty()) return false;
        }
        return true;
    }

    static GroundcoverKind colony(WorldGenLevel level, BlockPos pos, String biome, Sample sample, GroundcoverKind kind) {
        if (sample.treeCover() < .26f || sample.moisture() < .55f) return kind;
        float lightCover = shade(level, pos, sample, true);
        float roll = ForestFloor.draw(level.getSeed(), pos.getX(), pos.getZ(), 0x4C49474854L);
        var choice = ForestFloor.colony(kind, sample, lightCover, roll);
        if (NaturalEcology.stands(level) && sample.temperature() > 0 && lightCover > .65f
                && sample.moisture() > .9f && roll < .14f
                && FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x46554E47L, pos.getX(), pos.getZ(), 6) > .53f)
            choice = GroundcoverKind.MUSHROOM;
        return PlantHabitat.allows(biome, choice) ? choice : kind;
    }

    static boolean decorate(WorldGenLevel level, BlockPos pos, NaturalEcology.SurfaceSample surface,
                            int scale, List<EcoSurfaceFeature.StructureProtection> structures) {
        int x = pos.getX(), z = pos.getZ();
        long seed = level.getSeed();
        float roll = ForestFloor.draw(seed, x, z, 0x534E414753L);
        if (roll >= .062f) return false;
        Sample s = surface.climate();
        boolean stands = NaturalEcology.stands(level);
        float age = stands ? StandEcology.age(s, seed, x, z, scale) : Habitat.maturity(seed, x, z, scale);
        var wood = ForestFloor.wood(s, shade(level, pos, s, true), age, roll);
        if (wood == ForestFloor.Wood.NONE) return false;
        var species = ForestFloor.recruit(s, surface.elevation(), age, seed, x, z);
        if (stands) species = StandEcology.species(species, s, seed, x, z, scale);
        return switch (wood) {
            case YOUNG -> seedling(level, pos, species, structures);
            case SNAG -> snag(level, pos, species, structures);
            case NURSE_LOG -> windthrow(level, pos, species, structures);
            case NONE -> false;
        };
    }

    private static boolean seedling(WorldGenLevel level, BlockPos pos, CanopyPolicy.Form species,
                                    List<EcoSurfaceFeature.StructureProtection> structures) {
        if (!level.getBlockState(pos.below()).is(BlockTags.DIRT) || level.getBlockState(pos.below()).is(Blocks.MUD)
                || !level.getFluidState(pos.below()).isEmpty() || level.isOutsideBuildHeight(pos.above())
                || !clear(level, pos, pos, 0, 1, structures)) return false;
        var plant = switch (species) {
            case SPRUCE, SHORT_SPRUCE, PINE, GIANT_SPRUCE -> Blocks.SPRUCE_SAPLING;
            case JUNGLE, OPEN_JUNGLE, GIANT_JUNGLE -> Blocks.JUNGLE_SAPLING;
            case BIRCH -> Blocks.BIRCH_SAPLING;
            case ACACIA -> Blocks.ACACIA_SAPLING;
            default -> Blocks.OAK_SAPLING;
        };
        var state = plant.defaultBlockState();
        return state.canSurvive(level, pos) && level.setBlock(pos, state, 2);
    }

    private static Block log(CanopyPolicy.Form species) {
        return switch (species) {
            case SPRUCE, SHORT_SPRUCE, PINE, GIANT_SPRUCE -> Blocks.SPRUCE_LOG;
            case JUNGLE, OPEN_JUNGLE, GIANT_JUNGLE -> Blocks.JUNGLE_LOG;
            case BIRCH -> Blocks.BIRCH_LOG;
            case ACACIA -> Blocks.ACACIA_LOG;
            default -> Blocks.OAK_LOG;
        };
    }

    private static boolean snag(WorldGenLevel level, BlockPos pos, CanopyPolicy.Form species,
                               List<EcoSurfaceFeature.StructureProtection> structures) {
        int height = 2 + (int) (3 * ForestFloor.draw(level.getSeed(), pos.getX(), pos.getZ(), 0x534E414748L));
        if (level.isOutsideBuildHeight(pos.above(height)) || !clear(level, pos, pos, 0, height, structures))
            return false;
        var trunk = log(species).defaultBlockState();
        for (int i = 0; i < height; i++)
            if (!level.setBlock(pos.above(i), trunk, 2)) return i > 0;
        return true;
    }

    private static boolean windthrow(WorldGenLevel level, BlockPos start, CanopyPolicy.Form species,
                                     List<EcoSurfaceFeature.StructureProtection> structures) {
        long roll = FeatureEcologyMath.decorationSeed(level.getSeed(), start.getX(), start.getZ(), 0x4C4F47L);
        Direction direction;
        int length = 3 + Math.floorMod(roll >>> 2, 3);
        String biome;
        {
            // Keep the new cluster entirely in the decorated chunk. The neighbouring
            // chunk may not have received its surface materials or structure checks.
            biome = EcoGroundcoverFeature.ecologyPath(level, start);
            if (biome == null) return false;
            direction = Direction.from2DDataValue((int) (roll & 3));
            BlockPos end = start.relative(direction, length - 1);
            if ((end.getX() >> 4) != (start.getX() >> 4) || (end.getZ() >> 4) != (start.getZ() >> 4))
                direction = direction.getOpposite();
        }
        for (int i = 0; i < length; i++) {
            BlockPos part = start.relative(direction, i);
            var soil = level.getBlockState(part.below());
            if (!soil.getFluidState().isEmpty() || !biome.equals(EcoGroundcoverFeature.ecologyPath(level, part)))
                return false;
            if (!soil.is(BlockTags.DIRT) || soil.is(Blocks.MUD) || !level.getBlockState(part).isAir()
                    || !level.ensureCanWrite(part)) return false;
            if ((part.getX() >> 4) != (start.getX() >> 4) || (part.getZ() >> 4) != (start.getZ() >> 4)) {
                if (!level.getChunk(part).getAllReferences().isEmpty()) return false;
            } else if (EcoSurfaceFeature.intersectsStructureEnvelope(structures, part)) return false;
        }
        var log = log(species).defaultBlockState()
                .setValue(RotatedPillarBlock.AXIS, direction.getAxis());
        for (int i = 0; i < length; i++) {
            BlockPos part = start.relative(direction, i);
            if (!level.setBlock(part, log, 2)) return i > 0;
        }
        {
            var moss = Blocks.MOSS_CARPET.defaultBlockState();
            for (int i = 0; i < length; i++) {
                BlockPos top = start.relative(direction, i).above();
                if (i != length / 2 && !coordinateChance(level.getSeed(), top.getX(), top.getZ(), 0x4445434159L, .58f))
                    continue;
                if (!level.isOutsideBuildHeight(top) && clear(level, start, top, 0, 0, structures)
                        && moss.canSurvive(level, top)) level.setBlock(top, moss, 2);
            }
            BlockPos side = start.relative(direction, length / 2).relative(direction.getClockWise());
            if ((side.getX() >> 4) == (start.getX() >> 4) && (side.getZ() >> 4) == (start.getZ() >> 4)
                    && biome.equals(EcoGroundcoverFeature.ecologyPath(level, side)))
                seedling(level, side, species, structures);
        }
        return true;
    }
}
