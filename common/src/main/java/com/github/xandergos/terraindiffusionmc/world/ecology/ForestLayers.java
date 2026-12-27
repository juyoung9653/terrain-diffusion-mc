package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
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

    static boolean windPrunedSpruce(WorldGenLevel level, BlockPos root, float variant, boolean independent) {
        int height = CanopyPolicy.shortSpruceHeight(variant);
        if (level.isOutsideBuildHeight(root.above(height + 1))) return false;
        // Only independent forests can grow above buried structures. Keep the
        // conservative chunk-wide guard on neighbouring chunks and legacy worlds.
        var pieces = independent ? protectedPieces(level, root) : null;
        for (int dx = -1; dx <= 2; dx++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos base = root.offset(dx, 0, dz);
            if (!clear(level, root, base, dx == 0 && dz == 0 ? 0 : 1, height + 1, pieces)) return false;
        }
        for (int y = 0; y < height; y++)
            if (!level.setBlock(root.above(y), Blocks.SPRUCE_LOG.defaultBlockState(), 2)) return y > 0;
        // The west side is pruned short. Each leaf has a face-connected route to a log.
        for (int y = 1; y <= height + 1; y++) {
            int fromTop = height - y;
            for (int dx = -1; dx <= 2; dx++) for (int dz = -1; dz <= 1; dz++) {
                int distance = CanopyPolicy.shortSpruceLeaf(dx, dz, fromTop);
                if (distance == 0) continue;
                level.setBlock(root.offset(dx, y, dz), Blocks.SPRUCE_LEAVES.defaultBlockState()
                        .setValue(LeavesBlock.DISTANCE, distance), 2);
            }
        }
        return true;
    }

    static boolean decorate(WorldGenLevel level, BlockPos pos, Sample s, int scale,
                            List<EcoSurfaceFeature.StructureProtection> structures) {
        if (s.treeCover() < .26f || s.moisture() < .55f || s.temperature() < -5) return false;
        int x = pos.getX(), z = pos.getZ();
        long seed = level.getSeed();
        float age = Habitat.maturity(seed, x, z, scale);
        float humid = smooth(.7f, 1.4f, s.moisture());
        boolean changed = false;
        if (coordinateChance(seed, x, z, 0x4C49414E41L, .23f * smooth(16, 25, s.temperature()) * humid))
            changed = liana(level, pos, structures);
        if (!level.getBlockState(pos).isAir() || !level.getBlockState(pos.below()).is(BlockTags.DIRT)
                || level.getBlockState(pos.below()).is(Blocks.MUD)) return changed;
        if (s.slope() < .19f && coordinateChance(seed, x, z, 0x44454144574FL,
                .012f * s.treeCover() * (1 - age) * (1 - age))
                && windthrow(level, pos, s, structures)) return true;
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

    private static boolean windthrow(WorldGenLevel level, BlockPos start, Sample s,
                                     List<EcoSurfaceFeature.StructureProtection> structures) {
        long roll = FeatureEcologyMath.decorationSeed(level.getSeed(), start.getX(), start.getZ(), 0x4C4F47L);
        Direction direction = (roll & 3) == 0 ? Direction.SOUTH : Direction.EAST;
        int length = 3 + Math.floorMod(roll >>> 2, 3);
        for (int i = 0; i < length; i++) {
            BlockPos part = start.relative(direction, i);
            var soil = level.getBlockState(part.below());
            if (!soil.is(BlockTags.DIRT) || soil.is(Blocks.MUD) || !level.getBlockState(part).isAir()
                    || !level.ensureCanWrite(part)) return false;
            if ((part.getX() >> 4) != (start.getX() >> 4) || (part.getZ() >> 4) != (start.getZ() >> 4)) {
                if (!level.getChunk(part).getAllReferences().isEmpty()) return false;
            } else if (EcoSurfaceFeature.intersectsStructureEnvelope(structures, part)) return false;
        }
        var log = (s.temperature() < 7 ? Blocks.SPRUCE_LOG : s.temperature() > 21
                ? Blocks.JUNGLE_LOG : Blocks.OAK_LOG).defaultBlockState()
                .setValue(RotatedPillarBlock.AXIS, direction.getAxis());
        for (int i = 0; i < length; i++) {
            BlockPos part = start.relative(direction, i);
            if (!level.setBlock(part, log, 2)) return i > 0;
        }
        return true;
    }
}
