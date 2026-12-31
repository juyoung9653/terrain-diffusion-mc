package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Bridges completed C2ME columns and the BCC surface view. The caller supplies
 * the viewer adapter so TD has no hard dependency on the optional cubic mod.
 * No extra columns are requested. Never wait for the model on an unloaded
 * neighbour to guess where a surface could be.
 */
public final class SurfaceRegion {
    private SurfaceRegion() {}

    public record Band(ChunkPos column, int low, int high) {
        public int center() { return (low + high) >> 1; }
    }

    /**
     * Call from outside the server thread. The adapter runs on the server thread
     * and must retain and release its own viewer handles, including on failure.
     * After all bands have reached FULL, release those handles and the returned
     * ticket window on the server thread. Column FULL alone is not that barrier.
     */
    public static RegionTicketWindow load(ServerLevel level, Iterable<ChunkPos> columns, long timeout,
                                          TimeUnit unit, Consumer<Band> adapter)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (GenerationProfile.forLevel(level) != GenerationProfile.SERVER
                || !WorldOrogenyRiverState.enabled(level))
            throw new IllegalStateException("Surface region loading needs a dedicated TD river world");
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        var queue = new ArrayDeque<ChunkPos>();
        // Hold a small trailing strip. Drawing the first isolated column immediately
        // competes with C2ME for its not-yet-ready neighbours.
        int lead = 64, batch = 16;
        var tickets = RegionTicketWindow.loadOrdered(level, columns, timeout, unit, pos -> {
            queue.addLast(pos);
            if (queue.size() >= lead + batch) {
                for (int n = 0; n < batch; n++) adapter.accept(band(level, queue.removeFirst()));
            }
        });
        var server = level.getServer();
        try {
            server.submit(() -> {
                while (!queue.isEmpty()) adapter.accept(band(level, queue.removeFirst()));
            }).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            return tickets;
        } catch (InterruptedException | ExecutionException | TimeoutException | RuntimeException | Error failure) {
            server.execute(tickets::close);
            throw failure;
        }
    }

    /** Same inclusive bounds as a per-block BCC river view, with one tile lookup per column. */
    private static Band band(ServerLevel level, ChunkPos pos) {
        var settings = WorldOrogenyRiverState.settings();
        if (settings == null) throw new IllegalStateException("River world closed");
        int size = TerrainDiffusionConfig.tileSize();
        if (size < 16 || (size & 15) != 0) throw new IllegalStateException("Expected aligned terrain tiles");
        int x = pos.getMinBlockX(), z = pos.getMinBlockZ();
        int left = Math.floorDiv(x, size) * size, top = Math.floorDiv(z, size) * size;
        var data = LocalTerrainProvider.getInstance().fetchHeightmap(top, left, top + size, left + size);
        var water = data.orogenyWater;
        int low = HeightConverter.convertToMinecraftHeight(data.heightmap[z + 8 - top][x + 8 - left],
                settings.scale(), settings.terrainProfile()) - 1;
        int high = Math.max(low, level.getSeaLevel() - 1);
        for (int dz = 0; dz < 16; dz++) {
            short[] heights = data.heightmap[z + dz - top];
            int row = water == null ? 0 : z + dz - water.minZ;
            for (int dx = 0; dx < 16; dx++) {
                int col = water == null ? 0 : x + dx - water.minX;
                int bed = water == null ? Short.MIN_VALUE : water.surfaceY[row][col];
                if (bed == Short.MIN_VALUE) bed = HeightConverter.convertToMinecraftHeight(
                        heights[x + dx - left], settings.scale(), settings.terrainProfile()) - 1;
                low = Math.min(low, bed);
                high = Math.max(high, bed);
                if (water != null) high = Math.max(high, water.waterY[row][col]);
            }
        }
        return new Band(pos, Math.max(level.getMinSection(), (low >> 4) - 1),
                Math.min(level.getMaxSection() - 1, (high >> 4) + 2));
    }
}
