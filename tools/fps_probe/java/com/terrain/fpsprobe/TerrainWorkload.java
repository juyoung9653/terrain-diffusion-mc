package com.terrain.fpsprobe;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** One remote, fresh FULL request while the ordinary shader scene is rendering. */
final class TerrainWorkload {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("fps-probe-terrain", Comparator.comparingLong(ChunkPos::toLong));
    private final ChunkPos pos;
    private final Path output;
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private record CompletedChunk(long elapsedNanos, Map<String, Object> metrics) { }
    private CompletableFuture<CompletedChunk> completion;

    static TerrainWorkload configured(Path receipt) {
        String value = System.getProperty("fpsprobe.terrainChunk");
        if (value == null) return null;
        String[] parts = value.split(",", -1);
        if (parts.length != 2) throw new IllegalArgumentException("expected chunk X,Z");
        return new TerrainWorkload(new ChunkPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1])),
                receipt.toAbsolutePath().resolveSibling("terrain-workload.json"));
    }

    private TerrainWorkload(ChunkPos pos, Path output) {
        this.pos = pos;
        this.output = output;
    }

    void start(MinecraftServer server, long sampleStartNanos) throws ReflectiveOperationException {
        evidence.put("x", pos.x);
        evidence.put("z", pos.z);
        Class<?> cfg = Class.forName("com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig");
        evidence.put("offload", cfg.getMethod("offloadModels").invoke(null));
        evidence.put("decoderPrecision", cfg.getMethod("decoderPrecision").invoke(null));
        evidence.put("before", metrics());
        long start = System.nanoTime();
        evidence.put("sampleOffsetNanos", start - sampleStartNanos);
        completion = server.submit(() -> {
            var source = server.overworld().getChunkSource();
            if (source.getChunkNow(pos.x, pos.z) != null) throw new IllegalStateException("terrain workload already loaded");
            int distance = 33 - ChunkLevel.byStatus(ChunkStatus.FULL);
            source.addRegionTicket(TICKET, pos, distance, pos);
            // The server-thread overload waits inline. Submit from a worker so
            // normal ticks and C2ME admission can continue while FULL is pending.
            return CompletableFuture.supplyAsync(() -> source.getChunkFuture(pos.x, pos.z, ChunkStatus.FULL, true))
                    .thenCompose(future -> future)
                    .thenApply(result -> {
                        var chunk = result.orElseThrow(() -> new IllegalStateException("FULL chunk unavailable"));
                        if (!chunk.getPos().equals(pos)) throw new IllegalStateException("terrain workload coordinates changed");
                        long elapsedNanos = System.nanoTime() - start;
                        try {
                            return new CompletedChunk(elapsedNanos, metrics());
                        } catch (ReflectiveOperationException error) {
                            throw new CompletionException(error);
                        }
                    }).whenCompleteAsync((time, error) -> source.removeRegionTicket(TICKET, pos, distance, pos), server);
        }).thenCompose(future -> future);
    }

    void finish() throws Exception {
        if (completion == null) throw new IllegalStateException("terrain workload did not start");
        evidence.put("fullChunkCompleted", false);
        try {
            if (!completion.isDone()) throw new IllegalStateException("terrain workload did not complete during frame sampling");
            CompletedChunk chunk = completion.join();
            evidence.put("after", chunk.metrics());
            evidence.put("fullChunkNanos", chunk.elapsedNanos());
            evidence.put("fullChunkCompleted", true);
        } catch (RuntimeException error) {
            evidence.put("failure", error.toString());
            evidence.put("atSampleEnd", metrics());
            throw error;
        } finally {
            Files.writeString(output, new Gson().toJson(evidence));
        }
    }

    private static Map<String, Object> metrics() throws ReflectiveOperationException {
        Class<?> model = Class.forName("com.github.xandergos.terraindiffusionmc.pipeline.OnnxModel");
        Object totals = model.getMethod("runtimeMetrics").invoke(null);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("provider", model.getMethod("getResolvedInferenceProvider").invoke(null));
        for (String key : new String[]{"sessionAttempts", "sessionNanos", "runAttempts", "runNanos"}) {
            values.put(key, totals.getClass().getMethod(key).invoke(totals));
        }
        Map<String, Long> calls = new LinkedHashMap<>();
        for (var entry : ((Map<?, ?>) model.getMethod("modelRunMetrics").invoke(null)).entrySet()) {
            Object counters = entry.getValue();
            calls.put(entry.getKey().toString(), (long) counters.getClass().getMethod("calls").invoke(counters));
        }
        values.put("callsByModel", calls);
        return values;
    }
}
