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
    // Fans spend unused transport steps on lateral spreading. Wave sources
    // read 12 cells and send sand at most four cells along the coast.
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
                        float[] elevation, float[] temperature, float[] precipitation,
                        boolean landforms, boolean regionalStrata) {
        /** Profile 4 uses the original folded beds and terrain traces. */
        public Input(long seed, int x0, int z0, int width, int height, float metersPerPixel,
                     float[] elevation, float[] temperature, float[] precipitation, boolean landforms) {
            this(seed, x0, z0, width, height, metersPerPixel, elevation, temperature, precipitation, landforms, false);
        }

        /** Older experiments and saved profile 3 retain the original kernel. */
        public Input(long seed, int x0, int z0, int width, int height, float metersPerPixel,
                     float[] elevation, float[] temperature, float[] precipitation) {
            this(seed, x0, z0, width, height, metersPerPixel, elevation, temperature, precipitation, false);
        }

        public Input {
            if (regionalStrata && !landforms)
                throw new IllegalArgumentException("Regional beds require landform processing");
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
            return simulate(this, Objects.requireNonNull(settings), null);
        }

        float[] apply(Settings settings, float[] traces) {
            if (traces != null && (!landforms || traces.length != width * height))
                throw new IllegalArgumentException("Expected one terrain trace per landform cell");
            return simulate(this, Objects.requireNonNull(settings), traces).elevation;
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

    /** Normalized intensities. Coarse is a fraction of retained sediment.
     * Upstream is a unit vector toward the dominant source, or zero when unknown.
     * Five 4-bit channels and one direction fit losslessly as a 24-bit integer
     * in the existing float plane cache. No bit reinterpretation or NaNs. */
    public record TerrainTrace(float erosion, float sediment, float coarse, float slide,
                               float glacier, float upstreamX, float upstreamZ) {
        public static final TerrainTrace NONE = new TerrainTrace(0, 0, 0, 0, 0, 0, 0);

        public static TerrainTrace decode(int packed) {
            if (packed == 0) return NONE;
            int d = (packed >>> 20) - 1;
            float unit = d >= 4 ? DIAGONAL : 1;
            return new TerrainTrace((packed & 15) / 15f, (packed >> 4 & 15) / 15f, (packed >> 8 & 15) / 15f,
                    (packed >> 12 & 15) / 15f, (packed >> 16 & 15) / 15f,
                    d < 0 ? 0 : DX[d] * unit, d < 0 ? 0 : DZ[d] * unit);
        }
    }

    /** Interpolate intensities at pixel centres, never the direction codes. */
    static float[] traceCrop(float[] source, int row, int col, int stride, int i, int j, int h, int w, int scale) {
        float[] out = new float[h * w];
        for (int r = 0; r < h; r++) {
            if (scale == 1) {
                System.arraycopy(source, (i + r - row) * stride + j - col, out, r * w, w);
                continue;
            }
            int z = (i + r - row * scale) * 2 + 1 - scale;
            float fz = z % (2 * scale) / (2f * scale);
            for (int c = 0; c < w; c++) {
                int x = (j + c - col * scale) * 2 + 1 - scale;
                float fx = x % (2 * scale) / (2f * scale);
                int k = z / (2 * scale) * stride + x / (2 * scale);
                int a = (int) source[k], b = (int) source[k + 1];
                int u = (int) source[k + stride], v = (int) source[k + stride + 1];
                int nearest = fz < .5f ? (fx < .5f ? a : b) : (fx < .5f ? u : v);
                int code = nearest & 0xf00000;
                for (int shift = 0; shift < 20; shift += 4) {
                    float north = (1 - fx) * (a >> shift & 15) + fx * (b >> shift & 15);
                    float south = (1 - fx) * (u >> shift & 15) + fx * (v >> shift & 15);
                    code |= Math.round((1 - fz) * north + fz * south) << shift;
                }
                if ((code >> 16 & 15) >= 3 && (nearest >> 16 & 15) < 3) code &= 0xfffff;
                out[r * w + c] = (code & 0xf0) == 0 ? code & ~0xf00 : code;
            }
        }
        return out;
    }

    static int direction(int x, int z) {
        if (x == 0) return z > 0 ? 2 : z < 0 ? 4 : 0;
        if (z == 0) return x > 0 ? 1 : 3;
        return x > 0 ? (z > 0 ? 5 : 8) : (z > 0 ? 6 : 7);
    }

    /** Optional bookkeeping only. Ground and river reads skip these extra arrays. */
    private static final class History {
        final float[] erosion, coarse, slide, dominant;
        final byte[] upstream;

        History(int n) {
            erosion = new float[n];
            coarse = new float[n];
            slide = new float[n];
            dominant = new float[n];
            upstream = new byte[n];
        }

        void deposit(int k, int source, int w, float mass, float coarseFraction, boolean debris) {
            coarse[k] += mass * coarseFraction;
            if (debris) slide[k] += mass;
            if (mass > dominant[k]) {
                dominant[k] = mass;
                upstream[k] = (byte) direction(source % w - k % w, source / w - k / w);
            }
        }

        private static int level(float value) {
            return Math.round(15 * Math.clamp(value, 0f, 1f));
        }

        int pack(int i, float spacing, float retained, float supplied, float ice, int iceDirection) {
            int sediment = level(retained / (.22f * spacing));
            int grain = sediment == 0 ? 0 : level(coarse[i] / supplied);
            int upstreamCode = level(ice / spacing) >= 3 ? iceDirection : upstream[i];
            return level(erosion[i] / (.25f * spacing)) | sediment << 4 | grain << 8
                    | level(slide[i] / (.40f * spacing)) << 12 | level(ice / spacing) << 16
                    | upstreamCode << 20;
        }
    }

    private static Result simulate(Input in, Settings settings, float[] traces) {
        int w = in.width + 2 * HALO, h = in.height + 2 * HALO, n = w * h;
        float[] bed = in.elevation;
        float spacing = in.metersPerPixel;
        int[] receiver = new int[n];
        float[] grade = new float[n], rain = new float[n], discharge = new float[n];
        float[] hardness = new float[n], delta = new float[n], delivered = new float[n];
        History history = traces == null ? null : new History(n);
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
            delta[i] = foldedLedge(settings.strata, rock, layer, grade[i], bed[i]);

            if (grade[i] > .40f && settings.landslide > 0) {
                float failure = .64f + .50f * rock - .24f * saturated;
                float slip = Math.max(0, grade[i] - failure) * spacing;
                if (slip > 0) {
                    float volume = settings.landslide * Math.min(1.25f * spacing, slip * .32f);
                    delta[i] -= volume;
                    // The talus pulse is routed after all downhill links exist.
                    // Store its volume separately from runoff in the second pass.
                    discharge[i] = -volume;
                    if (history != null) history.slide[i] = volume;
                }
            }
        }
        for (int i = w; i < n - w; i++) {
            if (discharge[i] < 0) {
                transport(i, -discharge[i], receiver, grade, bed, delivered, w, true, in.landforms, history);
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
            if (in.landforms) {
                // Runoff converging from multiple hillsides cuts a rill. Uniform
                // rain on a planar slope contributes at most 5.70 local pulses.
                float convergence = smooth(6, 19, discharge[i] / Math.max(.12f, rain[i]));
                capacity *= 1 + 1.45f * convergence * smooth(.04f, .26f, grade[i]);
            }
            float cut = settings.erosion * Math.min(.35f * (bed[i] - bed[receiver[i]]), capacity);
            delta[i] -= cut;
            if (history != null) history.erosion[i] += cut;
            transport(i, cut * settings.sediment, receiver, grade, bed, delivered, w, false, in.landforms, history);
        }

        float[] iceFlow = in.landforms && settings.glacier > 0 ? iceFlow(in, receiver, w) : null;
        if (in.landforms && settings.coast > 0)
            coastalDrift(in, settings.coast, hardness, delta, delivered, history, w, h);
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
                if (in.landforms && settings.coast > 0 && bed[i] < 0) {
                    // Retain deep cuts and tidal openings. Only shallow ledges
                    // flanked by open water can grow an emergent barrier.
                    boolean bar = bed[i] > -.14f * spacing && openShelf(bed, i, w);
                    float crest = bar ? .08f * spacing : Math.max(-.06f * spacing, .35f * bed[i]);
                    capacity = Math.min(capacity, Math.max(0, crest - bed[i] - delta[i]));
                }
                retained = Math.min(retained, capacity);
                deposited += retained;
                exported += delivered[i] - retained;
            }
            float change = delta[i] + retained;
            float ice = 0;
            int iceDirection = 0;
            if (iceFlow != null && iceFlow[i] > 0) {
                float strength = Math.min(1.18f, iceFlow[i] * .37f);
                ice = settings.glacier * troughCut(bed, i, w, spacing, strength);
                change -= ice;
                if (history != null && ice > 0) iceDirection = upstreamIce(i, w, receiver, iceFlow);
            } else if (!in.landforms && settings.glacier > 0 && bed[i] > 0 && in.temperature[i] < 3)
                change -= settings.glacier * glacialCut(bed, i, w, spacing, in.temperature[i], in.precipitation[i]);
            if (!in.landforms && settings.coast > 0 && bed[i] > -30 && bed[i] < 65)
                change += settings.coast * waveWork(bed, i, w, spacing, hardness[i]);
            int output = r * in.width + c;
            result[output] = bed[i] + change;
            if (in.regionalStrata && settings.strata > 0 && grade[i] > .45f && result[output] > spacing) {
                // Replace the fixed-period ledge only on exposed rock. Keep the
                // drainage links, transported load, channel floors and ice cuts.
                float channel = smooth(6, 19, discharge[i] / Math.max(.12f, rain[i]));
                float exposed = smooth(.45f, 1.1f, grade[i]) * smooth(spacing, 3 * spacing, result[output])
                        * (1 - channel) * (1 - smooth(0, .6f * spacing, ice + retained));
                if (exposed > 0) {
                    int x = in.x0 + c, z = in.z0 + r;
                    float layer = layerCoordinate(in.seed, x, z, bed[i]);
                    float old = foldedLedge(settings.strata, hardness[i], layer, grade[i], bed[i]);
                    float surface = result[output] - old;
                    RegionalStrata beds = RegionalStrata.at(in.seed, x, z);
                    // A resistant bed retreats less than its neighbours. Limit
                    // displacement by the local drop to avoid reversing a slope.
                    float resistance = .8f * (beds.strength(surface) - .5f) + 1.6f * beds.relief(surface);
                    float reach = Math.min(.72f, .4f * grade[i]);
                    float ledge = settings.strata * spacing * Math.clamp(resistance, -reach, reach);
                    result[output] += exposed * (ledge - old);
                }
            }
            if (history != null)
                traces[output] = history.pack(i, spacing, retained, delivered[i], ice, iceDirection);
        }
        double area = (double) spacing * spacing;
        return new Result(result, deposited * area, exported * area);
    }

    private static float foldedLedge(float strata, float rock, float layer, float grade, float elevation) {
        float phase = layer - (float) Math.floor(layer);
        return strata * 56 * rock * (smooth(.23f, .77f, phase) - phase)
                * smooth(.10f, .55f, grade) * smooth(5, 90, elevation);
    }

    /** Coarse debris comes to rest sooner than sediment suspended in runoff. */
    private static void transport(int source, float load, int[] receiver, float[] grade, float[] bed,
                                  float[] delta, int w, boolean debris, boolean landforms, History history) {
        int i = source;
        for (int step = 1; step <= TRANSPORT_STEPS && load > 0; step++) {
            int next = receiver[i];
            if (next == 0) break;
            float mobility = debris ? smooth(.18f, .83f, grade[next]) : smooth(.01f, .26f, grade[next]);
            float carry = step == TRANSPORT_STEPS || receiver[next] == 0 ? 0 : (debris ? .74f : .94f) * mobility;
            float deposit = load * (1 - carry);
            float coarse = debris ? .96f : .74f / (1 + .35f * (step - 1));
            if (landforms && mobility < .5f && deposit > .04f && grade[i] > .11f && bed[next] >= 0) {
                int reach = Math.min(3, TRANSPORT_STEPS + 1 - step);
                deposit = fan(source, i, next, w, reach, bed, delta, deposit, coarse, debris, history);
            }
            // Distribute alluvial fans and river-mouth bars across the adjacent
            // floodplain. Never spread back uphill over the source escarpment.
            if (!landforms && mobility < .5f && next >= w + 1 && next < bed.length - w - 1 && next % w != 0 && next % w != w - 1) {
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
            if (history != null) history.deposit(next, source, w, deposit, coarse, debris);
            load *= carry;
            i = next;
        }
    }

    /** A confined channel entering an open apron. The remaining load stays at
     * the apex. Longer, finer lobes must follow a continuous downhill path. */
    private static float fan(int source, int i, int next, int w, int reach, float[] bed, float[] delivered,
                             float deposit, float coarse, boolean debris, History history) {
        int x = next % w, z = next / w;
        if (x < 3 || x >= w - 3 || z < 3 || z >= bed.length / w - 3) return deposit;
        int dx = x - i % w, dz = z - i / w, across = dx * w - dz;
        float threshold = bed[next] + Math.min(4, (bed[i] - bed[next]) * .42f);
        if (Math.max(bed[next + across], bed[next - across]) > threshold) return deposit;
        float remainder = deposit;
        for (int side = -1; side <= 1; side++) {
            int previous = next;
            for (int length = 1; length <= reach; length++) {
                int spread = side * ((length + 1) / 2);
                int u = Math.clamp(length * dx - spread * dz, -length, length);
                int v = Math.clamp(length * dz + spread * dx, -length, length);
                int k = next + u + w * v;
                if (bed[k] > threshold || bed[k] > bed[previous] + 1.5f || bed[k] < 0) break;
                // Twin lobes leave a shallower active channel down the centre.
                float share = deposit * (side == 0 ? .055f : .135f) * (1 - .25f * (length - 1));
                if (debris) share *= .55f;
                delivered[k] += share;
                remainder -= share;
                if (history != null) history.deposit(k, source, w, share, coarse / (1 + length), debris);
                previous = k;
            }
        }
        return remainder;
    }

    /** Finite ice tongues can cross a local snowline, but decay on warmer ground.
     * All contributions follow the immutable drainage links, never a tile edge. */
    private static float[] iceFlow(Input in, int[] receiver, int w) {
        float[] flux = new float[receiver.length];
        for (int i = w; i < receiver.length - w; i++) {
            if (in.elevation[i] <= 0 || in.temperature[i] >= 3 || in.precipitation[i] <= 120) continue;
            float pulse = (1 - smooth(-7, 3, in.temperature[i])) * smooth(120, 1100, in.precipitation[i]);
            int j = i;
            for (int step = 0; step <= 10 && pulse > .005f; step++) {
                flux[j] += pulse;
                j = receiver[j];
                if (j == 0 || in.elevation[j] <= 0) break;
                pulse *= .83f * (1 - smooth(-1, 9, in.temperature[j]));
            }
        }
        return flux;
    }

    private static int upstreamIce(int i, int w, int[] receiver, float[] flux) {
        int best = 0;
        float max = 0;
        for (int d = 0; d < 8; d++) {
            int j = i + DZ[d] * w + DX[d];
            if (receiver[j] == i && flux[j] > max) {
                max = flux[j];
                best = d + 1;
            }
        }
        return best;
    }

    /** Opposing walls and a low longitudinal outlet distinguish troughs from faces. */
    private static float glacialCut(float[] bed, int i, int w, float spacing, float t, float p) {
        float ice = (1 - smooth(-7, 3, t)) * smooth(120, 1100, p);
        return troughCut(bed, i, w, spacing, ice);
    }

    private static float troughCut(float[] bed, int i, int w, float spacing, float ice) {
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

    private static boolean openShelf(float[] bed, int i, int w) {
        int sea = 0;
        for (int d = 0; d < 8; d++) {
            int k = i + DZ[d] * w + DX[d];
            if (bed[k] >= 0) continue;
            // A downslope trough opening at sea level stays submerged.
            if (bed[k] < bed[i] - 2 && bed[2 * i - k] < bed[i] - 2) return false;
            sea++;
        }
        return sea >= 6;
    }

    /** Littoral drift rotates the local offshore normal into the direction of
     * the regional swell. Sand crosses open shallows, never an intervening headland.
     * A submerged lee-side swale behind a bar remains connected at its ends. */
    private static void coastalDrift(Input in, float intensity, float[] hardness, float[] delta,
                                     float[] delivered, History history, int w, int h) {
        float[] fetch = new float[2];
        float[] bed = in.elevation;
        float spacing = in.metersPerPixel;
        for (int z = 12; z < h - 12; z++) for (int x = 12; x < w - 12; x++) {
            int i = z * w + x;
            if (bed[i] <= -30 || bed[i] >= 65) continue;
            float work = intensity * waveWork(bed, i, w, spacing, hardness[i], fetch);
            delta[i] += work;
            if (work >= 0) continue;
            if (history != null) history.erosion[i] -= work;
            float ax = Math.abs(fetch[0]), az = Math.abs(fetch[1]);
            int dx = ax < .42f * az ? 0 : (int) Math.signum(fetch[0]);
            int dz = az < .42f * ax ? 0 : (int) Math.signum(fetch[1]);
            int offshore = dz * w + dx;
            if (offshore == 0 || bed[i + offshore] >= 0) continue;
            int wx = in.x0 + x - HALO, wz = in.z0 + z - HALO;
            float swell = noise(in.seed ^ 0x692bc17L, wx, wz, 97);
            float along = dx * (.56f + swell) - dz * (.75f - swell);
            int tangent = (dx * w - dz) * (along < 0 ? -1 : 1);
            float sand = -work * (.32f + .47f * smooth(.05f, .95f, Math.abs(along)));
            // A low-energy strip of shallow water between the beach and the
            // crest provides the back-barrier habitat. Deep coasts bypass it.
            for (int step = 1; step <= 2; step++) {
                int lee = i + offshore + step * tangent;
                if (bed[lee] >= 0 || bed[lee] <= -.55f * spacing) break;
                int k = lee + offshore;
                if (bed[k] >= 0 || bed[k] <= -.38f * spacing) continue;
                float share = sand * (step == 1 ? .4f : .6f) * (1 - smooth(.09f, .38f, -bed[k] / spacing));
                delivered[k] += share;
                if (history != null) history.deposit(k, i, w, share, .13f, false);
            }
        }
    }

    /** Open-water fetch controls headland retreat and deposition on the shallow shelf. */
    private static float waveWork(float[] bed, int i, int w, float spacing, float rock) {
        return waveWork(bed, i, w, spacing, rock, null);
    }

    private static float waveWork(float[] bed, int i, int w, float spacing, float rock, float[] direction) {
        float fetch = 0, nearestLand = 4;
        float sx = 0, sz = 0;
        for (int d = 0; d < 8; d++) {
            int step = DZ[d] * w + DX[d];
            for (int k = 1; k <= 12; k++) {
                float h = bed[i + k * step];
                if (h >= 0) {
                    nearestLand = Math.min(nearestLand, k);
                    break;
                }
                float portion = smooth(0, 18, -h);
                fetch += portion;
                if (direction != null && bed[i] >= 0) {
                    sx += DX[d] * portion;
                    sz += DZ[d] * portion;
                }
            }
        }
        if (direction != null) {
            direction[0] = sx;
            direction[1] = sz;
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
