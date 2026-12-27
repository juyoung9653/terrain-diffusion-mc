package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;
import com.github.xandergos.terraindiffusionmc.world.ecology.EcoSurfaceFeature.StructureProtection;
import net.minecraft.core.BlockPos;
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

    static boolean shape(WorldGenLevel level, BlockPos top, NaturalEcology.SurfaceSample surface,
                         int scale, List<StructureProtection> structures) {
        return shape(level, top, surface, scale, structures, false);
    }

    /** Only the natural soil palette pass opts in. Existing stone, moraine and sand use the original path. */
    static boolean shape(WorldGenLevel level, BlockPos top, NaturalEcology.SurfaceSample surface,
                         int scale, List<StructureProtection> structures, boolean independentSoil) {
        var s = surface.climate();
        if (surface.terrainBiomeId() != 0 || s.biomeId() == 0 || s.wetness() > .15f
                || s.marineInfluence() > .15f || top.getY() <= 63
                // A cut bank, a filled river or a previously lowered shore owns its new surface.
                || top.getY() != HeightConverter.convertToMinecraftHeight((short) surface.elevation(), scale) - 1
                || !level.getBlockState(top.above()).isAir() || intersectsStructureEnvelope(structures, top))
            return false;
        BlockState skin = level.getBlockState(top);
        boolean bare = rock(skin) || skin.is(Blocks.GRAVEL);
        boolean sand = skin.is(Blocks.SAND);
        if (!bare && !sand && !soil(skin)) return false;
        int x = top.getX(), y = top.getY(), z = top.getZ();
        long seed = level.getSeed();
        int nx = Math.floorDiv(x, scale), nz = Math.floorDiv(z, scale);
        float hardness = independentSoil ? CliffProfile.bedStrength(seed, nx, nz, surface.elevation())
                : RealisticTerrain.rockHardness(seed, nx, nz, surface.elevation());
        float patch = broadPatch(seed ^ 0x534150524F4CL, x, z, 7 + 3 * scale);
        CliffProfile relief = surface.cliff();
        int soilDepth = Hillslope.soilDepth(s, hardness, patch);
        if (independentSoil) soilDepth = relief.weatheredDepth(s.slope(), s.temperature(), s.moisture(),
                hardness, patch, soilDepth);
        boolean face = independentSoil ? soilDepth == 0 : relief.exposed(s.slope(), hardness, patch);
        boolean talus = relief.talus(patch);
        // The climate palette may just have suggested stone for an originally soil-covered
        // column. Keep the actual previous bedrock, moraine and ice decisions authoritative.
        boolean thinSoil = independentSoil && skin.is(Blocks.STONE) && !face && !talus
                && CliffProfile.retainsSoil(s.biomeId(), s.slope(), s.temperature(), s.moisture(), patch);
        if ((sand || s.moisture() < .30f) && !face && !talus) return false;
        boolean erratic = !talus && !face && s.temperature() <= -5 && s.slope() < .43f && s.treeCover() < .26f;
        int debris = talus || erratic ? surface.hillslope().debrisHeight(s, seed, x, z, erratic) : 0;
        if (talus || debris > 0) {
            BlockState support = level.getBlockState(top.below());
            if (!soil(support) && !rock(support)) return false;
            for (int i = 1; i <= debris; i++) {
                BlockPos pos = top.above(i);
                if (level.isOutsideBuildHeight(pos) || !level.getBlockState(pos).isAir()
                        || intersectsStructureEnvelope(structures, pos)) return false;
            }
        }
        float metres = WorldPipelineModelConfig.nativeResolution() / scale;
        RockColumn beds = new RockColumn(seed, x, z, scale, metres, level.getMinBuildHeight());
        int depth = face || talus || bare || debris > 0 ? 0 : soilDepth;
        if (thinSoil && debris == 0) depth = 1;
        boolean changed = false;
        if (thinSoil && depth == 1) changed = level.setBlock(top, Blocks.COARSE_DIRT.defaultBlockState(), 2);
        // Join the solid beds beneath this cap. Keep ore, custom blocks, fluids and voids intact.
        for (int i = 1; i <= Math.max(3, depth); i++) {
            BlockPos pos = top.below(i);
            BlockState current = level.getBlockState(pos);
            if (!(soil(current) || rock(current) || sand && current.is(Blocks.SAND))
                    || intersectsStructureEnvelope(structures, pos)) break;
            Block target = i >= depth ? exposedRock(beds, y - i).getBlock()
                    : i == depth - 1 && patch < .40f ? Blocks.COARSE_DIRT : Blocks.DIRT;
            if (!current.is(target)) changed |= level.setBlock(pos, target.defaultBlockState(), 2);
        }
        if (depth == 0 && (face || talus || debris > 0 || !skin.is(Blocks.GRAVEL))) {
            Block fragment = exposedRock(beds, y).getBlock();
            if (erratic && debris > 0) fragment = fragment == Blocks.GRANITE ? Blocks.DIORITE : Blocks.GRANITE;
            if (talus) {
                var source = new RockColumn(seed, x + relief.sourceX(), z + relief.sourceZ(), scale,
                        metres, level.getMinBuildHeight());
                fragment = exposedRock(source, relief.sourceY()).getBlock();
            }
            // Gravity sorts fines onto the apron; larger angular blocks inherit the upslope unit.
            Block rind = talus && debris == 0 && relief.fall() < .42f + .2f * patch ? Blocks.GRAVEL : fragment;
            if (talus && s.temperature() > 3 && s.moisture() > .9f && patch > .78f)
                rind = Blocks.MOSSY_COBBLESTONE;
            if (!skin.is(rind)) changed |= level.setBlock(top, rind.defaultBlockState(), 2);
            for (int i = 1; i <= debris; i++) {
                if (!level.setBlock(top.above(i), fragment.defaultBlockState(), 2)) break;
                changed = true;
            }
        }
        return changed;
    }
}
