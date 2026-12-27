package com.github.xandergos.terraindiffusionmc.client;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/** Publishes immutable chunk snapshots to the ocean worker, never a LevelChunk or BlockState. */
public final class RiverOcean {
    public interface Processor {
        void terrainDiffusion$changed(int x, int z, int[] cells);
        RiverOcean terrainDiffusion$riverOcean();
        RiverOceanMesh terrainDiffusion$riverMesh();
    }

    private static final Map<Object, RiverOcean> BY_LEVEL = new WeakHashMap<>();
    public final Map<Long, int[]> chunks = new ConcurrentHashMap<>();
    private WeakReference<Processor> processor = new WeakReference<>(null);

    private RiverOcean() {}

    public static synchronized RiverOcean attach(Object oceanWorld, Processor worker) {
        try {
            Object level = oceanWorld.getClass().getMethod("getLevel").invoke(oceanWorld);
            if (level == null) return null;
            var river = BY_LEVEL.computeIfAbsent(level, ignored -> new RiverOcean());
            river.processor = new WeakReference<>(worker);
            return river;
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            return null;
        }
    }

    static synchronized void publish(Object level, long pos, int[] cells) {
        RiverOcean river = cells == null ? BY_LEVEL.get(level) : BY_LEVEL.computeIfAbsent(level, ignored -> new RiverOcean());
        if (river == null) return;
        int[] old = cells == null ? river.chunks.remove(pos) : river.chunks.put(pos, cells);
        var worker = river.processor.get();
        if (worker == null) return;
        int x = (int) pos << 4, z = (int) (pos >>> 32) << 4;
        // Full resends may replace an old height. Invalidate both using Physics's own event queue.
        if (old != null) worker.terrainDiffusion$changed(x, z, old);
        if (cells != null) worker.terrainDiffusion$changed(x, z, cells);
    }
}
