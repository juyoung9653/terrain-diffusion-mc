package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;

import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * Exact noise pass for the linear TD density profile inside a fresh BCC window.
 * Structures with terrain adjustment need the native beardifier. Wetlands,
 * channels and lava retain the generator's own fluid picker. Surface painting,
 * caves, geology, features and lighting remain separate BCC passes.
 */
public final class CubicNoiseFill {
    private static final boolean VERIFY = Boolean.getBoolean("td.cube.verify");
    public static final boolean ACTIVE = VERIFY || Boolean.getBoolean("td.cube.fill");
    private static final int VERIFY_EVERY = Integer.getInteger("td.cube.verifyEvery", 0);
    private static final java.util.concurrent.atomic.AtomicLong NEXT = new java.util.concurrent.atomic.AtomicLong();
    private static final LongAdder WINDOWS = new LongAdder(), SECTIONS = new LongAdder(),
            WRITES = new LongAdder(), CHECKED = new LongAdder(), ERRORS = new LongAdder(),
            SKIPPED = new LongAdder(), TIME = new LongAdder(), FALLBACK = new LongAdder();

    static void report(Map<String, Long> result) {
        result.put("cubeWindows", WINDOWS.sum());
        result.put("cubeSections", SECTIONS.sum());
        result.put("cubeWrites", WRITES.sum());
        result.put("cubeChecked", CHECKED.sum());
        result.put("cubeMismatches", ERRORS.sum());
        result.put("cubeSkipped", SKIPPED.sum());
        result.put("cubeNanos", TIME.sum());
        result.put("cubeFallback", FALLBACK.sum());
    }

    private final ChunkAccess chunk;
    private final int low, high;
    private final LevelChunkSection[] sections;
    private final int[] tops = new int[256], limits = new int[256];
    private final long started;

    private CubicNoiseFill(ChunkAccess chunk, int low, int high, long started) {
        this.chunk = chunk;
        this.low = low;
        this.high = high;
        this.started = started;
        this.sections = new LevelChunkSection[(high - low) >> 4];
    }

    private static CubicNoiseFill fallback() {
        FALLBACK.increment();
        return null;
    }

    static CubicNoiseFill plan(TerrainDiffusionChunkGenerator td, Blender blender,
            StructureManager structures, RandomState random, ChunkAccess chunk, int minCell, int count) {
        if (!chunk.getClass().getName().equals("dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk"))
            return null;
        long started = System.nanoTime();
        var shape = td.generatorSettings().value().noiseSettings();
        int low = minCell * shape.getCellHeight(), high = low + count * shape.getCellHeight();
        if (blender != Blender.empty() || count <= 0 || ((low | high) & 15) != 0 ||
                low < chunk.getMinBuildHeight() || high > chunk.getMaxBuildHeight() ||
                SharedConstants.debugVoidTerrain(chunk.getPos()) || LocalTerrainProvider.peekInstance() == null)
            return fallback();
        var sampler = StructureColumnSampler.open(td, random, LevelHeightAccessor.create(shape.minY(), shape.height()));
        if (sampler == null || !structures.startsForStructure(chunk.getPos(),
                structure -> structure.terrainAdaptation() != TerrainAdjustment.NONE).isEmpty())
            return fallback();
        var plan = new CubicNoiseFill(chunk, low, high, started);
        for (int i = 0; i < plan.sections.length; i++) {
            var section = chunk.getSection(chunk.getSectionIndex(low + (i << 4)));
            if (section == null || !section.hasOnlyAir()) return fallback();
            plan.sections[i] = section;
        }
        int size = LocalTerrainProvider.sampleTileSize();
        if (size < 16 || (size & 15) != 0) return fallback();
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        int tx = Math.floorDiv(x0, size) * size, tz = Math.floorDiv(z0, size) * size;
        var tile = LocalTerrainProvider.getInstance().fetchGroundHeightmap(tz, tx, tz + size, tx + size);
        if (tile == null || tile.width != size || tile.height != size) return fallback();
        for (int k = 0; k < 256; k++) {
            int x = x0 + (k & 15), z = z0 + (k >>> 4);
            int top = (int) sampler.density().compute(new DensityFunction.SinglePointContext(x, 0, z));
            if (top == 0) return fallback();
            plan.tops[k] = top;
            int water = tile.wetlandWaterLevels == null ? 0 : tile.wetlandWaterLevels[z - tz][x - tx];
            plan.limits[k] = Math.min(high, Math.max(Math.max(top, StructureColumnRules.SEA_LEVEL), water));
        }
        return plan;
    }

    /** Sample without consuming any world random source or altering the block results. */
    public boolean verify() {
        return VERIFY || (VERIFY_EVERY > 0 && NEXT.getAndIncrement() % VERIFY_EVERY == 0);
    }

    public void apply(Aquifer picker, boolean check) {
        long writes = 0, checked = 0, errors = 0, skipped = 0;
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        var floor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        var surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        var stone = Blocks.STONE.defaultBlockState();
        var air = Blocks.AIR.defaultBlockState();
        for (int k = 0; k < 256; k++) {
            int x = k & 15, z = k >>> 4, top = tops[k], limit = Math.max(low, limits[k]);
            skipped += high - limit;
            for (int y = (check ? high : limit) - 1; y >= low; y--) {
                var section = sections[(y - low) >>> 4];
                var state = y >= limit ? air : y < top ? stone : picker.computeSubstance(
                        new DensityFunction.SinglePointContext(x0 + x, y, z0 + z), top - y);
                if (state == null) state = stone;
                if (check) {
                    checked++;
                    if (section.getBlockState(x, y & 15, z) != state) errors++;
                    continue;
                }
                if (state == air) continue;
                section.setBlockState(x, y & 15, z, state, false);
                writes++;
                // Lower, contiguous stone cannot raise either heightmap again.
                if (y >= top - 1 || y == high - 1) {
                    floor.update(x, y, z, state);
                    surface.update(x, y, z, state);
                }
                if (state != stone && picker.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty())
                    chunk.markPosForPostprocessing(new BlockPos(x0 + x, y, z0 + z));
            }
        }
        WINDOWS.increment();
        SECTIONS.add(sections.length);
        WRITES.add(writes);
        CHECKED.add(checked);
        ERRORS.add(errors);
        SKIPPED.add(skipped);
        if (!check) TIME.add(System.nanoTime() - started);
    }
}
