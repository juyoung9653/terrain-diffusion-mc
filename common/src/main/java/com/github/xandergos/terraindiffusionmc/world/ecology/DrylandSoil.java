package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;

/** Revision 2. Exposed, tillable soil on dry land with no evidence of sand transport. */
final class DrylandSoil {
    private DrylandSoil() {}

    static float deficit(Sample local, Sample palette) {
        // Moisture already includes slope drainage and shelter. A borrowed boundary
        // sample may protect turf but cannot make a moist local column dry.
        if (local.wetness() > 0 || local.marineInfluence() > 0
                || Math.max(local.treeCover(), palette.treeCover()) > 0) return 0;
        float moisture = Math.max(local.moisture(), palette.moisture());
        float heat = Math.min(local.temperature(), palette.temperature());
        return smooth(12, 17, heat) * (1 - smooth(.28f, .30f, moisture));
    }

    static boolean supportsExposure(Sample nearby, SlopeDeposits.Soil soil, int beforeTransport) {
        return nearby != null && nearby.biomeId() > 0
                && expose(deficit(nearby, nearby), soil, beforeTransport);
    }

    static boolean expose(float deficit, SlopeDeposits.Soil soil) {
        return expose(deficit, soil, soil.depth());
    }

    static boolean expose(float deficit, SlopeDeposits.Soil soil, int beforeTransport) {
        // Retain deep deposits. The six-layer weathering model supplies both
        // thickness and texture. Fine earth retains one extra layer's worth of
        // moisture compared with the same thickness of coarse material.
        if (soil.depth() <= 0 || soil.depth() >= 4) return false;
        // A coarse apron on coarse soil increases thickness without adding
        // a full layer of water-holding earth. Keep the physical depth intact.
        boolean coarse = soil.base() == SlopeDeposits.Layer.COARSE;
        boolean apron = soil.top() == SlopeDeposits.Layer.COARSE || soil.top() == SlopeDeposits.Layer.GRAVEL;
        int retained = coarse && apron ? Math.min(beforeTransport, soil.depth())
                : soil.depth() + (coarse ? 0 : 1);
        return deficit * 6 > retained;
    }
}
