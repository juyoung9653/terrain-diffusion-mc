package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Optional observer installed by a dedicated diagnostic run. No retained world or block references. */
public final class HabitatTrace {
    public interface Sink {
        boolean watches(int x, int z);
        default boolean watchesSoil(int x, int z) { return false; }
        default int caveY(int x, int z) { return Integer.MIN_VALUE; }
        void record(int x, int y, int z, String stage, String detail);
    }

    private static volatile Sink sink;

    private HabitatTrace() { }

    public static synchronized void install(Sink observer) {
        if (observer != null && sink != null) throw new IllegalStateException("Habitat observer already active");
        sink = observer;
    }

    public static boolean enabled() { return sink != null; }

    public static boolean watches(int x, int z) {
        Sink observer = sink;
        return observer != null && observer.watches(x, z);
    }

    public static int caveY(int x, int z) {
        Sink observer = sink;
        return observer == null ? Integer.MIN_VALUE : observer.caveY(x, z);
    }

    public static boolean watchesSoil(int x, int z) {
        Sink observer = sink;
        return observer != null && observer.watchesSoil(x, z);
    }

    public static void record(int x, int y, int z, String stage, String detail) {
        Sink observer = sink;
        if (observer != null) observer.record(x, y, z, stage, detail);
    }
}
