package com.github.xandergos.terraindiffusionmc.pipeline;

/** The independent profile's surface selection, keeping the shore ID alongside the climate.
 * The archived relief has no 288-block habitat halo. Continue its nearest edge for context
 * only. No extended cell is displayed or counted as a measured elevation. */
public final class ClimateWindow {
    private final ShoreContext shore;
    private final float[] slope;
    public final float[] retention;

    public ClimateWindow(long seed, int x, int z, int n, float[] metres) {
        int pad = MacroBiomeContext.CONTEXT_PAD + 1, size = n + pad * 2;
        shore = MacroBiomeContext.terrain(extend(metres, n, pad), z-pad, x-pad, size, size,
                1, 30, z, x, n, n, seed, true);
        var padded = extend(metres, n, 1);
        slope = BiomeClassifier.computeSlopeRatio(padded, n, n, 30);
        retention = EcologyClassifier.snowRetention(padded, n, n, 30);
    }

    private static float[] extend(float[] metres, int n, int pad) {
        int size = n + 2 * pad;
        float[] out = new float[size * size];
        for (int r = 0; r < size; r++) for (int c = 0; c < size; c++)
            out[r*size+c] = metres[Math.clamp(r-pad, 0, n-1)*n + Math.clamp(c-pad, 0, n-1)];
        return out;
    }

    public EcologyClassifier.Selection select(int i, int x, int z, float h, BroadEcologyClimate.Values b) {
        return EcologyClassifier.select(x, z, h, slope[i], b.temperature(), b.precipitation(), b.elevation(),
                shore.waterDistanceBlocks(i), shore.openWaterFraction(i), shore.reliefSlope(i),
                shore.valleyPotential(i), shore.marinePotential(i), shore.alpineRelief(i), true);
    }
}
