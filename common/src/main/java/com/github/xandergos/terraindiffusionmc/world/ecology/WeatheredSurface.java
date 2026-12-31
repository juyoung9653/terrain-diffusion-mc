package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;
import com.github.xandergos.terraindiffusionmc.world.ecology.EcoSurfaceFeature.StructureProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

import static com.github.xandergos.terraindiffusionmc.world.ecology.EcoSurfaceFeature.intersectsStructureEnvelope;
import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;
import static com.github.xandergos.terraindiffusionmc.world.geology.UndergroundGeneration.exposedRock;

/** One owning column at a time, after the wetland and glacial policies, before vegetation. */
final class WeatheredSurface {
    private WeatheredSurface() {}

    static boolean rock(BlockState state) {
        return state.is(Blocks.STONE) || state.is(Blocks.ANDESITE)
                || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE) || state.is(Blocks.TUFF);
    }

    private static boolean soil(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL);
    }

    /** Move only one loose rock onto a nearby dry floor. A side attachment
     * holds an overhang, and a deep gap may be an entrance to a cave. */
    static boolean settleFragment(WorldGenLevel level, BlockPos cap, List<StructureProtection> structures) {
        BlockState fragment = level.getBlockState(cap);
        if (!rock(fragment) || !level.isEmptyBlock(cap.above()) || !level.isEmptyBlock(cap.below())
                || intersectsStructureEnvelope(structures, cap)) return false;
        for (Direction side : Direction.Plane.HORIZONTAL)
            if (!level.isEmptyBlock(cap.relative(side))) return false;
        int drop = FeatureEcologyMath.fragmentDrop(depth -> level.isEmptyBlock(cap.below(depth))
                        && !intersectsStructureEnvelope(structures, cap.below(depth)),
                depth -> {
                    BlockPos floor = cap.below(depth);
                    BlockState support = level.getBlockState(floor);
                    return !intersectsStructureEnvelope(structures, floor)
                            && (rock(support) || soil(support) || support.is(Blocks.GRAVEL));
                });
        if (drop == 0) return false;
        BlockPos landing = cap.below(drop);
        BlockState air = level.getBlockState(landing);
        if (!air.isAir() || !level.setBlock(landing, fragment, 2)) return false;
        if (level.setBlock(cap, Blocks.AIR.defaultBlockState(), 2)) return true;
        level.setBlock(landing, air, 2);
        return false;
    }

    /** Only a natural soil palette can grow a soil mantle. Stone, moraine and sand retain their own caps. */
    static boolean shape(WorldGenLevel level, BlockPos top, NaturalEcology.SurfaceSample surface,
                         int scale, List<StructureProtection> structures, boolean independentSoil, int naturalProfile) {
        return shape(level, top, surface, scale, structures, independentSoil, naturalProfile, 0, null, false);
    }

    static boolean shape(WorldGenLevel level, BlockPos top, NaturalEcology.SurfaceSample surface,
                         int scale, List<StructureProtection> structures, boolean independentSoil, int naturalProfile,
                         float dryDeficit, NaturalEcology.PlannedWaterLevels sampled, boolean reconcileGrass) {
        var s = surface.climate();
        if (surface.terrainBiomeId() != 0 || s.biomeId() == 0 || s.wetness() > .15f
                || s.marineInfluence() > .15f || top.getY() <= 63
                // A cut bank, a filled river or a previously lowered shore owns its new surface.
                || top.getY() != HeightConverter.convertToMinecraftHeight((short) surface.elevation(), scale) - 1
                || intersectsStructureEnvelope(structures, top))
            return false;
        // A neighbouring chunk can plant grass before this column is weathered.
        // The provisional turf beneath it must not become a permanent cliff border.
        int grassHeight = 0;
        if (!level.getBlockState(top.above()).isAir()) {
            if (!reconcileGrass) return false;
            grassHeight = EcoSurfaceFeature.earlyGrassHeight(level, top.above(), structures);
            if (grassHeight == 0) return false;
            if (HabitatTrace.watches(top.getX(), top.getZ()))
                HabitatTrace.record(top.getX(), top.getY(), top.getZ(), "soil.earlyGrass",
                        "height=" + grassHeight + " plant=" + level.getBlockState(top.above()));
        }
        BlockState skin = level.getBlockState(top);
        boolean bare = rock(skin) || skin.is(Blocks.GRAVEL);
        boolean sand = skin.is(Blocks.SAND);
        if (!bare && !sand && !soil(skin)) return false;
        int x = top.getX(), y = top.getY(), z = top.getZ();
        long seed = level.getSeed();
        int nx = Math.floorDiv(x, scale), nz = Math.floorDiv(z, scale);
        boolean traced = naturalProfile >= 4, regional = naturalProfile >= 5;
        float metres = WorldPipelineModelConfig.nativeResolution() / scale;
        RockColumn beds = regional ? new RockColumn(seed, x, z, scale, metres, level.getMinBuildHeight(), true) : null;
        float hardness = regional ? beds.regionalStrength(y)
                : independentSoil ? CliffProfile.bedStrength(seed, nx, nz, surface.elevation())
                : RealisticTerrain.rockHardness(seed, nx, nz, surface.elevation());
        float patch = broadPatch(seed ^ 0x534150524F4CL, x, z, 7 + 3 * scale);
        CliffProfile relief = surface.cliff();
        int soilDepth = Hillslope.soilDepth(s, hardness, patch);
        if (independentSoil) soilDepth = relief.weatheredDepth(s.slope(), s.temperature(), s.moisture(),
                hardness, patch, soilDepth);
        var profile = traced && independentSoil ? SlopeDeposits.soil(s, surface.trace(), soilDepth, hardness, patch) : null;
        int beforeTransport = soilDepth;
        if (profile != null) soilDepth = profile.depth();
        boolean face = independentSoil ? soilDepth == 0 : relief.exposed(s.slope(), hardness, patch);
        boolean talus = relief.talus(patch);
        // The climate palette may just have suggested stone for an originally soil-covered
        // column. Keep the actual previous bedrock, moraine and ice decisions authoritative.
        boolean thinSoil = independentSoil && skin.is(Blocks.STONE) && !face && !talus
                && CliffProfile.retainsSoil(s.biomeId(), s.slope(), s.temperature(), s.moisture(), patch);
        if ((sand || s.moisture() < .30f) && !face && !talus) {
            if (!(dryDeficit > 0) || !skin.is(Blocks.GRASS_BLOCK) || profile == null || sampled == null) return false;
            boolean expose = DrylandSoil.expose(dryDeficit, profile, beforeTransport);
            if (HabitatTrace.watches(x, z)) HabitatTrace.record(x, y, z, "soil.dryland",
                    "deficit=" + dryDeficit + " " + profile + " beforeTransport=" + beforeTransport
                            + " expose=" + expose);
            if (!expose || intersectsStructureEnvelope(structures, top.below())) return false;
            // Keep thin cave roofs, mineral contacts, and water or planted banks.
            // Only the turf changes. No new falling material or subsoil writes.
            BlockState support = level.getBlockState(top.below());
            if (!support.is(Blocks.DIRT) && !support.is(Blocks.COARSE_DIRT)) return false;
            boolean dryNeighbour = false;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos adjacent = top.relative(side);
                BlockState neighbour = level.getBlockState(adjacent);
                if (!neighbour.getFluidState().isEmpty() || neighbour.is(Blocks.CACTUS)
                        || neighbour.is(Blocks.DIRT_PATH) || neighbour.is(Blocks.FARMLAND)) return false;
                // Require the same drying pressure on at least one side. The dry bank
                // search already visited all four columns. Never consult painted soil.
                if (!dryNeighbour) {
                    var nearby = sampled.sampledClimate(adjacent.getX(), adjacent.getZ());
                    dryNeighbour = DrylandSoil.supportsExposure(nearby, profile, beforeTransport);
                }
            }
            if (HabitatTrace.watches(x, z)) HabitatTrace.record(x, y, z, "soil.dryland.patch",
                    "dryNeighbour=" + dryNeighbour);
            return dryNeighbour && level.setBlock(top, Blocks.COARSE_DIRT.defaultBlockState(), 2);
        }
        boolean erratic = !talus && !face && s.slope() < .43f && s.treeCover() < .26f
                && (traced ? SlopeDeposits.iceTrail(surface.trace()) : s.temperature() <= -5);
        float sorting = traced && talus ? SlopeDeposits.sorting(relief, surface.trace(), hardness) : 0;
        var stone = talus || erratic ? surface.hillslope().debris(s, seed, x, z, erratic, traced ? sorting : -1)
                : Hillslope.Boulder.NONE;
        int debris = stone.height();
        var origin = traced && erratic && debris > 0 ? NaturalEcology.iceOrigin(stone, x, z, scale, metres) : null;
        if (traced && erratic && origin == null) debris = 0;
        if (talus || debris > 0) {
            BlockState support = level.getBlockState(top.below());
            if (!soil(support) && !rock(support)) return false;
            for (int i = 1; i <= debris; i++) {
                BlockPos pos = top.above(i);
                if (level.isOutsideBuildHeight(pos) || (i > grassHeight && !level.getBlockState(pos).isAir())
                        || intersectsStructureEnvelope(structures, pos)) return false;
            }
        }
        if (beds == null) beds = new RockColumn(seed, x, z, scale, metres, level.getMinBuildHeight());
        int depth = face || talus || bare || debris > 0 ? 0 : soilDepth;
        if (thinSoil && debris == 0) depth = 1;
        boolean changed = false;
        if (thinSoil && depth == 1) changed = level.setBlock(top, Blocks.COARSE_DIRT.defaultBlockState(), 2);
        if (profile != null && depth > 0 && !thinSoil && profile.top() != SlopeDeposits.Layer.KEEP) {
            BlockState support = level.getBlockState(top.below());
            Block cap = profile.top() == SlopeDeposits.Layer.GRAVEL && (soil(support) || rock(support))
                    ? Blocks.GRAVEL : Blocks.COARSE_DIRT;
            if (!skin.is(cap)) changed |= level.setBlock(top, cap.defaultBlockState(), 2);
        }
        // Join the solid beds beneath this cap. Keep ore, custom blocks, fluids and voids intact.
        // The floor rule lays four dirt blocks below turf. On a stripped wall
        // follow that uninterrupted cap to its base, leaving deeper dirt veins alone.
        boolean stripCap = regional && face && depth == 0 && !sand;
        for (int i = 1; i <= Math.max(stripCap ? 4 : 3, depth); i++) {
            BlockPos pos = top.below(i);
            BlockState current = level.getBlockState(pos);
            if (!(soil(current) || rock(current) || sand && current.is(Blocks.SAND))
                    || intersectsStructureEnvelope(structures, pos)) break;
            if (stripCap && !current.is(Blocks.DIRT)) {
                if (i == 4) break;
                stripCap = false;
            }
            Block target = Blocks.DIRT;
            if (i >= depth) target = exposedRock(beds, y - i).getBlock();
            else if (i == depth - 1) {
                if (profile == null) target = patch < .40f ? Blocks.COARSE_DIRT : Blocks.DIRT;
                else target = switch (profile.base()) {
                    case CLAY -> Blocks.CLAY;
                    case COARSE -> Blocks.COARSE_DIRT;
                    default -> Blocks.DIRT;
                };
            }
            if (!current.is(target)) changed |= level.setBlock(pos, target.defaultBlockState(), 2);
        }
        if (depth == 0 && (face || talus || debris > 0 || !skin.is(Blocks.GRAVEL))) {
            Block fragment = exposedRock(beds, y).getBlock();
            if (origin != null) {
                var source = new RockColumn(seed, origin.x(), origin.z(), scale, metres, level.getMinBuildHeight(), regional);
                fragment = exposedRock(source, origin.y()).getBlock();
            } else if (!traced && erratic && debris > 0)
                fragment = fragment == Blocks.GRANITE ? Blocks.DIORITE : Blocks.GRANITE;
            if (talus) {
                var source = new RockColumn(seed, x + relief.sourceX(), z + relief.sourceZ(), scale,
                        metres, level.getMinBuildHeight(), regional);
                fragment = exposedRock(source, relief.sourceY()).getBlock();
            }
            // Gravity sorts fines onto the apron; larger angular blocks inherit the upslope unit.
            boolean fine = traced ? sorting < .28f + .38f * patch : relief.fall() < .42f + .2f * patch;
            Block rind = talus && debris == 0 && fine ? Blocks.GRAVEL : fragment;
            if (talus && s.temperature() > 3 && s.moisture() > .9f && patch > .78f)
                rind = Blocks.MOSSY_COBBLESTONE;
            if (!skin.is(rind)) changed |= level.setBlock(top, rind.defaultBlockState(), 2);
            // Clear both halves before raising a boulder into the lower half.
            if (grassHeight > 0 && debris > 0)
                changed |= EcoSurfaceFeature.removeUnsupportedGrass(level, top.above());
            for (int i = 1; i <= debris; i++) {
                if (!level.setBlock(top.above(i), fragment.defaultBlockState(), 2)) break;
                changed = true;
            }
        }
        if (grassHeight > 0 && debris == 0 && !soil(level.getBlockState(top)))
            changed |= EcoSurfaceFeature.removeUnsupportedGrass(level, top.above());
        return changed;
    }
}
