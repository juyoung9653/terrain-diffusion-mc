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
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;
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

    /** Knee-high, flat crown on a single stem. Check the full dry footprint before writing. */
    static boolean acaciaScrub(WorldGenLevel level, BlockPos root) {
        if (level.isOutsideBuildHeight(root.above())) return false;
        var soil = level.getBlockState(root.below());
        if (!(soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.DIRT) || soil.is(Blocks.COARSE_DIRT))) return false;
        var pieces = protectedPieces(level, root);
        if (!clear(level, root, root, 0, 1, pieces)) return false;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos base = root.relative(d);
            if (!clear(level, root, base, 0, 1, pieces)
                    || !level.getFluidState(base.below()).isEmpty()) return false;
        }
        if (!level.setBlock(root, Blocks.ACACIA_LOG.defaultBlockState(), 2)) return false;
        var leaf = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 1);
        if (!level.setBlock(root.above(), leaf, 2)) return true;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if (d == Direction.EAST || d == Direction.WEST) level.setBlock(root.relative(d), leaf, 2);
            level.setBlock(root.above().relative(d), leaf.setValue(LeavesBlock.DISTANCE, 2), 2);
        }
        return true;
    }

    static boolean windPrunedSpruce(WorldGenLevel level, BlockPos root, float variant, boolean independent,
                                    CanopyPolicy.Crown crown) {
        int height = CanopyPolicy.shortSpruceHeight(variant);
        if (level.isOutsideBuildHeight(root.above(height + 1))) return false;
        // Only independent forests can grow above buried structures. Keep the
        // conservative chunk-wide guard on neighbouring chunks and legacy worlds.
        var pieces = independent ? protectedPieces(level, root) : null;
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

    static GroundcoverKind colony(WorldGenLevel level, BlockPos pos, String biome, NaturalEcology.SurfaceSample surface,
                                  int scale, GroundcoverKind kind, boolean estimateEdges) {
        Sample sample = surface.climate();
        float slide = surface.trace().slide();
        if (slide <= .20f && (sample.treeCover() < .26f || sample.moisture() < .55f)) return kind;
        int x = pos.getX(), z = pos.getZ();
        long seed = level.getSeed();
        var choice = ForestFloor.colony(kind, sample, shade(level, pos, sample, estimateEdges), slide,
                slide > .20f ? Habitat.maturity(seed, x, z, scale) : 0,
                ForestFloor.draw(seed, x, z, 0x4C49474854L));
        return choice == GroundcoverKind.NONE || PlantHabitat.allows(biome, choice) ? choice : kind;
    }

    static boolean decorate(WorldGenLevel level, BlockPos pos, NaturalEcology.SurfaceSample surface,
                            int scale, boolean layered, boolean mixed,
                            List<EcoSurfaceFeature.StructureProtection> structures) {
        Sample s = surface.climate();
        float slide = surface.trace().slide();
        if (s.treeCover() < .26f || s.moisture() < .55f || s.temperature() < -5) return false;
        int x = pos.getX(), z = pos.getZ();
        long seed = level.getSeed();
        float age = Habitat.maturity(seed, x, z, scale);
        if (layered && !coordinateChance(seed, x, z, 0x524547524F57L, ForestFloor.herbRecovery(slide, age)))
            return false;
        float humid = smooth(.7f, 1.4f, s.moisture());
        boolean changed = false;
        if (coordinateChance(seed, x, z, 0x4C49414E41L, .23f * smooth(16, 25, s.temperature()) * humid))
            changed = liana(level, pos, structures);
        if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.below()).is(BlockTags.DIRT)
                || level.getBlockState(pos.below()).is(Blocks.MUD)) return changed;
        if (layered) {
            float roll = ForestFloor.draw(seed, x, z, 0x534E414753L);
            // No combination of wood probabilities exceeds 0.062. Avoid canopy probes for other columns.
            if (roll < .062f && level.getFluidState(pos.below()).isEmpty()) {
                var wood = ForestFloor.wood(s, shade(level, pos, s, mixed), age, slide, roll);
                var species = mixed && wood != ForestFloor.Wood.NONE
                        ? ForestFloor.recruit(s, surface.elevation(), surface.hillslope(), age, seed, x, z, scale)
                        : legacyWood(s);
                boolean placed = switch (wood) {
                    case YOUNG -> seedling(level, pos, species, structures);
                    case SNAG -> snag(level, pos, species, structures);
                    case NURSE_LOG -> windthrow(level, pos, species, structures, true);
                    case NONE -> false;
                };
                if (placed) return true;
            }
        }
        if (s.slope() < .19f && coordinateChance(seed, x, z, 0x44454144574FL,
                .012f * s.treeCover() * (1 - age) * (1 - age))
                && windthrow(level, pos, legacyWood(s), structures, false)) return true;
        int canopy = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        if (canopy < pos.getY() + 3 || !level.getBlockState(new BlockPos(x, canopy - 1, z)).is(BlockTags.LEAVES))
            return changed;
        float colony = Understory.patch(seed ^ 0x434152504554L, x, z);
        if (!coordinateChance(seed, x, z, 0x5348414445L, colony * humid * (.18f + .68f * age))) return changed;
        var floor = (s.temperature() > 5 && age < .66f && colony > .70f
                ? Blocks.AZALEA : Blocks.MOSS_CARPET).defaultBlockState();
        return floor.canSurvive(level, pos) && level.setBlock(pos, floor, 2) || changed;
    }

    private static boolean liana(WorldGenLevel level, BlockPos ground,
                                 List<EcoSurfaceFeature.StructureProtection> structures) {
        int top = Math.min(ground.getY() + 13, level.getHeight(Heightmap.Types.MOTION_BLOCKING,
                ground.getX(), ground.getZ()));
        for (int y = top - 1; y >= ground.getY() + 3; y--) {
            BlockPos anchor = ground.atY(y);
            if (!level.getBlockState(anchor).isAir()) continue;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                var support = level.getBlockState(anchor.relative(direction));
                if (!support.is(BlockTags.LEAVES) && !support.is(BlockTags.LOGS)) continue;
                var vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(direction), true);
                int length = 2 + Math.floorMod(FeatureEcologyMath.decorationSeed(level.getSeed(),
                        anchor.getX(), anchor.getZ(), 0x56494E45L), 7);
                for (int i = 0; i < length && y - i > ground.getY(); i++) {
                    BlockPos part = anchor.below(i);
                    if (!level.getBlockState(part).isAir() || EcoSurfaceFeature.intersectsStructureEnvelope(structures, part)
                            || !vine.canSurvive(level, part) || !level.setBlock(part, vine, 2)) return i > 0;
                }
                return true;
            }
        }
        return false;
    }

    private static CanopyPolicy.Form legacyWood(Sample s) {
        return s.temperature() < 7 ? CanopyPolicy.Form.SPRUCE : s.temperature() > 21
                ? CanopyPolicy.Form.JUNGLE : CanopyPolicy.Form.OAK;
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
                                     List<EcoSurfaceFeature.StructureProtection> structures, boolean nurse) {
        long roll = FeatureEcologyMath.decorationSeed(level.getSeed(), start.getX(), start.getZ(), 0x4C4F47L);
        Direction direction = (roll & 3) == 0 ? Direction.SOUTH : Direction.EAST;
        int length = 3 + Math.floorMod(roll >>> 2, 3);
        String biome = null;
        if (nurse) {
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
            if (nurse && (!soil.getFluidState().isEmpty() || !biome.equals(EcoGroundcoverFeature.ecologyPath(level, part))))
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
        if (nurse) {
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
