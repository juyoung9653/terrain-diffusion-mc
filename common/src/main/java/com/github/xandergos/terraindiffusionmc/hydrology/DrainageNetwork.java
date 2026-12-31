package com.github.xandergos.terraindiffusionmc.hydrology;

/**
 * Drainage network on a regular grid: depression filling (priority-flood), flow directions (Rho8 on sloping ground,
 * see {@link #route}) and runoff-weighted flow accumulation.
 *
 * <p>Java fallback with no Minecraft dependencies so it can be unit-tested on synthetic terrain.
 *
 * <p>Outlets: every cell at or below {@code seaLevel} (the ocean), plus, if requested, every cell
 * on the grid border. Callers compute on a window with a margin and only use the central part, so
 * that border effects do not matter.
 */
public final class DrainageNetwork {
    /** Cell offsets of the 8 neighbours. */
    private static final int[] DR = {-1, -1, -1, 0, 0, 1, 1, 1};
    private static final int[] DC = {-1, 0, 1, -1, 1, -1, 0, 1};

    public final int height;
    public final int width;
    /** Downstream cell index for every cell, or -1 for outlets (ocean cells and window-edge exits). */
    public final int[] downstream;
    /** Runoff accumulated upstream of (and including) every cell. */
    public final float[] discharge;
    /** Elevation after depression filling (lakes become flat plus a tiny random slope). */
    public final float[] filled;
    /** True for cells that were raised by depression filling (lake / flat areas). */
    public final boolean[] inDepression;

    private DrainageNetwork(int h, int w, int[] downstream, float[] discharge, float[] filled, boolean[] dep) {
        this.height = h;
        this.width = w;
        this.downstream = downstream;
        this.discharge = discharge;
        this.filled = filled;
        this.inDepression = dep;
    }

    /** Heap key: float ordering in the high 32 bits, cell index in the low 32 bits. */
    private static long key(float v, int idx) {
        int b = Float.floatToIntBits(v);
        if (b < 0) b ^= 0x7FFFFFFF;
        return ((long) b << 32) | (idx & 0xFFFFFFFFL);
    }

    /**
     * @param elev        elevation in metres, row-major {@code height*width}
     * @param runoff      runoff produced by each cell (for example precipitation times cell area)
     * @param seaLevel    cells with elevation at or below this value are ocean outlets
     * @param edgesAreOutlets if true, water reaching the window border leaves the grid
     */
    public static DrainageNetwork compute(float[] elev, float[] runoff, int height, int width,
                                          float seaLevel, boolean edgesAreOutlets) {
        return compute(elev, runoff, height, width, seaLevel, edgesAreOutlets, null);
    }

    /**
     * As {@link #compute(float[], float[], int, int, float, boolean)}, with extra outlets: cells where {@code sinks} is
     * true drain nowhere (the bottom of a closed basin), so the land around them drains into them instead of being
     * filled up to the basin's rim.
     */
    public static DrainageNetwork compute(float[] elev, float[] runoff, int height, int width,
                                          float seaLevel, boolean edgesAreOutlets, boolean[] sinks) {
        return compute(elev, runoff, height, width, seaLevel, edgesAreOutlets, sinks, Integer.MIN_VALUE, 0);
    }

    /**
     * As {@link #compute(float[], float[], int, int, float, boolean, boolean[])}, with the window's first row and column
     * in world pixels (i0, j0): flow directions on sloping ground are then chosen by {@link #route} from the world
     * position, so overlapping windows agree. With i0 = Integer.MIN_VALUE every cell drains to its lowest neighbour.
     */
    public static DrainageNetwork compute(float[] elev, float[] runoff, int height, int width,
                                          float seaLevel, boolean edgesAreOutlets, boolean[] sinks, int i0, int j0) {
        return compute(elev, runoff, height, width, seaLevel, edgesAreOutlets, sinks, i0, j0, null);
    }

    /** As above; {@code guide} (or null) is the field gentle slopes' streams are steered down, see {@link #route}. */
    public static DrainageNetwork compute(float[] elev, float[] runoff, int height, int width,
                                          float seaLevel, boolean edgesAreOutlets, boolean[] sinks, int i0, int j0,
                                          float[] guide) {
        return flood(elev, runoff, height, width, seaLevel, edgesAreOutlets, sinks, i0, j0, guide);
    }

    /** Only the bounded accumulation is used for river maps. Keep the public full-network path intact. */
    static DrainageNetwork forRivers(float[] elev, int height, int width, boolean[] sinks,
                                    int i0, int j0, float[] guide) {
        return flood(elev, null, height, width, 0f, true, sinks, i0, j0, guide);
    }

    private static DrainageNetwork flood(float[] elev, float[] runoff, int height, int width, float seaLevel,
                                         boolean edgesAreOutlets, boolean[] sinks, int i0, int j0, float[] guide) {
        final int n = height * width;
        float[] filled = new float[n];
        int[] downstream = new int[n];
        boolean[] closed = new boolean[n];
        boolean[] dep = new boolean[n];
        java.util.Arrays.fill(downstream, -1);

        long[] heap = new long[n];
        int size = 0;
        boolean contracted = runoff == null && seaLevel == 0f && edgesAreOutlets && i0 != Integer.MIN_VALUE && width >= 3 && height >= 3;
        int[] order = contracted ? null : new int[n];
        int popped = 0;

        if (contracted) {
            size = contractSlopes(elev, filled, downstream, closed, sinks, heap, height, width);
            if (size < 0) {
                // Exceptional elevations retain the original queue ordering.
                contracted = false;
                order = new int[n];
                size = 0;
            }
        }
        if (!contracted) {
            for (int i = 0; i < n; i++) {
                int r = i / width, c = i % width;
                boolean ocean = elev[i] <= seaLevel;
                boolean edge = edgesAreOutlets && (r == 0 || c == 0 || r == height - 1 || c == width - 1);
                boolean sink = sinks != null && sinks[i];
                if (ocean || edge || sink) {
                    closed[i] = true;
                    filled[i] = elev[i];
                    // An ocean cell surrounded by eight other outlets cannot open
                    // a neighbour or be a routing candidate. Its order is immaterial.
                    if (ocean && r > 0 && c > 0 && r + 1 < height && c + 1 < width
                            && elev[i - 1] <= seaLevel && elev[i + 1] <= seaLevel
                            && elev[i - width] <= seaLevel && elev[i + width] <= seaLevel
                            && elev[i - width - 1] <= seaLevel && elev[i - width + 1] <= seaLevel
                            && elev[i + width - 1] <= seaLevel && elev[i + width + 1] <= seaLevel) continue;
                    size = push(heap, size, key(elev[i], i));
                }
            }
            // If nothing is an outlet, seed from the lowest cell so the algorithm still terminates.
            if (size == 0) {
                int best = 0;
                for (int i = 1; i < n; i++) if (elev[i] < elev[best]) best = i;
                closed[best] = true;
                filled[best] = elev[best];
                size = push(heap, size, key(elev[best], best));
            }

        }

        final float eps = 1e-3f;
        int[] offsets = {-width-1, -width, -width+1, -1, 1, width-1, width, width+1};
        while (size > 0) {
            long top = heap[0];
            size = pop(heap, size);
            int i = (int) top;
            if (order != null) order[popped++] = i;
            int r = i / width, c = i % width;
            float fi = filled[i];
            boolean interior = r > 0 && r + 1 < height && c > 0 && c + 1 < width;
            for (int k = 0; k < 8; k++) {
                if (!interior) {
                    int rr = r + DR[k], cc = c + DC[k];
                    if (rr < 0 || cc < 0 || rr >= height || cc >= width) continue;
                }
                int j = i + offsets[k];
                if (closed[j]) continue;
                closed[j] = true;
                float fj = elev[j];
                if (fj <= fi) {
                    // Randomised increment: flats drain along meandering paths instead of the
                    // straight diagonal lines a constant increment produces.
                    int h = j * 0x9E3779B1; h ^= h >>> 15; h *= 0x85EBCA6B; h ^= h >>> 13;
                    fj = fi + eps * (0.25f + 1.5f * ((h & 0xFFFF) / 65535f));
                    dep[j] = true;
                }
                filled[j] = fj;
                downstream[j] = i;
                size = push(heap, size, key(fj, j));
            }
        }

        if (i0 != Integer.MIN_VALUE) route(filled, dep, downstream, order, popped, height, width, i0, j0, guide);

        if (contracted) {
            // The rare underflow case can leave a certified slope with no winning facet.
            for (int i = 0; i < n; i++) if (downstream[i] == i) {
                long best = Long.MAX_VALUE;
                for (int off : offsets) best = Math.min(best, key(filled[i + off], i + off));
                downstream[i] = (int) best;
            }
        }
        if (runoff == null) return new DrainageNetwork(height, width, downstream, null, filled, dep);

        // Cells were popped in non-decreasing filled order and every cell is popped after its
        // downstream cell, so walking the pop order backwards visits all upstream cells first.
        float[] discharge = new float[n];
        for (int i = 0; i < n; i++) discharge[i] = Math.max(0f, runoff[i]);
        for (int t = popped - 1; t >= 0; t--) {
            int i = order[t];
            int d = downstream[i];
            if (d >= 0) discharge[d] += discharge[i];
        }
        return new DrainageNetwork(height, width, downstream, discharge, filled, dep);
    }

    /**
     * Cells with a strictly descending path to an outlet will be reached below their own
     * altitude. Flooding cannot raise or mark them as depressions. Two cheap sweeps prove
     * a subset of these paths. Only their frontier must enter the heap: every omitted
     * cell has all neighbours already closed. The unresolved interior uses the unchanged
     * ordered flood, including random increments and index tie breaking.
     *
     * The river path uses bounded accumulation only. Rho8 accepts strictly lower neighbours,
     * which necessarily precede a cell in a finite monotone flood. This avoids materialising
     * a pop-order permutation and then inverting it. Recover a certified cell's original
     * lowest parent in case the Rho8 step leaves it untouched.
     */
    private static int contractSlopes(float[] elev, float[] filled, int[] downstream, boolean[] closed,
                                      boolean[] sinks, long[] heap, int h, int w) {
        final int n = h * w;
        for (float e : elev) if (!Float.isFinite(e)) return -1;
        System.arraycopy(elev, 0, filled, 0, n);
        java.util.Arrays.fill(closed, 0, w, true);
        java.util.Arrays.fill(closed, n - w, n, true);
        for (int row = w; row < n - w; row += w) {
            closed[row] = closed[row + w - 1] = true;
            for (int i = row + 1; i < row + w - 1; i++) {
                float x = elev[i];
                if (x <= 0f || (sinks != null && sinks[i])) closed[i] = true;
                else if ((closed[i-w] && elev[i-w] < x) || (closed[i-1] && elev[i-1] < x)
                        || (closed[i-w-1] && elev[i-w-1] < x) || (closed[i-w+1] && elev[i-w+1] < x)) {
                    closed[i] = true;
                    downstream[i] = i;
                }
            }
        }
        for (int row = n - 2*w; row > 0; row -= w) {
            for (int i = row + w - 2; i > row; i--) {
                if (closed[i]) continue;
                float x = elev[i];
                if ((closed[i+w] && elev[i+w] < x) || (closed[i+1] && elev[i+1] < x)
                        || (closed[i+w-1] && elev[i+w-1] < x) || (closed[i+w+1] && elev[i+w+1] < x)) {
                    closed[i] = true;
                    downstream[i] = i;
                }
            }
        }
        int size = 0;
        for (int i = 0; i < n; i++) {
            if (!closed[i]) continue;
            if (i >= w && i < n - w && i % w != 0 && i % w != w - 1
                    && closed[i-1] && closed[i+1] && closed[i-w] && closed[i+w]
                    && closed[i-w-1] && closed[i-w+1] && closed[i+w-1] && closed[i+w+1]) continue;
            size = push(heap, size, key(elev[i], i));
        }
        return size;
    }

    /** Use only the same verified AVX2 library as routing. Returning false requests the Java loop. */
    public static boolean smoothWetland(float[] field, int height, int width, float[] result) {
        if (!NativeFacets.enabled || height < 1 || width < 1 || height > 2048 || width > 2048
                || field.length != (height + 4) * (width + 4) || result.length != height * width
                || !Boolean.parseBoolean(System.getProperty("td.wetland.nativeStencil", "true"))) return false;
        try {
            return NativeFacets.td_post_stencil(field, height, width, result) != 0;
        } catch (LinkageError | RuntimeException failure) {
            NativeFacets.enabled = false;
            System.getLogger(DrainageNetwork.class.getName()).log(System.Logger.Level.WARNING,
                    "Native smoothing failed, reverting to Java", failure);
            return false;
        }
    }

    /** Optional SIMD scoring for the bounded river path. Loading is opt-in and failure keeps Java routing. */
    private static final class NativeFacets {
        private static volatile boolean enabled = load();
        private static final boolean STEER = Boolean.parseBoolean(System.getProperty("td.river.vectorSteer", "true"));
        private static native int td_post_stencil(float[] field, int height, int width, float[] output);
        private static native int td_facets_v2(float[] filled, int height, int width, byte[] choices,
                                               float[] guide, int i0, int j0, int steer);

        private static boolean load() {
            String path = System.getProperty("td.river.facetsDll", "");
            if (path.isBlank()) return false;
            try {
                var dll = java.nio.file.Path.of(path);
                if (!dll.isAbsolute() || !java.nio.file.Files.isRegularFile(dll)
                        || !path.toLowerCase(java.util.Locale.ROOT).endsWith(".dll")
                        || !System.getProperty("os.name", "").startsWith("Windows")
                        || !"amd64".equalsIgnoreCase(System.getProperty("os.arch", "")))
                    throw new IllegalArgumentException("Expected an absolute Windows x64 DLL path");
                String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                        .getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(dll)));
                String expected = System.getProperty("td.river.facetsSha256", "");
                if (!expected.isEmpty() && !expected.equalsIgnoreCase(digest))
                    throw new IllegalArgumentException("Unexpected river DLL SHA-256");
                // Keep standalone hydrology builds free of a compile-time JNA dependency.
                Class.forName("com.sun.jna.Native").getMethod("register", Class.class, String.class)
                        .invoke(null, NativeFacets.class, path);
                // Verify the ABI and AVX2/FP mode once on a 3x10 east-facing plane.
                float[] plane = new float[30];
                for (int i = 0; i < 30; i++) plane[i] = 11 - i % 10;
                byte[] sample = new byte[30];
                if (td_facets_v2(plane, 3, 10, sample, null, 0, 0, 1) != 1)
                    throw new IllegalStateException("Unsupported river DLL or processor");
                for (int i = 11; i <= 18; i++) if (sample[i] != 8)
                    throw new IllegalStateException("Invalid river DLL result");
                System.getLogger(DrainageNetwork.class.getName()).log(System.Logger.Level.INFO,
                        "Native river facets ready, SHA-256 " + digest);
                return true;
            } catch (ReflectiveOperationException | java.io.IOException | java.security.NoSuchAlgorithmException
                     | RuntimeException | LinkageError failure) {
                if (failure instanceof java.lang.reflect.InvocationTargetException wrapped
                        && wrapped.getCause() instanceof Error error && !(error instanceof LinkageError)) throw error;
                System.getLogger(DrainageNetwork.class.getName()).log(System.Logger.Level.WARNING,
                        "Native river facets unavailable, using Java", failure);
                return false;
            }
        }

        static byte[] select(float[] filled, int height, int width, int i0, int j0, float[] guide,
                             int[] downstream, boolean[] dep) {
            if (guide != null && guide.length != filled.length) return null;
            if (!enabled || width < 10 || height < 3 || filled.length < 1024) return null;
            // Sample the active slope fraction before paying for any native buffer copies.
            // This is a scheduling decision only. Sparse and ocean grids use the original Java pass.
            int stride = filled.length / 127, active = 0;
            for (int i = stride / 2; i < filled.length; i += stride)
                if (downstream[i] >= 0 && !dep[i] && ++active == 12) break;
            if (active < 12) return null;
            byte[] indices = new byte[filled.length];
            try {
                if (td_facets_v2(filled, height, width, indices, STEER ? guide : null, i0, j0, STEER ? 1 : 0) == 1) return indices;
            } catch (LinkageError | RuntimeException failure) {
                System.getLogger(DrainageNetwork.class.getName()).log(System.Logger.Level.WARNING,
                        "Native river facets failed, using Java", failure);
            }
            enabled = false;
            return null;
        }
    }

    private static final float DIAG = (float) Math.sqrt(2);
    /** The 8 facets: cardinal neighbour (dr, dc), then the diagonal neighbour beside it. */
    private static final int[][] FACETS = {
            {0, 1, -1, 1}, {0, 1, 1, 1}, {1, 0, 1, 1}, {1, 0, 1, -1},
            {0, -1, 1, -1}, {0, -1, -1, -1}, {-1, 0, -1, -1}, {-1, 0, -1, 1}};

    /**
     * Flow directions on sloping ground by Rho8 (Fairfield and Leymarie 1991) over Tarboton's facets. The flood's own
     * parent is the lowest neighbour, which on a plane is a diagonal for any slope that isn't exactly along a grid axis
     * (a diagonal drops by up to sqrt 2 times more): every stream on a long even slope ran dead straight at 45 degrees,
     * side by side without meeting (Calvin, Nov 1, a dry coastal range). Here the true downhill direction is taken
     * from the steepest of the eight triangular facets round the cell, between its cardinal and diagonal neighbour,
     * and the cell drains to the diagonal with probability (angle from the cardinal) / 45 degrees, from a hash of the
     * world position: on average streams follow the real slope, wandering and meeting as on real hillsides. Only
     * neighbours popped before the cell are taken (so the order stays valid for accumulation and no loops form);
     * flats and filled depressions keep the flood's paths.
     *
     * <p>On gentle, even ground nothing in the terrain itself makes streams meet: real plains have shallow swales that
     * gather the water, far below what the model draws, and without them streams ran side by side all the way to the sea
     * (Calvin, Dec 8). There the downhill direction is turned toward the hollows of {@code guide}, a smooth noise in world
     * pixels; the stream still only ever steps to lower ground, so water levels and lakes are unchanged. Fades out
     * between {@link #STEER_FULL} and {@link #STEER_NONE} of fall per pixel, where the terrain has valleys of its own.
     */
    private static void route(float[] filled, boolean[] dep, int[] downstream, int[] order, int popped, int H, int W,
                              int i0, int j0, float[] guide) {
        int n = H * W;
        int[] pos = null;
        if (order != null) {
            pos = new int[n];
            java.util.Arrays.fill(pos, Integer.MAX_VALUE);
            for (int t = 0; t < popped; t++) pos[order[t]] = t;
        }
        byte[] facets = order == null ? NativeFacets.select(filled, H, W, i0, j0, guide, downstream, dep) : null;
        for (int i = 0; i < n; i++) {
            if (downstream[i] < 0 || dep[i]) continue;
            int r = i / W, c = i % W;
            float e0 = filled[i];
            float best = 0f, angle = 0f;
            int bestF = -1;
            // 8..15 encode a proven downhill heading. Close angular decisions and unusual
            // inputs use the original Java arithmetic on one winning facet or all eight (-1).
            int winner = facets == null ? -1 : facets[i];
            if (winner >= 8) {
                downstream[i] = i + HR[winner - 8] * W + HC[winner - 8];
                continue;
            }
            int first = winner < 0 ? 0 : winner, limit = winner < 0 ? 8 : winner + 1;
            for (int f = first; f < limit; f++) {
                int r1 = r + FACETS[f][0], c1 = c + FACETS[f][1], r2 = r + FACETS[f][2], c2 = c + FACETS[f][3];
                if (r1 < 0 || r1 >= H || c1 < 0 || c1 >= W || r2 < 0 || r2 >= H || c2 < 0 || c2 >= W) continue;
                float e1 = filled[r1 * W + c1], e2 = filled[r2 * W + c2];
                float s1 = e0 - e1, s2 = e1 - e2;
                // Outside the 45-degree facet the angle is clamped. Preserve atan2 on the
                // interior, signed-zero boundary and exceptional cases, with the original float rounding.
                float a = s2 < 0f ? 0f : s2 > 0f && s2 >= s1 ? (float) (Math.PI / 4)
                        : (float) Math.atan2(s2, s1), sl;
                if (a <= 0f) { a = 0f; sl = s1; }
                else if (a >= (float) (Math.PI / 4)) { a = (float) (Math.PI / 4); sl = (e0 - e2) / DIAG; }
                else sl = (float) Math.sqrt(s1 * s1 + s2 * s2);
                if (sl > best) { best = sl; angle = a; bestF = f; }
            }
            if (bestF < 0) continue;
            int x = j0 + c, z = i0 + r;
            int h = x * 0x9E3779B1 ^ z * 0x85EBCA6B;
            h ^= h >>> 15; h *= 0x2C1B3C6D; h ^= h >>> 12; h *= 0x297A2D39; h ^= h >>> 15;
            boolean diag = (h & 0xFFFF) / 65536f < angle / (float) (Math.PI / 4);
            if (guide != null && best < STEER_NONE && r > 0 && c > 0 && r < H - 1 && c < W - 1) {
                int d = steered(filled, pos, guide, i, W, bestF, angle, best, (h >>> 16) / 65536f);
                if (d >= 0) { downstream[i] = d; continue; }
            }
            int[] fc = FACETS[bestF];
            int a1 = (r + fc[0]) * W + c + fc[1], a2 = (r + fc[2]) * W + c + fc[3];
            int pick = diag ? a2 : a1, other = diag ? a1 : a2;
            if ((pos == null || pos[pick] < pos[i]) && filled[pick] < e0) downstream[i] = pick;
            else if ((pos == null || pos[other] < pos[i]) && filled[other] < e0) downstream[i] = other;
            // else: keep the flood's parent
        }
    }

    /** Fall (metres per pixel of 30 m) up to which streams are steered fully, and past which not at all. */
    private static final float STEER_FULL = 0.8f, STEER_NONE = 3f;
    /** How hard the guide pulls against the true downhill direction. */
    private static final float STEER = 2.2f;
    /** The 8 neighbours by heading: k * 45 degrees from +column toward +row. */
    private static final int[] HR = {0, 1, 1, 1, 0, -1, -1, -1}, HC = {1, 1, 0, -1, -1, -1, 0, 1};

    /** The neighbour cell i drains to when its downhill direction is turned toward the guide's hollows, or -1. */
    private static int steered(float[] filled, int[] pos, float[] guide, int i, int W, int facet, float angle, float fall,
                               float u) {
        int[] f = FACETS[facet];
        double ca = Math.cos(angle), sa = Math.sin(angle);
        // The facet's diagonal is its cardinal plus one step across it.
        double dr = ca * f[0] + sa * (f[2] - f[0]), dc = ca * f[1] + sa * (f[3] - f[1]);
        float w = STEER * Math.min(1f, (STEER_NONE - fall) / (STEER_NONE - STEER_FULL));
        double heading = Math.atan2(dr - w * 0.5f * (guide[i + W] - guide[i - W]), dc - w * 0.5f * (guide[i + 1] - guide[i - 1]));
        double h8 = heading / (Math.PI / 4);
        int lo = (int) Math.floor(h8);
        int pick = u < h8 - lo ? lo + 1 : lo, other = pick == lo ? lo + 1 : lo;
        int a = i + HR[pick & 7] * W + HC[pick & 7], b = i + HR[other & 7] * W + HC[other & 7];
        if ((pos == null || pos[a] < pos[i]) && filled[a] < filled[i]) return a;
        if ((pos == null || pos[b] < pos[i]) && filled[b] < filled[i]) return b;
        return -1;
    }

    /**
     * Accumulation restricted to upstream cells that reach a cell within {@code steps} flow steps.
     *
     * <p>Unlike {@link #discharge} this does not depend on how big the computed window is, as long
     * as the window extends at least {@code steps} cells beyond the area of interest. That is what
     * keeps rivers continuous across independently computed regions.
     */
    public float[] limitedDischarge(float[] runoff, int steps) {
        final int n = height * width;
        float[] base = new float[n];
        for (int i = 0; i < n; i++) base[i] = Math.max(0f, runoff[i]);
        // By doubling: sum[i] holds the runoff of the cells less than k steps upstream of i and jump[i] the cell k steps
        // down, for k = 1, 2, 4 ...; the cells k to 2k - 1 steps up are those less than k up from a cell k steps up.
        int m = steps + 1;   // cells 0 .. steps steps upstream
        float[] sum = base, out = null;
        int[] jump = downstream;
        int[] spare = null;
        float[] buffer = null;
        while (true) {
            if ((m & 1) != 0) {
                if (out == null) out = sum.clone();
                else {
                    // Cells less than k up, plus what was gathered so far at the cells k up.
                    float[] next = sum.clone();
                    for (int i = 0; i < n; i++) if (jump[i] >= 0) next[jump[i]] += out[i];
                    out = next;
                }
            }
            m >>= 1;
            if (m == 0) return out;
            float[] twice = buffer == null ? new float[n] : buffer;
            System.arraycopy(sum, 0, twice, 0, n);
            int[] far = spare == null ? new int[n] : spare;
            for (int i = 0; i < n; i++) {
                int d = jump[i];
                if (d >= 0) twice[d] += sum[i];
                far[i] = d >= 0 ? jump[d] : -1;
            }
            buffer = sum;
            spare = jump == downstream ? null : jump;
            sum = twice;
            jump = far;
        }
    }

    private static int push(long[] heap, int size, long v) {
        int i = size++;
        while (i > 0) {
            int p = (i - 1) >>> 1;
            if (heap[p] <= v) break;
            heap[i] = heap[p];
            i = p;
        }
        heap[i] = v;
        return size;
    }

    private static int pop(long[] heap, int size) {
        size--;
        if (size == 0) return 0;
        long v = heap[size];
        int i = 0;
        while (true) {
            int l = 2 * i + 1;
            if (l >= size) break;
            int rgt = l + 1;
            int m = (rgt < size && heap[rgt] < heap[l]) ? rgt : l;
            if (heap[m] >= v) break;
            heap[i] = heap[m];
            i = m;
        }
        heap[i] = v;
        return size;
    }
}
