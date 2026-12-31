package com.github.xandergos.terraindiffusionmc;

import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** Coordinates work already admitted by the column and cube schedulers. */
public final class CubicGenerationBudget {
    private static final LongAdder largerBatches = new LongAdder();
    private static final LongAdder reducedConcurrency = new LongAdder();
    private static final java.util.concurrent.atomic.AtomicBoolean reported =
            new java.util.concurrent.atomic.AtomicBoolean();
    private CubicGenerationBudget() {}

    public static int runHeight(int height) {
        if (height != 4) return height;
        largerBatches.increment();
        return 8;
    }

    public static int localWorkers(int configured, int far, boolean contention) {
        if (!contention || configured <= 4 || configured <= far) return configured;
        reducedConcurrency.increment();
        int limit = Math.max(far, (configured + 1) / 2);
        if (reported.compareAndSet(false, true)) {
            org.slf4j.LoggerFactory.getLogger(CubicGenerationBudget.class)
                    .info("TD integrated server limiting cube workers to {} of {} during contention", limit, configured);
        }
        return limit;
    }

    public static Map<String,Long> snapshot() {
        return Map.of("batchRequests", largerBatches.sum(), "workerLimits", reducedConcurrency.sum());
    }
}
