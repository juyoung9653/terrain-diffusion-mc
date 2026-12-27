package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.Objects;

/**
 * Finite-support geomorphology on the decoded native grid, before interpolation.
 * All fluxes read the same bed. Routing a pulse from each source in row order
 * keeps floating point accumulation independent of request shape or thread order.
 * The river atlas handles drainage beyond this local catchment.
 */
public final class RealisticTerrain {
    private static final int RUNOFF_STEPS = 7;
    private static final int TRANSPORT_STEPS = 7;
    // One extra cell for the source gradient, one for spreading terminal fans.
    public static final int HALO = 1 + RUNOFF_STEPS + TRANSPORT_STEPS + 1;
    private static final int[] DX = {1, 0, -1, 0, 1, -1, -1, 1};
    private static final int[] DZ = {0, 1, 0, -1, 1, 1, -1, -1};
    private static final float DIAGONAL = .70710677f;

    private RealisticTerrain() {}

    /** Multipliers for replay experiments. Saved worlds always use DEFAULT. */
    public record Settings(float erosion, float sediment, float glacier,
                           float landslide, float coast, float strata) {
        public static final Settings DEFAULT = new Settings(1, 1, 1, 1, 1, 1);

        public Settings {
            for (float value : new float[]{erosion, sediment, glacier, landslide, coast, strata}) {
                if (!(value >= 0 && value <= 2)) throw new IllegalArgumentException("Terrain multiplier outside [0,2]");
            }
        }
    }

    /**
     * Bounds describe the output. All three row-major planes include HALO cells
     * on each side, in metres above sea level, degrees Celsius and mm/year.
     * Ownership stays with the caller. Treat the input planes as read-only.
     */
    public record Input(long seed, int x0, int z0, int width, int height, float metersPerPixel,
                        float[] elevation, float[] temperature, float[] precipitation) {
        public Input {
            if (width < 1 || height < 1 || !(metersPerPixel > 0) || !Float.isFinite(metersPerPixel))
                throw new IllegalArgumentException("Invalid native terrain dimensions or spacing");
            int count = Math.multiplyExact(Math.addExact(width, 2 * HALO), Math.addExact(height, 2 * HALO));
            if (elevation.length != count || temperature.length != count || precipitation.length != count)
                throw new IllegalArgumentException("Incomplete terrain halo");
            for (int k = 0; k < count; k++) {
                if (!Float.isFinite(elevation[k]) || !Float.isFinite(temperature[k])
                        || !Float.isFinite(precipitation[k]) || precipitation[k] < 0)
                    throw new IllegalArgumentException("Invalid terrain or climate sample at " + k);
            }
        }

        public float[] apply(Settings settings) {
            return applyWithBudget(settings).elevation();
        }

        public Result applyWithBudget(Settings settings) {
            return simulate(this, Objects.requireNonNull(settings));
        }

        public float[] original() {
            int stride = width + 2 * HALO;
            float[] out = new float[width * height];
            for (int r = 0; r < height; r++)
                System.arraycopy(elevation, (r + HALO) * stride + HALO, out, r * width, width);
            return out;
        }
    }

    /** Volumes for material arriving inside the output, excluding its halo.
     * Export is bed load carried beyond this pulse, not a second local deposit. */
    public record Result(float[] elevation, double depositedCubicMeters, double exportedCubicMeters) {}

    private static Result simulate(Input in, Settings settings) {
        int w = in.width + 2 * HALO, h = in.height + 2 * HALO, n = w * h;
        float[] bed = in.elevation;
        float spacing = in.metersPerPixel;
        int[] receiver = new int[n];
        float[] grade = new float[n], rain = new float[n], discharge = new float[n];
        float[] hardness = new float[n], delta = new float[n], delivered = new float[n];
        for (int r = 1; r < h - 1; r++) for (int c = 1; c < w - 1; c++) {
            int i = r * w + c, x = in.x0 + c - HALO, z = in.z0 + r - HALO;
            if (bed[i] < 0) continue;
            // Steepest descent in physical distance. Flats and closed basins
            // retain incoming sediment, and the sea is a terminal receiver.
            for (int d = 0; d < 8; d++) {
                int j = i + DZ[d] * w + DX[d];
                float slope = (bed[i] - bed[j]) * (d < 4 ? 1 : DIAGONAL) / spacing;
                if (slope > grade[i]) {
                    grade[i] = slope;
                    receiver[i] = j;
                }
            }
            float layer = layerCoordinate(in.seed, x, z, bed[i]);
            float rock = hardness[i] = hardness(in.seed, x, z, layer);
            float t = in.temperature[i], p = in.precipitation[i];
            float depth = waterDepth(bed[i], grade[i], t, p, rock);
            float saturated = 1 - smooth(0, 18, depth);
            float liquid = .22f + .78f * smooth(-9, 3, t);
            rain[i] = Math.min(3, p / 1000) * liquid * (.35f + .4f * saturated + .25f * rock);
            // Bedding dips with the regional fold. Stair-step relief fades
            // on flat and alluvial ground instead of contouring every slope.
            float phase = layer - (float) Math.floor(layer);
            delta[i] = settings.strata * 56 * rock * (smooth(.23f, .77f, phase) - phase)
                    * smooth(.10f, .55f, grade[i]) * smooth(5, 90, bed[i]);

            if (grade[i] > .40f && settings.landslide > 0) {
                float failure = .64f + .50f * rock - .24f * saturated;
                float slip = Math.max(0, grade[i] - failure) * spacing;
                if (slip > 0) {
                    float volume = settings.landslide * Math.min(1.25f * spacing, slip * .32f);
                    delta[i] -= volume;
                    // The talus pulse is routed after all downhill links exist.
                    // Store its volume separately from runoff in the second pass.
                    discharge[i] = -volume;
                }
            }
        }
        for (int i = w; i < n - w; i++) {
            if (discharge[i] < 0) {
                transport(i, -discharge[i], receiver, grade, bed, delivered, w, true);
                discharge[i] = 0;
            }
        }
        for (int i = w; i < n - w; i++) {
            float pulse = rain[i];
            if (pulse == 0) continue;
            int j = i;
            for (int step = 0; step <= RUNOFF_STEPS; step++) {
                discharge[j] += pulse;
                j = receiver[j];
                if (j == 0) break;
                pulse *= .90f;
            }
        }
        for (int i = w; i < n - w; i++) {
            if (receiver[i] == 0 || discharge[i] == 0 || settings.erosion == 0) continue;
            float power = (float) Math.sqrt(discharge[i]) * grade[i];
            float capacity = .47f * spacing * (1 - .73f * hardness[i]) * power / (1 + power);
            float cut = settings.erosion * Math.min(.35f * (bed[i] - bed[receiver[i]]), capacity);
            delta[i] -= cut;
            transport(i, cut * settings.sediment, receiver, grade, bed, delivered, w, false);
        }

        float[] result = new float[in.width * in.height];
        double deposited = 0, exported = 0;
        for (int r = 0; r < in.height; r++) for (int c = 0; c < in.width; c++) {
            int i = (r + HALO) * w + c + HALO;
            // Accumulate every tributary first. A single pulse cannot build a
            // fan higher than its angle of repose against the lowest neighbour.
            // Include burial space in pits; surplus remains mobile downstream.
            float retained = delivered[i];
            if (retained > 0) {
                float capacity = spacing;
                for (int d = 0; d < 8; d++) {
                    float adjacent = bed[i + DZ[d] * w + DX[d]];
                    float rise = .62f * spacing / (d < 4 ? 1 : DIAGONAL);
                    capacity = Math.min(capacity, Math.max(0, adjacent - bed[i] + rise));
                }
                retained = Math.min(retained, capacity);
                deposited += retained;
                exported += delivered[i] - retained;
            }
            float change = delta[i] + retained;
            if (settings.glacier > 0 && bed[i] > 0 && in.temperature[i] < 3)
                change -= settings.glacier * glacialCut(bed, i, w, spacing, in.temperature[i], in.precipitation[i]);
            if (settings.coast > 0 && bed[i] > -30 && bed[i] < 65)
                change += settings.coast * waveWork(bed, i, w, spacing, hardness[i]);
            result[r * in.width + c] = bed[i] + change;
        }
        double area = (double) spacing * spacing;
        return new Result(result, deposited * area, exported * area);
    }

    /** Coarse debris comes to rest sooner than sediment suspended in runoff. */
    private static void transport(int source, float load, int[] receiver, float[] grade, float[] bed,
                                  float[] delta, int w, boolean debris) {
        int i = source;
        for (int step = 1; step <= TRANSPORT_STEPS && load > 0; step++) {
            int next = receiver[i];
            if (next == 0) break;
            float mobility = debris ? smooth(.18f, .83f, grade[next]) : smooth(.01f, .26f, grade[next]);
            float carry = step == TRANSPORT_STEPS || receiver[next] == 0 ? 0 : (debris ? .74f : .94f) * mobility;
            float deposit = load * (1 - carry);
            // Distribute alluvial fans and river-mouth bars across the adjacent
            // floodplain. Never spread back uphill over the source escarpment.
            if (mobility < .5f && next >= w + 1 && next < bed.length - w - 1 && next % w != 0 && next % w != w - 1) {
                float share = deposit * .09f;
                for (int d = 0; d < 8; d++) {
                    int j = next + DZ[d] * w + DX[d];
                    if (bed[j] < bed[i] && bed[j] <= bed[next] + 4) {
                        delta[j] += share;
                        deposit -= share;
                    }
                }
            }
            delta[next] += deposit;
            load *= carry;
            i = next;
        }
    }

    /** Opposing walls and a low longitudinal outlet distinguish troughs from faces. */
    private static float glacialCut(float[] bed, int i, int w, float spacing, float t, float p) {
        float ice = (1 - smooth(-7, 3, t)) * smooth(120, 1100, p);
        float trough = 0;
        for (int axis = 0; axis < 4; axis++) {
            int cross = switch (axis) { case 0 -> 1; case 1 -> w; case 2 -> w + 1; default -> w - 1; };
            int along = switch (axis) { case 0 -> w; case 1 -> 1; case 2 -> w - 1; default -> w + 1; };
            float wall = Math.min(bed[i + 10 * cross], bed[i - 10 * cross]) - bed[i];
            float outlet = Math.min(bed[i + 5 * along], bed[i - 5 * along]) - bed[i];
            float relief = wall - Math.max(0, outlet) * 2;
            float floor = Math.min(bed[i + 3 * cross], bed[i - 3 * cross]);
            float widening = Math.min(Math.max(0, bed[i] - floor), spacing);
            trough = Math.max(trough, smooth(.8f * spacing, 4 * spacing, relief)
                    * (Math.min(1.6f * spacing, .18f * relief) + .52f * widening));
        }
        return ice * trough * smooth(0, 160, bed[i]);
    }

    /** Open-water fetch controls headland retreat and deposition on the shallow shelf. */
    private static float waveWork(float[] bed, int i, int w, float spacing, float rock) {
        float fetch = 0, nearestLand = 4;
        for (int d = 0; d < 8; d++) {
            int step = DZ[d] * w + DX[d];
            for (int k = 1; k <= 12; k++) {
                float h = bed[i + k * step];
                if (h >= 0) {
                    nearestLand = Math.min(nearestLand, k);
                    break;
                }
                fetch += smooth(0, 18, -h);
            }
        }
        float energy = smooth(4, 42, fetch);
        if (bed[i] < 0)
            return energy * (1 - smooth(1, 4, nearestLand)) * (1 - smooth(5, 30, -bed[i]))
                    * Math.min(.45f * -bed[i], .21f * spacing);
        return -energy * (1 - smooth(12, 65, bed[i])) * (.57f - .29f * rock) * spacing;
    }

    /** Positive depth in metres below the local surface. */
    public static float waterTableDepthMeters(long seed, int x, int z, float elevationMeters,
                                              float slope, float temperature, float annualRain) {
        return waterDepth(elevationMeters, slope, temperature, annualRain, rockHardness(seed, x, z, elevationMeters));
    }

    private static float waterDepth(float elevation, float slope, float t, float p, float rock) {
        float recharge = smooth(.12f, 1.8f, p / (500 + 20 * Math.max(0, t)));
        float drainage = smooth(.015f, .9f, slope);
        float depth = 1 + 34 * (1 - recharge) + 23 * drainage + 7 * (1 - rock);
        return Math.min(Math.max(0, elevation), depth);
    }

    /** Relative resistance of the exposed tilted bed, from 0 (soft) to 1 (hard). */
    public static float rockHardness(long seed, int x, int z, float elevationMeters) {
        return hardness(seed, x, z, layerCoordinate(seed, x, z, elevationMeters));
    }

    /** The same folded beds control the cliff face, the subsurface and erosion. */
    public static float layerCoordinate(long seed, int x, int z, float elevation) {
        float fold = noise(seed ^ 0x39280fd71L, x, z, 173);
        return (elevation + 198 * fold + 34 * noise(seed ^ 0x7ab4589L, x, z, 42)) / 120;
    }

    public static float hardness(long seed, int x, int z, float layer) {
        float phase = layer - (float) Math.floor(layer);
        float ridge = 1 - Math.abs(2 * phase - 1);
        return smooth(-.85f, .85f, .71f * noise(seed ^ 0x89331a2L, x, z, 311) + 1.08f * (ridge - .5f));
    }

    static float smooth(float a, float b, float value) {
        float f = Math.clamp((value - a) / (b - a), 0f, 1f);
        return f * f * (3 - 2 * f);
    }

    static float noise(long seed, int x, int z, int period) {
        int u = Math.floorDiv(x, period), v = Math.floorDiv(z, period);
        float fx = smooth(0, period, Math.floorMod(x, period));
        float fz = smooth(0, period, Math.floorMod(z, period));
        float a = random(seed, u, v), b = random(seed, u + 1, v);
        float c = random(seed, u, v + 1), d = random(seed, u + 1, v + 1);
        return (a + fx * (b - a)) * (1 - fz) + (c + fx * (d - c)) * fz;
    }

    static float random(long seed, int x, int z) {
        long h = seed ^ (long) x * 0x9e3779b97f4a7c15L ^ (long) z * 0xd1b54a32d192ed03L;
        h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L;
        h = (h ^ h >>> 27) * 0x94d049bb133111ebL;
        return ((h ^ h >>> 31) >>> 40) * 0x1.0p-23f - 1;
    }
}
