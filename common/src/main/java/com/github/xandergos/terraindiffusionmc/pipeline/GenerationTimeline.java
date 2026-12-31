package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.function.Supplier;

/** Opt-in wall clock. Counts a stage once even when several workers run it.
 * Sum-of-worker-times and waiting in the BCC executor are separate counters.
 * Model time includes native calls, copies and any session setup, not device utilization.
 */
public final class GenerationTimeline {
    public static final boolean ENABLED = Boolean.getBoolean("td.inference.metrics");
    public static final int MODEL = 0, TERRAIN = 1, RIVER = 2, CUBE = 3, DRAINAGE = 4;
    private static final int[] active = new int[5];
    private static final long[] running = new long[32];
    private static long last = System.nanoTime(), cubeWait, cubeWork, cubeCount, modelLockWait;
    private static int mask;

    private GenerationTimeline() {}

    private static long sample() {
        long now = System.nanoTime();
        running[mask] += now - last;
        last = now;
        return now;
    }

    private static synchronized long enter(int stage, long submitted) {
        long now = sample();
        if (++active[stage] == 1) mask |= 1 << stage;
        if (stage == CUBE) cubeWait += now - submitted;
        if (stage == MODEL) modelLockWait += now - submitted;
        return now;
    }

    private static synchronized void exit(int stage, long start) {
        long now = sample();
        if (--active[stage] == 0) mask &= ~(1 << stage);
        if (stage == CUBE) {
            cubeCount++;
            cubeWork += now - start;
        }
    }

    public static <T> T measure(int stage, Supplier<T> action) {
        if (!ENABLED) return action.get();
        long start = enter(stage, 0);
        try { return action.get(); }
        finally { exit(stage, start); }
    }

    static long modelAcquired(long requested) { return enter(MODEL, requested); }
    static void modelFinished(long start) { exit(MODEL, start); }

    public static Runnable cube(Runnable action) {
        if (!ENABLED) return action;
        long submitted = System.nanoTime();
        return () -> {
            long start = enter(CUBE, submitted);
            try { action.run(); }
            finally { exit(CUBE, start); }
        };
    }

    public record Snapshot(long[] occupiedNanos, long modelLockWaitNanos,
                           long cubeTasks, long cubeWorkNanos, long cubeQueueNanos) {}

    public static synchronized Snapshot snapshot() {
        sample();
        return new Snapshot(running.clone(), modelLockWait, cubeCount, cubeWork, cubeWait);
    }
}
