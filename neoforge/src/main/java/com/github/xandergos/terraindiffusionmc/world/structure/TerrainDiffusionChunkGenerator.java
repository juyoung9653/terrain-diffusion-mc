package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.apache.commons.lang3.mutable.MutableObject;

import java.util.Arrays;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;

/**
 * Runtime-only TD generator. NeoForge exposes the noise generator and its column
 * scanner for subclassing. The registered LevelStem and vanilla codec stay unchanged.
 */
public final class TerrainDiffusionChunkGenerator extends NoiseBasedChunkGenerator
        implements StructureColumnSampler.DirectColumns {
    private static final boolean VERIFY = Boolean.getBoolean("td.generator.verify");
    private static final LongAdder installed = new LongAdder(), fills = new LongAdder(),
            heights = new LongAdder(), columns = new LongAdder(), fallback = new LongAdder(),
            compared = new LongAdder(), mismatches = new LongAdder();

    private TerrainDiffusionChunkGenerator(NoiseBasedChunkGenerator source) {
        super(source.getBiomeSource(), source.generatorSettings());
        installed.increment();
    }

    public static ChunkGenerator select(ChunkGenerator generator) {
        if (!(generator instanceof NoiseBasedChunkGenerator noise)
                || generator.getClass() != NoiseBasedChunkGenerator.class
                || !noise.generatorSettings().is(ResourceLocation.fromNamespaceAndPath(
                        "terrain-diffusion-mc", "terrain_diffusion"))) return generator;
        var source = TerrainDiffusionBiomeSources.find(noise.getBiomeSource());
        if (source == null || source.underground() || !source.naturalBiomes()
                || !source.ecologyShowcase().isEmpty()) return generator;
        return new TerrainDiffusionChunkGenerator(noise);
    }

    public static Map<String, Long> stats() {
        var result = new java.util.LinkedHashMap<>(Map.of("installed",installed.sum(), "nativeFills",fills.sum(), "heights",heights.sum(),
                "columns",columns.sum(), "fallback",fallback.sum(), "verified",compared.sum(),
                "mismatches",mismatches.sum()));
        CubicNoiseFill.report(result);
        return result;
    }

    /** BCC's private doFill invocation bypasses the public asynchronous entry point. */
    public CubicNoiseFill planCubicNoise(Blender blender, StructureManager structures,
                                        RandomState random, ChunkAccess chunk, int minCell, int count) {
        return CubicNoiseFill.plan(this, blender, structures, random, chunk, minCell, count);
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random,
                                                         StructureManager structures, ChunkAccess chunk) {
        // Keep C2ME's executor, BCC's section window and beardifier, and vanilla's section locks.
        fills.increment();
        return super.fillFromNoise(blender, random, structures, chunk);
    }

    @Override
    protected OptionalInt iterateNoiseColumn(LevelHeightAccessor level, RandomState random, int x, int z,
                                            MutableObject<NoiseColumn> column, Predicate<BlockState> stop) {
        // BCC has already clipped the accessor in getBaseHeight/getBaseColumn. Never
        // treat an unknown predicate or a caller requesting both outputs as vanilla.
        boolean ocean = stop == Heightmap.Types.OCEAN_FLOOR_WG.isOpaque()
                || stop == Heightmap.Types.OCEAN_FLOOR.isOpaque();
        boolean surface = stop == Heightmap.Types.WORLD_SURFACE_WG.isOpaque()
                || stop == Heightmap.Types.WORLD_SURFACE.isOpaque()
                || stop == Heightmap.Types.MOTION_BLOCKING.isOpaque()
                || stop == Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque();
        boolean supported = column == null ? ocean || surface : stop == null;
        var sampler = supported && LocalTerrainProvider.peekInstance() != null
                ? StructureColumnSampler.open(this, random, level) : null;
        var pair = sampler == null ? null : sampler.heights(x, z);
        if (pair == null || (column != null && pair.oceanFloor() != pair.worldSurface())) {
            // Underwater material columns can include BCC lava floors. Preserve the native picker.
            fallback.increment();
            return super.iterateNoiseColumn(level, random, x, z, column, stop);
        }

        if (column == null) {
            heights.increment();
            int y = (ocean ? pair.oceanFloor() : pair.worldSurface()) + 1;
            if (!VERIFY) return OptionalInt.of(y);
            OptionalInt original = super.iterateNoiseColumn(level, random, x, z, null, stop);
            compare(original.orElse(Integer.MIN_VALUE) == y);
            return original;
        }
        columns.increment();
        var bounds = sampler.rules();
        int min = bounds.minY(), max = bounds.maxY();
        BlockState[] states = new BlockState[max - min];
        int split = pair.oceanFloor() + 1 - min;
        Arrays.fill(states, 0, split, Blocks.STONE.defaultBlockState());
        Arrays.fill(states, split, states.length, Blocks.AIR.defaultBlockState());
        if (!VERIFY) {
            column.setValue(new NoiseColumn(min, states));
            return OptionalInt.empty();
        }
        OptionalInt original = super.iterateNoiseColumn(level, random, x, z, column, null);
        NoiseColumn actual = column.getValue();
        boolean equal = original.isEmpty() && actual != null;
        for (int i = 0; equal && i < states.length; i++) equal = states[i] == actual.getBlock(min + i);
        compare(equal);
        return original;
    }

    private static void compare(boolean equal) {
        compared.increment();
        if (!equal) mismatches.increment();
    }
}
