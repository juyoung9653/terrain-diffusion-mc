package com.github.xandergos.terraindiffusionmc;

import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** Coordinates work already admitted by the column and cube schedulers. */
public final class CubicGenerationBudget {
    private static final LongAdder largerBatches = new LongAdder();
    private CubicGenerationBudget() {}

    public static int runHeight(int height) {
        if (height != 4) return height;
        largerBatches.increment();
        return 8;
    }

    public static Map<String,Long> snapshot() {
        return Map.of("batchRequests", largerBatches.sum());
    }
}
