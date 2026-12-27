package com.github.xandergos.terraindiffusionmc.client;

/** Restrict shared biome temperature hints to the client weather tick, including mod particles. */
public final class WeatherParticleScope {
    private static volatile Thread owner;
    private WeatherParticleScope() {}

    public static void run(Runnable tick) {
        Thread previous = owner;
        owner = Thread.currentThread();
        try {
            tick.run();
        } finally {
            owner = previous;
        }
    }

    public static boolean active() {
        return owner == Thread.currentThread();
    }

    public static int phase(boolean precipitation, long[] rows, int dx, int dz) {
        return precipitation && active() ? AtmosphereMath.phase(rows, dx, dz) : 0;
    }
}
