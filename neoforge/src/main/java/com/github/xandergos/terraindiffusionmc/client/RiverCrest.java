package com.github.xandergos.terraindiffusionmc.client;

/** World-space motion in blocks per client tick. Shape coordinates run from upstream (-1) to downstream (+1). */
public final class RiverCrest {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("terrainDiffusion.riverWaves", "true"));
    static final double RADIUS = .5;
    static final double RANGE = 24;
    static final int MAX_TICKS = 56;

    private RiverCrest() { }

    static double step(double speed) {
        // Let the last few quantized units at an estuary come almost to rest.
        return .19 * Math.sqrt(speed);
    }

    static float envelope(float progress, double distanceSquared) {
        float age = Math.clamp(6 * Math.min(progress, 1 - progress), 0, 1);
        float near = (float) Math.clamp((RANGE * RANGE - distanceSquared) / (RANGE * RANGE - 16 * 16), 0, 1);
        return age * near;
    }

    static float bend(float along, float phase) {
        return .052f * (float) Math.sin(phase + 2 * along);
    }

    static float halfWidth(float along, float phase) {
        return (1 - along * along) * (.13f + .042f * (float) Math.sin(phase - 3 * along));
    }

    static float opacity(float along, float strength) {
        // Photon discards alpha below .1. Keep both halves of the reflection above
        // that threshold at the spine, tapering to transparent at the perimeter.
        return (1 - along * along) * (.30f + .09f * strength);
    }
}
