package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.TerrainTrace;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.smooth;

/** The terrain solver has already moved the surface. Use its loads to sort existing blocks in place. */
final class SlopeDeposits {
    private SlopeDeposits() {}

    enum Layer { KEEP, DIRT, COARSE, GRAVEL, CLAY }
    record Soil(int depth, Layer top, Layer base) {}

    static Soil soil(Sample s, TerrainTrace trace, int depth, float hardness, float patch) {
        // A wall is still rock. A depositing foot cannot bury a cliff or a steep step.
        if (depth <= 0) return new Soil(0, Layer.KEEP, Layer.KEEP);
        float gentle = 1 - smooth(.15f, .65f, s.slope());
        float load = trace.sediment() * gentle;
        float fines = load * (1 - trace.coarse());
        float rubble = load * trace.coarse();
        float loss = Math.max(trace.erosion(), trace.slide()) * (1 - load);
        float weathering = smooth(.32f, 1.35f, s.moisture()) * smooth(-7, 12, s.temperature());
        // Resist stripping the final organic layer on level ground. On exposed
        // slopes a fresh slide can cut through the entire soil mantle.
        float stripping = loss * (1.7f + 1.6f * hardness + .8f * s.slope());
        int lower = s.slope() > .28f && loss > .43f + .23f * patch ? 0 : 1;
        int thickness = Math.clamp(depth + Math.round(2.6f * fines + rubble - stripping), lower, 6);
        Layer top = Layer.KEEP;
        if (rubble > .25f + .25f * patch) top = Layer.GRAVEL;
        else if (rubble + loss > .24f + .34f * patch) top = Layer.COARSE;
        // Fines collect beneath a living topsoil. The weathered basal contact
        // grades through stony earth into bedrock on drier, less altered slopes.
        Layer base = fines * weathering > .25f + .32f * patch ? Layer.CLAY
                : patch < .40f + .4f * rubble + .26f * loss + .2f * hardness - .28f * weathering
                ? Layer.COARSE : Layer.DIRT;
        return new Soil(thickness, top, base);
    }

    /** Larger fragments can travel farther down a rockfall apron. */
    static float sorting(CliffProfile cliff, TerrainTrace trace, float hardness) {
        return Math.clamp(.66f * cliff.runout() + .24f * hardness
                + .46f * trace.coarse() * trace.sediment(), 0, 1);
    }

    static boolean iceTrail(TerrainTrace trace) {
        return trace.glacier() >= .2f && (trace.upstreamX() != 0 || trace.upstreamZ() != 0);
    }

    @FunctionalInterface
    interface Traces { TerrainTrace at(int x, int z); }
    record Source(int x, int y, int z) {}

    /** Follow the centre of a boulder back up the ice path, one native cell at a
     * time. Read only the owning tile and keep the last higher outcrop on it. */
    static Source origin(short[][] heights, Traces traces, int x, int z, int scale, float metres) {
        int start = heights[z][x];
        int highest = start, sx = x, sz = z;
        for (int i = 0; i < 8; i++) {
            TerrainTrace t = traces.at(x, z);
            if (!iceTrail(t)) break;
            // The trace encodes one of eight neighbouring native cells as a unit vector.
            // A diagonal advances a full cell along both axes at every world scale.
            x += (int) Math.signum(t.upstreamX()) * scale;
            z += (int) Math.signum(t.upstreamZ()) * scale;
            if (z < 0 || z >= heights.length || x < 0 || x >= heights[z].length) break;
            int elevation = heights[z][x];
            if (elevation < highest - metres) break;
            if (elevation > highest) {
                highest = elevation;
                sx = x;
                sz = z;
            }
        }
        return highest > start ? new Source(sx, 62 + (int) Math.floor(highest / metres), sz) : null;
    }
}
