package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionDensityFunction;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/** One structure plan only. A null sampler or height pair requests the native scan. */
record StructureColumnSampler(TerrainDiffusionDensityFunction density, StructureColumnRules rules) {
    /** Implemented by the NeoForge TD generator only, never inferred for arbitrary subclasses. */
    interface DirectColumns {}
    private static final ResourceLocation SETTINGS =
            ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "terrain_diffusion");
    private static final String C2ME_COMPILED =
            "com.ishland.c2me.opts.dfc.common.gen.jvm.CompiledDensityFunction";

    static StructureColumnSampler open(ChunkGenerator generator, RandomState random, LevelHeightAccessor height) {
        var rivers = WorldOrogenyRiverState.settings();
        if (rivers == null || rivers.version() != 6 || rivers.terrainProfile() != 1 || !rivers.forestEcology()
                || rivers.seed() != LocalTerrainProvider.getSeed() || rivers.scale() != WorldScaleManager.getCurrentScale()
                || !(generator instanceof NoiseBasedChunkGenerator noise)
                || (generator.getClass() != NoiseBasedChunkGenerator.class && !(generator instanceof DirectColumns))
                || !noise.generatorSettings().is(SETTINGS))
            return null;

        var source = TerrainDiffusionBiomeSources.find(noise.getBiomeSource());
        var settings = noise.generatorSettings().value();
        if (source == null || source.underground() || !source.naturalBiomes() || !source.ecologyShowcase().isEmpty()
                || settings.aquifersEnabled() || settings.oreVeinsEnabled()
                || settings.seaLevel() != StructureColumnRules.SEA_LEVEL
                || settings.defaultFluid() != Blocks.WATER.defaultBlockState()
                || settings.defaultBlock() != Blocks.STONE.defaultBlockState()
                || !StructureTerrain.natural(settings.defaultBlock())) return null;

        var configured = unwrap(settings.noiseRouter().finalDensity());
        if (!(configured instanceof TerrainDiffusionDensityFunction td)
                || td.getClass() != TerrainDiffusionDensityFunction.class || td.terrainProfile() != 1) return null;
        // TD mapAll visits the original instance. C2ME 0.124 compiles RandomState's copy
        // in MixinNoiseConfig.postCreate, leaving that same TD root in the settings.
        var runtime = unwrap(random.router().finalDensity());
        if (runtime != td && !C2ME_COMPILED.equals(runtime.getClass().getName())) return null;

        var shape = settings.noiseSettings().clampToHeightAccessor(height);
        int min = shape.minY(), max = min + shape.height(), cell = shape.getCellHeight();
        if (min != height.getMinBuildHeight() || min >= 0 || max <= StructureColumnRules.SEA_LEVEL
                || min % cell != 0 || max % cell != 0) return null;
        return new StructureColumnSampler(td, new StructureColumnRules(min, max));
    }

    private static DensityFunction unwrap(DensityFunction function) {
        return function instanceof DensityFunctions.HolderHolder holder ? holder.function().value() : function;
    }

    StructureHeightCache.Heights heights(int x, int z) {
        int top = (int) density.compute(new DensityFunction.SinglePointContext(x, 0, z));
        int size = LocalTerrainProvider.sampleTileSize();
        int x0 = Math.floorDiv(x, size) * size, z0 = Math.floorDiv(z, size) * size;
        var tile = LocalTerrainProvider.getInstance().fetchGroundHeightmap(z0, x0, z0 + size, x0 + size);
        if (tile == null || tile.width != size || tile.height != size) return null;
        int wetlandLevel = tile.wetlandWaterLevels == null ? 0 : tile.wetlandWaterLevels[z - z0][x - x0];
        return rules.heights(top, wetlandLevel);
    }
}
