package com.github.xandergos.terraindiffusionmc.pipeline;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** Model-free harness stub. */
public final class OnnxModel implements AutoCloseable {
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch release;
    static String failOn;
    static final List<String> closed = new ArrayList<>();
    private final String name;

    static void blockConstruction(CountDownLatch started, CountDownLatch finish) {
        entered = started;
        release = finish;
    }

    OnnxModel(Path path, String name) {
        this.name = name;
        if (name.equals(failOn)) throw new UnsatisfiedLinkError(name);
        if (entered != null) {
            entered.countDown();
            try { release.await(); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Native construction was interrupted", interrupted);
            }
        }
    }

    OnnxModel(Path path, String name, boolean preoptimizedGpuGraph) {
        this(path, name);
    }

    @Override
    public void close() {
        closed.add(name);
    }
}
