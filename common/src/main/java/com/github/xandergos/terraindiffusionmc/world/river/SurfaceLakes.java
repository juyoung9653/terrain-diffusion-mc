package com.github.xandergos.terraindiffusionmc.world.river;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Bounded, outlet-aware lake model. A pit owns its search, independently of which
 * chunk requested it. All decisions use native pixels, including contributing
 * slopes across region edges. The search never uses chunk or atlas edges as dams.
 */
public final class SurfaceLakes {
    private static final int SEA = 62;
    private static final int RADIUS = 192, FLOW_STEPS = 64;
    private static final int MIN_AREA = 24, MIN_HEAD_M = 6, VISIT_LIMIT = 49152;
    private static final int INNER = 9; // include aquifer recharge and shore support across edges
    private static final int SEARCH = RADIUS + INNER;
    private static final int HALO = SEARCH + RADIUS + FLOW_STEPS + 2;

    /**
     * Coordinates are block coordinates, elevations are metres except waterY (top water block).
     * The normalized annual budget uses the same rainfall / evaporative-demand proxy as rivers.
     * Storage is in native cubic metres, prior to projecting the shore to blocks.
     */
    public record Lake(int x, int z, int waterY, int area, int spillX, int spillZ,
                       int stageMeters, int sillMeters, int catchment, double storage,
                       double runoff, double rain, double evaporation, double recharge, double outflow) {}

    public static final SurfaceLakes EMPTY = new SurfaceLakes(0, 0, 0, 1, new short[0], null, List.of());
    private final int left, top, pitch, scale, chunkSide;
    private final short[] map;
    private final short[] backwater;
    private final byte[] moisture, deltas;
    private final BitSet chunks;
    private final List<Lake> lakes;

    private SurfaceLakes(int x, int z, int side, int scale, short[] map, byte[] deltas, List<Lake> lakes) {
        this.scale = scale;
        left = x;
        top = z;
        pitch = side + 2 * INNER;
        this.map = map;
        this.deltas = deltas;
        this.moisture = new byte[map.length];
        this.backwater = new short[map.length];
        this.lakes = List.copyOf(lakes);
        chunkSide = side * scale / 16;
        chunks = new BitSet();
        // A shoreline seal may be owned by a dry neighbouring chunk.
        if (map.length != 0) for (int j = 0; j < pitch; j++) for (int i = 0; i < pitch; i++) {
            if (map[j * pitch + i] == 0) continue;
            for (int v = Math.max(-8, -j); v <= Math.min(8, pitch - 1 - j); v++)
                for (int u = Math.max(-8, -i); u <= Math.min(8, pitch - 1 - i); u++) {
                    int s = 64 - u * u - v * v;
                    int k = (j + v) * pitch + i + u;
                    if (s > moisture[k]) moisture[k] = (byte) s;
                    // Where a river cut through the rim, grade its junction with the
                    // lake over several pixels, never raising a free-standing dam.
                    int distance = Math.max(Math.abs(u), Math.abs(v));
                    int head = map[j * pitch + i] - Math.max(0, distance - 1) * scale;
                    if (head > backwater[k]) backwater[k] = (short) head;
                }
            int x0 = Math.max(0, (i - INNER - 1) * scale >> 4);
            int z0 = Math.max(0, (j - INNER - 1) * scale >> 4);
            int x1 = Math.min(chunkSide - 1, ((i - INNER + 2) * scale - 1) >> 4);
            int z1 = Math.min(chunkSide - 1, ((j - INNER + 2) * scale - 1) >> 4);
            for (int cz = z0; cz <= z1; cz++) if (x1 >= x0)
                chunks.set(cz * chunkSide + x0, cz * chunkSide + x1 + 1);
        }
    }

    List<Lake> lakes() { return lakes; }
    long bytes() { return (long) map.length * (deltas == null ? 5 : 6) + chunks.size() / 8L; }

    int delta(int x, int z) {
        if (deltas == null) return 0;
        int i = Math.floorDiv(x, scale) - left + INNER, j = Math.floorDiv(z, scale) - top + INNER;
        return i < 0 || i >= pitch || j < 0 || j >= pitch ? 0 : deltas[j * pitch + i];
    }

    int deltaBed(int x, int z, int bed, int level) {
        int load = delta(x, z);
        if (load < 40 || level - bed > 4 * scale) return bed;
        // A submerged shelf, never a dam or a change to the spill elevation.
        return Math.min(level - 1, bed + Math.max(1, scale * load / 90));
    }

    int backwater(int x, int z) {
        if (backwater.length == 0) return 0;
        int i = Math.floorDiv(x, scale) - left + INNER, j = Math.floorDiv(z, scale) - top + INNER;
        return i < 0 || i >= pitch || j < 0 || j >= pitch ? 0 : backwater[j * pitch + i];
    }

    /** A closed lake recharges the aquifer most strongly below its bed.
     * Fade out on the native grid, including when the shore crosses a chunk. */
    public float rechargedDepth(int x, int z, float dryDepth) {
        if (moisture.length == 0) return dryDepth;
        int i = Math.floorDiv(x, scale) - left + INNER, j = Math.floorDiv(z, scale) - top + INNER;
        if (i < 0 || i >= pitch || j < 0 || j >= pitch) return dryDepth;
        float t = moisture[j * pitch + i] / 64f;
        return dryDepth + (Math.min(dryDepth, 1.5f) - dryDepth) * (t*t*(3-2*t));
    }

    boolean touchesChunk(int cx, int cz) {
        if (map.length == 0) return false;
        int i = cx - (left * scale >> 4), j = cz - (top * scale >> 4);
        return i >= 0 && i < chunkSide && j >= 0 && j < chunkSide && chunks.get(j * chunkSide + i);
    }

    /** Positive = standing water. Negative = a one-block watertight rim, zero = no change. */
    int surface(int x, int z, int groundY) {
        if (map.length == 0) return 0;
        int ix = Math.floorDiv(x, scale) - left + INNER, iz = Math.floorDiv(z, scale) - top + INNER;
        if (ix < 1 || iz < 1 || ix >= pitch - 1 || iz >= pitch - 1) return 0;
        int i = iz * pitch + ix;
        int y = map[i];
        if (y > 0 && (scale == 1 || groundY <= y)) return y;
        // At high scale use all four contributors of the interpolation stencil.
        // Prevent a one-column leak at a diagonal valley or a dry cave entrance.
        int shore = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++)
            shore = Math.max(shore, map[i + dz * pitch + dx]);
        if (shore == 0) return 0;
        if (scale > 1 && groundY < shore) {
            int sx = Math.floorMod(x, scale) * 2 + 1 < scale ? -1 : 1;
            int sz = (Math.floorMod(z, scale) * 2 + 1 < scale ? -1 : 1) * pitch;
            int adjacent = Math.max(map[i + sx + sz], Math.max(map[i + sx], map[i + sz]));
            if (adjacent > groundY) return adjacent;
        }
        return -shore;
    }

    static SurfaceLakes plan(int x, int z, int side, int scale, InfiniteRiverPlanner.Terrain terrain) {
        return plan(x, z, side, scale, terrain, false);
    }

    static SurfaceLakes plan(int x, int z, int side, int scale, InfiniteRiverPlanner.Terrain terrain,
                             boolean deltas) {
        if (side < 16 || side > 1024 || side % 16 != 0 || (x | z) % 16 != 0
                || scale < 1 || scale > 6 || terrain.resolution() <= 0 || HALO > InfiniteRiverPlanner.HALO)
            throw new IllegalArgumentException("Invalid native lake window");
        return new Fill(x, z, side, scale, terrain).run(deltas);
    }

    private static final class Fill {
        private final int left, top, side, n, scale, pitch, resolution;
        private final InfiniteRiverPlanner.Terrain terrain;
        private final short[] elevation, levels;
        private final byte[] parent;
        private final int[] offsets, visited, heap = new int[VISIT_LIMIT], cells = new int[VISIT_LIMIT];
        private final List<Lake> basins = new ArrayList<>();
        private final int[] runoffQueue = new int[(2 * (RADIUS + FLOW_STEPS) + 1) * (2 * (RADIUS + FLOW_STEPS) + 1)];
        private int length, stamp;

        Fill(int x, int z, int side, int scale, InfiniteRiverPlanner.Terrain terrain) {
            this.terrain = terrain;
            this.side = side;
            this.scale = scale;
            this.resolution = terrain.resolution();
            left = x - HALO;
            top = z - HALO;
            n = side + 2 * HALO;
            pitch = side + 2 * INNER;
            elevation = new short[n*n];
            levels = new short[pitch * pitch];
            offsets = new int[]{-n - 1, -n, -n + 1, -1, 1, n - 1, n, n + 1};
            visited = new int[elevation.length];
            parent = new byte[elevation.length];
        }

        SurfaceLakes run(boolean deltas) {
            for (int j = 0, i = 0; j < n; j++) for (int k = 0; k < n; k++, i++)
                elevation[i] = (short) terrain.meters(left + k, top + j);
            int pad = HALO - SEARCH;
            for (int j = pad; j < n - pad; j++) for (int k = pad; k < n - pad; k++) {
                int center = j * n + k;
                if (elevation[center] <= 0) continue;
                boolean low = true;
                for (int d : offsets) if (less(center + d, center)) { low = false; break; }
                if (low) visit(center);
            }
            if (basins.isEmpty()) return EMPTY;
            // A lower pit may ultimately unite smaller perched pools into one lake.
            basins.removeIf(l -> {
                int x = Math.floorDiv(l.x, scale) - left - HALO;
                int z = Math.floorDiv(l.z, scale) - top - HALO;
                return x < 0 || z < 0 || x >= side || z >= side
                        || levels[(z + INNER) * pitch + x + INNER] != l.stageMeters;
            });
            byte[] fans = deltas ? tributaryFans() : null;
            // Merge submerged minima before quantization. Distinct saddles can project
            // to the same water block, but only the highest pool is visible at its pit.
            for (int k = 0; k < levels.length; k++)
                if (levels[k] > 0) levels[k] = (short) (SEA + levels[k] * scale / resolution);
            return new SurfaceLakes(left + HALO, top + HALO, side, scale, levels, fans, basins);
        }

        // Each dry pixel has a unique downstream path. Follow it backwards only
        // at true inlets, so tributaries never share contributors. The catchment
        // uses the native halo, while the projected fan fits within INNER.
        private byte[] tributaryFans() {
            byte[] fans = new byte[levels.length];
            int first = HALO - INNER;
            for (int row = 1; row < pitch - 1; row++) for (int col = 1; col < pitch - 1; col++) {
                int k = row * pitch + col, stage = levels[k];
                if (stage == 0) continue;
                int mouth = (row + first) * n + col + first;
                for (int d : offsets) {
                    int inlet = mouth + d;
                    if (elevation[inlet] < stage || receiver(inlet) != mouth) continue;
                    int head = 0, tail = 1;
                    runoffQueue[0] = inlet;
                    double supply = 0;
                    for (int step = 0; step < 12 && head < tail; step++) {
                        int end = tail;
                        while (head < end) {
                            int i = runoffQueue[head++];
                            supply += Math.max(0, moisture(i) - .43);
                            for (int offset : offsets) {
                                int j = i + offset;
                                if (elevation[j] >= elevation[i] && receiver(j) == i) runoffQueue[tail++] = j;
                            }
                        }
                    }
                    if (supply < 12 || head < 14) continue;
                    int dx = mouth % n - inlet % n, dz = mouth / n - inlet / n;
                    int length = 3 + Math.min(4, (int) Math.sqrt(supply / 5));
                    double inv = dx * dz == 0 ? 1 : .70710678118;
                    for (int v = -length; v <= length; v++) for (int u = -length; u <= length; u++) {
                        double down = (dx * u + dz * v) * inv;
                        double across = Math.abs(dx * v - dz * u) * inv;
                        if (down < 0 || down >= length || across > .65 + down * .55) continue;
                        int x = col + u, z = row + v;
                        if (x < 0 || x >= pitch || z < 0 || z >= pitch || levels[z * pitch + x] != stage) continue;
                        int pos = z * pitch + x;
                        int amount = (int) (100 - 78 * down / length - 18 * across / (.65 + down * .55));
                        fans[pos] = (byte) Math.max(fans[pos], amount);
                    }
                }
            }
            return fans;
        }

        private int x(int i) { return left + i % n; }
        private int z(int i) { return top + i / n; }
        private boolean less(int a, int b) {
            // Row-major ties keep the same ordering at negative coordinates and in every crop.
            return elevation[a] < elevation[b] || elevation[a] == elevation[b] && a < b;
        }

        private void push(int i) {
            int k = length++;
            while (k != 0) {
                int p = (k - 1) >>> 1;
                if (!less(i, heap[p])) break;
                heap[k] = heap[p];
                k = p;
            }
            heap[k] = i;
        }

        private int pop() {
            int result = heap[0], last = heap[--length], k = 0;
            for (int j; (j = k * 2 + 1) < length; k = j) {
                if (j + 1 < length && less(heap[j + 1], heap[j])) j++;
                if (!less(heap[j], last)) break;
                heap[k] = heap[j];
            }
            heap[k] = last;
            return result;
        }

        /** Flood by least saddle height. At a spill only the connected cells strictly
         * below the saddle reached before crossing it belong to this depression. */
        private void visit(int low) {
            int sill = elevation[low], area = 0, count = 0;
            length = 0;
            visited[low] = ++stamp;
            push(low);
            while (length > 0) {
                int i = pop();
                if (elevation[i] > sill) {
                    sill = elevation[i];
                    area = count;
                }
                if (less(i, low) || Math.abs(i % n - low % n) >= RADIUS || Math.abs(i / n - low / n) >= RADIUS) {
                    // A slope still rising at the search boundary is not a spill.
                    // The downstream side of the saddle must be demonstrably lower.
                    if (elevation[i] < sill && area >= MIN_AREA && sill - elevation[low] >= MIN_HEAD_M
                            && (long) sill * scale >= resolution) {
                        // Of all equal-height shore pixels use the saddle on the actual escape path.
                        int out = i;
                        for (int p = i; p != low; p += offsets[parent[p]])
                            if (elevation[p] == sill) out = p;
                        balance(low, out, sill, area);
                    }
                    return;
                }
                if (count == VISIT_LIMIT || length + 8 > VISIT_LIMIT) return;
                cells[count++] = i;
                for (int d = 0; d < offsets.length; d++) {
                    int next = i + offsets[d];
                    if (visited[next] == stamp) continue;
                    visited[next] = stamp;
                    parent[next] = (byte) (7 - d);
                    push(next);
                }
            }
        }

        // Recover the dimensionless precipitation / evaporative-demand ratio from
        // the fine river input. Never read mutable post-generation water blocks.
        private double moisture(int i) {
            return Math.clamp((terrain.runoff(x(i), z(i)) - .6) * 2.5, 0., 2.);
        }

        private int receiver(int i) {
            int best = i;
            double grade = 0;
            for (int d : offsets) {
                int j = i + d;
                double g = (elevation[i] - elevation[j]) * (d == 1 || d == -1 || d == n || d == -n ? 1 : .7071067811865476);
                if (g > grade || g == grade && less(j, best)) { grade = g; best = j; }
            }
            return best;
        }

        /** Trace tributaries backwards from every wet cell. Each cell contributes
         * once. Direct rain replaces catchment runoff over water. Underfilled lakes
         * retain the last fractional stage as shoreline infiltration. */
        private record Budget(double runoff, double rain, double evaporated, double seepage,
                              int catchment, long volume) {
            double remainder() { return rain + runoff - evaporated - seepage; }
        }

        private Budget supply(int area, int stage) {
            int marker = ++stamp;
            double rain = 0, runoff = 0;
            long volume = 0;
            for (int k = 0; k < area; k++) {
                int i = cells[k];
                visited[i] = marker;
                runoffQueue[k] = i;
                rain += moisture(i);
                volume += stage - elevation[i];
            }
            int tail = area, first = 0;
            for (int step = 0; step < FLOW_STEPS && first < tail; step++) {
                int end = tail;
                while (first < end) {
                    int i = runoffQueue[first++];
                    for (int d : offsets) {
                        int j = i + d;
                        if (visited[j] == marker || receiver(j) != i) continue;
                        visited[j] = marker;
                        runoffQueue[tail++] = j;
                        runoff += .5 * Math.max(0, moisture(j) - .43);
                    }
                }
            }
            return new Budget(runoff, rain, 1.08 * area, .09 * area, tail, volume);
        }

        private int connected(int low, int stage) {
            int marker = ++stamp, tail = 1;
            cells[0] = low;
            visited[low] = marker;
            for (int head = 0; head < tail; head++) for (int d : offsets) {
                int j = cells[head] + d;
                if (visited[j] != marker && elevation[j] < stage) {
                    visited[j] = marker;
                    cells[tail++] = j;
                }
            }
            return tail;
        }

        private void balance(int low, int out, int sill, int area) {
            int stage = sill;
            Budget budget = supply(area, stage);
            if (budget.remainder() < 0) {
                int lo = Math.max(elevation[low] + MIN_HEAD_M, (resolution + scale - 1) / scale), hi = sill - 1;
                stage = 0;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    int count = connected(low, mid);
                    if (count < MIN_AREA) { lo = mid + 1; continue; }
                    var test = supply(count, mid);
                    if (test.remainder() < 0) hi = mid - 1;
                    else { stage = mid; budget = test; lo = mid + 1; }
                }
                if (stage == 0) return;
                area = connected(low, stage);
            }
            if (budget.volume < 2L * area) return;
            int surface = SEA + stage * scale / resolution;
            // Discard sub-block ponds. Carving a flat one-block pit for each of
            // these would turn small variations in the model into artificial pools.
            if (surface <= SEA + elevation[low] * scale / resolution) return;
            int localOrigin = HALO - INNER;
            boolean inside = false;
            for (int k = 0; k < area; k++) {
                int col = cells[k] % n - localOrigin, row = cells[k] / n - localOrigin;
                if (col >= 0 && row >= 0 && col < pitch && row < pitch) {
                    int pos = row * pitch + col;
                    levels[pos] = (short) Math.max(stage, levels[pos]);
                    inside = true;
                }
            }
            if (!inside) return;
            double overflow = stage == sill ? budget.remainder() : 0;
            double groundwater = budget.seepage + (stage < sill ? budget.remainder() : 0);
            basins.add(new Lake(x(low) * scale + scale / 2, z(low) * scale + scale / 2, surface, area,
                    x(out) * scale + scale / 2, z(out) * scale + scale / 2, stage, sill,
                    budget.catchment, (double) budget.volume * resolution * resolution, budget.runoff,
                    budget.rain, budget.evaporated, groundwater, overflow));
        }
    }
}
