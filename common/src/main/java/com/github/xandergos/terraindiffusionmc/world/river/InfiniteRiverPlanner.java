package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.PathPoint;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Segment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * A view of the same drainage graph at every coordinate. No edge of a view is
 * a water outlet. Only terrain within a fixed distance may influence an edge.
 */
public final class InfiniteRiverPlanner {
    public static final int HALO = 1024;
    private static final int SEA = 62;
    private static final int PRECISION = 64;

    public interface Terrain {
        int meters(int x, int z);
        double runoff(int x, int z);
        default int resolution() { return 30; }
    }

    /** Origin, side, spacing and Terrain queries are native pixels. Output is in world blocks. */
    public static SurfaceRiverPlan build(int originX, int originZ, int size, int spacing, int scale, Terrain terrain) {
        return build(originX, originZ, size, spacing, scale, terrain, true);
    }

    /** V3 saves retain their original widths. V4 shares their routing and water levels. */
    public static SurfaceRiverPlan build(int originX, int originZ, int size, int spacing, int scale, Terrain terrain,
                                          boolean improved) {
        return build(originX, originZ, size, spacing, scale, terrain, improved ? 4 : 3, 0);
    }

    /** Set a saved infinite-world version and the seed used to shape each shore. */
    public static SurfaceRiverPlan build(int originX, int originZ, int size, int spacing, int scale, Terrain terrain,
                                          int version, long seed) {
        if (scale < 1 || scale > 6 || spacing != 16 && spacing != 32 && spacing != 64
                || size <= 0 || size > 8192 || size % spacing != 0
                || originX % spacing != 0 || originZ % spacing != 0 || terrain.resolution() <= 0
                || version < SurfaceRiverTiles.FIRST_INFINITE || version > SurfaceRiverTiles.CONNECTED)
            throw new IllegalArgumentException("Expected a grid-aligned native region and scale 1..6");
        return new InfiniteRiverPlanner(originX, originZ, size, spacing, scale, terrain, version, seed).build();
    }

    private final Terrain terrain;
    private final boolean improved, naturalBed, gentleShore, shapedChannel, refinedChannel, variedBanks, bendBars, inlandEnds;
    private final long seed;
    private final int ox, oz, size, step, scale, res, n, margin, flood, flats, horizon;
    private final int[] height, level, down, main, age, contributors, dx, dz, neighbours;
    private final double[] flow, width, openWidth;
    private final int[] dominant;

    private InfiniteRiverPlanner(int x, int z, int size, int step, int scale, Terrain terrain, int version, long seed) {
        this.terrain = terrain;
        this.improved = version >= 4;
        this.naturalBed = version >= 5;
        this.gentleShore = version >= 6;
        this.shapedChannel = version >= 7;
        this.refinedChannel = version >= 8;
        this.variedBanks = version >= 9;
        this.bendBars = version >= SurfaceRiverTiles.DELTAS;
        this.inlandEnds = version >= SurfaceRiverTiles.CONNECTED;
        this.seed = seed;
        this.ox = x - HALO;
        this.oz = z - HALO;
        this.size = size;
        this.step = step;
        this.scale = scale;
        this.res = terrain.resolution() * PRECISION;
        this.n = (size + 2 * HALO) / step;
        // Budget in cells. Include banks, two control nodes and the incoming edge
        // that sets their tangents. No flow accumulation may reach the array border.
        margin = step == 16 ? 4 : 3;
        flood = step == 64 ? 4 : 384 / step;
        flats = 1;
        horizon = HALO / step - margin - 3 - flood - flats - 1;
        height = new int[n * n];
        level = new int[n * n];
        down = new int[n * n];
        main = new int[n * n];
        age = new int[n * n];
        contributors = new int[n * n];
        flow = new double[n * n];
        width = new double[n * n];
        openWidth = improved ? new double[n * n] : null;
        dominant = improved ? new int[n * n] : main;
        dx = new int[n * n];
        dz = new int[n * n];
        neighbours = new int[]{-n-1, -n, -n+1, -1, 1, n-1, n, n+1};
        Arrays.fill(down, -1);
        Arrays.fill(main, -1);
        Arrays.fill(height, Integer.MIN_VALUE);
    }

    private int x(int i) { return ox + (i % n) * step; }
    private int z(int i) { return oz + (i / n) * step; }

    // Local IDs fit the existing Segment API. Coordinates, not IDs, identify distant rivers.
    private int id(int i) { return ((z(i) / step) << 16) | ((x(i) / step) & 65535); }

    private SurfaceRiverPlan build() {
        drainage();
        accumulate();
        shape();
        return render();
    }

    private int elevation(int i) {
        if (height[i] == Integer.MIN_VALUE) height[i] = terrain.meters(x(i), z(i)) * PRECISION;
        return height[i];
    }

    // A fraction of a metre breaks ties across shallow filled basins. The same spill
    // saddle is a little higher from farther away, pointing the flat towards its outlet.
    private int cost(int i, int j) {
        return elevation(j) + Math.max(Math.abs(i % n - j % n), Math.abs(i / n - j / n));
    }

    /** Minimum spill level to the perimeter of a small square. A priority flood centred
     * on each pixel, not on the requested region. Deep basins remain local sinks. */
    private int spill(int i, int[] visited, int[] queue, int radius) {
        int start = elevation(i);
        if (start < 0) return start;
        int count = 1, top = start;
        queue[0] = i;
        visited[i] = i + 1;
        while (true) {
            int best = 0;
            for (int j = 1; j < count; j++) if (cost(i, queue[j]) < cost(i, queue[best])) best = j;
            int cell = queue[best];
            queue[best] = queue[--count];
            top = Math.max(top, cost(i, cell));
            if (top > start + res * 3) return start;
            if (height[cell] < start - res * 4) return top;
            if (Math.abs(cell % n - i % n) == radius || Math.abs(cell / n - i / n) == radius) return top;
            for (int d : neighbours) {
                int j = cell + d;
                if (visited[j] == i + 1) continue;
                visited[j] = i + 1;
                queue[count++] = j;
            }
        }
    }

    /** A narrow valley can pass between grid samples. Recheck only enclosed lows.
     * A moved node sees the same candidates from either side of a tile seam.
     * The low can be at most reach - 1 cells away. Require its enclosing
     * rim within two grid steps, leaving broad basins alone. */
    private void recoverValleys(int[] visited, int[] queue) {
        int reach = Math.min(4, flood / 2), pad = flood - reach + 1;
        int[] floor = new int[reach + 1], offset = new int[reach];
        Arrays.fill(visited, 0);
        for (int z = pad; z < n - pad; z++) for (int x = pad; x < n - pad; x++) {
            int i = z * n + x;
            if (elevation(i) <= 3 * res) continue;
            boolean low = true;
            for (int d : neighbours) if (elevation(i + d) <= height[i]) { low = false; break; }
            if (!low) continue;
            floor[0] = height[i];
            boolean enclosed = false;
            for (int d : neighbours) {
                // Skip transects wholly outside the drainage grid. Independent
                // candidates compete by grade in the ordinary downhill pass.
                int last = i + (reach - 1) * d;
                if (x < flood && last % n < flood || x >= n - flood && last % n >= n - flood
                        || z < flood && last / n < flood || z >= n - flood && last / n >= n - flood) continue;
                int steps = valley(i, d, floor, offset);
                if (steps == 0) continue;
                if (!enclosed && spill(i, visited, queue, 2) != height[i]) break;
                enclosed = true;
                // The receiver can fill by at most three native blocks.
                // Leave a downhill grade even at its highest spill level.
                int grade = floor[steps] + 3 * res;
                int sx = i / n - (i + d) / n, sz = (i + d) % n - i % n;
                for (int m = steps - 1; m > 0; m--) {
                    grade = Math.max(floor[m], grade + 1);
                    int node = i + m * d;
                    if (grade >= level[node]) continue;
                    level[node] = grade;
                    dx[node] = sx * offset[m];
                    dz[node] = sz * offset[m];
                }
            }
        }
    }

    /** Follow descending cross-section minima to an existing lower grid cell.
     * Do not move the low itself, raise upstream water or cut through a ridge. */
    private int valley(int i, int d, int[] floor, int[] offset) {
        int sx = i / n - (i + d) / n, sz = (i + d) % n - i % n;
        for (int k = 1; k < offset.length; k++) {
            int j = i + k * d;
            if (elevation(j) <= height[i]) break;
            floor[k] = height[j];
            offset[k] = 0;
            for (int t = -3; t <= 3; t++) {
                if (t == 0) continue;
                int shift = t * step / 8;
                int h = terrain.meters(x(j) + sx * shift, z(j) + sz * shift) * PRECISION;
                if (h < floor[k]) {
                    floor[k] = h;
                    offset[k] = shift;
                }
            }
            if (floor[k] >= floor[k - 1] || floor[k] < 0 || floor[k - 1] - floor[k] > step * res / 2) break;
            int ax = x(j) + sx * offset[k], az = z(j) + sz * offset[k];
            if (!passable(x(j - d) + sx * offset[k - 1], z(j - d) + sz * offset[k - 1],
                    floor[k - 1], ax, az, floor[k])) break;
            for (int e : neighbours) {
                int out = j + e;
                if (sz * (out % n - j % n) - sx * (out / n - j / n) <= 0) continue;
                int h = elevation(out);
                if (h < 0 || h >= floor[k] || h + 3 * res + k >= height[i]
                        || floor[k] - h > step * res / 2 || !passable(ax, az, floor[k], x(out), z(out), h)) continue;
                floor[k + 1] = h;
                return k + 1;
            }
        }
        return 0;
    }

    private boolean passable(int x1, int z1, int h1, int x2, int z2, int h2) {
        int steps = Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1));
        for (int k = 1; k < steps; k++) {
            int x = x1 + Math.round((x2 - x1) * k / (float) steps);
            int z = z1 + Math.round((z2 - z1) * k / (float) steps);
            int relief = terrain.meters(x, z) * PRECISION - (h1 + (h2 - h1) * k / steps);
            if (relief < -3 * res || relief > 4 * res) return false;
        }
        return true;
    }

    private void drainage() {
        int[] visited = new int[height.length], queue = new int[(2 * flood + 1) * (2 * flood + 1)];
        for (int z = flood; z < n - flood; z++) for (int x = flood; x < n - flood; x++) {
            int i = z * n + x;
            level[i] = spill(i, visited, queue, flood);
        }
        if (refinedChannel) recoverValleys(visited, queue);
        // A flat can only drain to a pixel that already had an outlet on the prior
        // pass. Each edge decreases either elevation or pass number, never a cycle.
        int[] previous = new int[down.length];
        for (int pass = 0; pass <= flats; pass++) {
            int pad = flood + pass + 1;
            if (pass > 0) System.arraycopy(down, 0, previous, 0, down.length);
            for (int z = pad; z < n - pad; z++) for (int x = pad; x < n - pad; x++) {
                int i = z * n + x;
                if (height[i] < 0 || down[i] >= 0) continue;
                double best = 0;
                for (int d : neighbours) {
                    int j = i + d;
                    int fall = level[i] - level[j];
                    if (pass == 0 ? fall <= 0 : fall != 0 || previous[j] < 0) continue;
                    boolean diagonal = Math.abs(d) != 1 && Math.abs(d) != n;
                    if (diagonal && Math.min(height[z * n + j % n], height[j / n * n + x]) > level[i] + 10 * res)
                        continue;
                    double grade = (pass == 0 ? fall : 1) * (diagonal ? .7071067811865476 : 1.);
                    if (grade <= best) continue;
                    if (level[i] - Math.max(0, level[j]) > step * res / 2) continue;
                    best = grade;
                    down[i] = j;
                }
            }
        }
    }

    private void accumulate() {
        // Accumulate in absolute row-major order. A capped age is a lower bound on
        // upstream reach, so losing distant rainfall can narrow a river but not stop it.
        int pad = flood + flats + 1;
        for (int z = pad; z < n - pad; z++) for (int x = pad; x < n - pad; x++) {
            int i = z * n + x;
            if (height[i] < 0) continue;
            double rain = terrain.runoff(x(i), z(i));
            if (!Double.isFinite(rain) || rain < 0) throw new IllegalArgumentException("Invalid river runoff");
            for (int k = 0; k <= horizon && i >= 0; k++, i = down[i]) {
                flow[i] += rain;
                contributors[i]++;
                age[i] = Math.max(age[i], k);
            }
        }
        for (int i = 0; i < down.length; i++) {
            int j = down[i];
            if (j < 0) continue;
            int prev = main[j];
            if (prev < 0 || age[i] > age[prev] || age[i] == age[prev] && flow[i] > flow[prev]) main[j] = i;
        }
    }

    private int startAge() { return Math.max(1, horizon / 2); }

    private boolean fed(int i) {
        if (age[i] < startAge() || down[i] < 0) return false;
        // A perfectly uniform inclined plane produces one parallel D8 line per
        // pixel. A long line without any converging runoff is not a river valley.
        if (contributors[i] == age[i] + 1) return false;
        return age[i] == horizon || flow[i] * step * step >= 42000;
    }

    private boolean channel(int i) {
        if (!fed(i)) return false;
        // Require four consecutive fed links in either direction combined. Include
        // the downstream end of a qualifying reach, not just its first links.
        int j = i;
        int count = 1;
        while (count < 4 && fed(down[j])) {
            j = down[j];
            count++;
        }
        return hasUpstream(i, 4 - count);
    }

    private boolean hasUpstream(int i, int remaining) {
        if (remaining == 0) return true;
        for (int d : neighbours) {
            int j = i + d;
            if (down[j] == i && fed(j) && hasUpstream(j, remaining - 1)) return true;
        }
        return false;
    }

    private double target(int i) {
        if (i < 0 || age[i] < startAge()) return 2;
        int j = down[i];
        double grade = j < 0 ? 0 : (level[i] - Math.max(0, level[j])) / (double) (step * res);
        double area = flow[i] * step * step;
        double extra = Math.max(0, Math.sqrt(area / 1800.) - 4.8) / Math.sqrt(1 + 8 * grade);
        return 2 + Math.min(10., extra);
    }

    // The local catchment forgets its oldest donors at every step. A mature channel
    // still carries runoff from beyond that radius. Estimate a lower bound from its
    // reach, climate and elevation, without passing state from one tile to the next.
    private double openTarget(int i) {
        if (age[i] < startAge() || (down[i] >= 0 && !fed(i))) return 2;
        double maturity = (age[i] - startAge()) / (double) (horizon - startAge());
        double climate = flow[i] / contributors[i];
        double altitude = Math.max(0, level[i]) / (32. * res);
        double area = flow[i] * step * step;
        // Express runoff as equivalent native pixel area. Long lowland reaches
        // have more carryover, but a poorly supplied side channel stays small.
        double base = 59000 * (1 + 1 / (1 + altitude * altitude)) * (.55 + .45 * climate);
        double floor = base * maturity * maturity * Math.min(1., .25 + .75 * area / 57000.);
        // A smooth maximum preserves smaller variations near the base flow.
        double effective = Math.sqrt(Math.hypot(floor * floor, area * area));
        double growth = 3.25 * Math.log1p(Math.max(0, effective - 42000) / 62500);
        return 2 + Math.min(10, (.30 + .70 * maturity) * growth);
    }

    private double constriction(int i) {
        int j = down[i];
        if (j < 0) return 1;
        int vx = j % n - i % n, vz = j / n - i / n;
        int side = vx * n - vz;
        double span = step * (double) res * Math.hypot(vx, vz);
        double grade = (level[i] - Math.max(0, level[j])) / span;
        double walls = Math.max(0, Math.min(height[i - side], height[i + side]) - level[i]) / span;
        return 1 / Math.sqrt(1 + 6 * grade + Math.min(.8, 3 * walls));
    }

    private void widths() {
        double[] unrestricted = new double[width.length], shaped = new double[width.length];
        // The longest upstream drainage path may still be dry. Only actual
        // feeders supply a width at confluences. Keep the original path tangents.
        Arrays.fill(dominant, -1);
        for (int i = 0; i < width.length; i++) {
            unrestricted[i] = openTarget(i);
            shaped[i] = 2 + (unrestricted[i] - 2) * constriction(i);
            if (!fed(i)) continue;
            int j = down[i], prev = dominant[j];
            if (prev < 0 || age[i] > age[prev] || age[i] == age[prev] && flow[i] > flow[prev]) dominant[j] = i;
        }
        // Two neighbours on either side, plus the shared endpoint, fit exactly
        // inside the three-cell dependency budget even for another incoming arm.
        for (int i = 0; i < width.length; i++) {
            int a = dominant[i], b = down[i];
            int before = a < 0 ? -1 : dominant[a], after = b < 0 ? -1 : down[b];
            width[i] = blend(shaped, before, a, i, b, after);
            openWidth[i] = blend(unrestricted, before, a, i, b, after);
        }
    }

    private static double blend(double[] values, int before, int a, int i, int b, int after) {
        if (a < 0) return 2 + .06 * (values[i] - 2);
        double past = before < 0 ? 2 : values[before];
        double next = b < 0 ? values[i] : values[b];
        double future = after < 0 ? next : values[after];
        double average = .22 * past + .27 * values[a] + .25 * values[i] + .18 * next + .08 * future;
        return before < 0 ? 2 + .64 * (average - 2) : average;
    }

    private void shape() {
        if (improved) widths();
        for (int i = 0; i < down.length; i++) {
            int a = main[i], b = down[i];
            if (!improved) {
                int prev = a < 0 ? -1 : main[a], older = prev < 0 ? -1 : main[prev];
                width[i] = .2 * target(i) + .3 * target(a) + .3 * target(prev) + .2 * target(older);
            }
            if (a < 0 || b < 0) continue;
            // The entry and the surveyed valley floors already have fitted positions.
            if (refinedChannel && (level[i] < height[i] || level[b] < height[b])) continue;
            int pad = HALO / step - margin - 2;
            if (i % n < pad || i / n < pad || i % n >= n - pad || i / n >= n - pad) continue;
            double vx = x(b) - x(a), vz = z(b) - z(a), distance = Math.hypot(vx, vz);
            if (distance == 0) continue;
            double slope = (level[a] - Math.max(0, level[b])) / (distance * res);
            double wave = .65 * Math.sin(x(i) * .018 + z(i) * .023)
                    + .35 * Math.sin(x(i) * .032 - z(i) * .015 + 1.4);
            double lateral = step * .18 * wave / ((1 + 16 * slope) * distance);
            double sx = .16 * (x(a) + x(b) - 2. * x(i)) - vz * lateral;
            double sz = .16 * (z(a) + z(b) - 2. * z(i)) + vx * lateral;
            double limit = Math.min(1., step * .25 / Math.max(1, Math.hypot(sx, sz)));
            dx[i] = (int) Math.round(sx * limit);
            dz[i] = (int) Math.round(sz * limit);
            while (dx[i] != 0 || dz[i] != 0) {
                int relief = terrain.meters(x(i) + dx[i], z(i) + dz[i]) * PRECISION - level[i];
                if (relief >= -3 * res && relief <= 7 * res) break;
                dx[i] /= 2;
                dz[i] /= 2;
            }
        }
    }

    private int water(int i) {
        return SEA + Math.max(0, level[i] * scale / res - 2 * scale - 1);
    }

    private Segment edge(int i) {
        if (i < 0 || down[i] < 0) return null;
        int j = down[i];
        double w = width[endWidthNode(i)];
        return new Segment(id(i), id(j), x(i) + dx[i], z(i) + dz[i], x(j) + dx[j], z(j) + dz[j],
                water(i), water(j), width[i], w);
    }

    private int endWidthNode(int i) {
        int j = down[i];
        if (dominant[j] == i) return j;
        // Two established rivers share their junction. A short tributary keeps
        // its own cross-section until it overlaps the receiving channel.
        return improved && main[i] >= 0 && age[main[i]] == horizon && Math.abs(width[i] - width[j]) <= .70 ? j : i;
    }

    private double projectWidth(double nativeWidth) {
        return 2 + (nativeWidth - 2) * Math.sqrt(scale);
    }

    private int mouth(int i) {
        if (height[i] < 0) return i;
        int j = i;
        for (int links = 1; links <= 2; links++) {
            int next = down[j];
            if (next < 0 || dominant[next] != j) break;
            j = next;
            if (height[j] < 0) return j;
        }
        return -1;
    }

    /** Widen low approaches to terrain below sea level along the main channel. */
    private double mouthBonus(int i, int terminal) {
        if (terminal < 0) return 0;
        if (terminal == i) return 2.25;
        int links = down[i] == terminal ? 1 : 2;
        double lowland = 1 - SurfaceRiverMorphology.smooth(0, 2, (water(i) - SEA) / (double) scale);
        return 2.25 * (1 - SurfaceRiverMorphology.smooth(0, 3, links)) * lowland;
    }

    private double mouthShoulder(int terminal, double bonus) {
        if (terminal < 0 || bonus <= 0) return 0;
        int upstream = dominant[terminal];
        if (upstream < 0) return 0;
        double dx = x(terminal) - x(upstream), dz = z(terminal) - z(upstream);
        double span = Math.hypot(dx, dz);
        int rx = (int) Math.round(-10 * dz / span), rz = (int) Math.round(10 * dx / span);
        int cx = (x(terminal) + x(upstream)) / 2, cz = (z(terminal) + z(upstream)) / 2;
        int right = terrain.meters(cx + rx, cz + rz);
        int left = terrain.meters(cx - rx, cz - rz);
        int side = right == left ? ((seed ^ id(terminal)) & 1) == 0 ? 1 : -1 : Integer.signum(left - right);
        double width = shapedChannel ? SurfaceRiverChannel.MOUTH_WIDTH : SurfaceRiverShore.MAX_MOUTH_EXTRA;
        return side * width * (bonus / 2.25) * Math.sqrt(scale);
    }

    /** Check between grid nodes, too. Bow a reach towards a pass if its first curve
     * would cross a ridge or bridge a ravine. The endpoints and tangents stay fixed. */
    private List<PathPoint> followValley(List<PathPoint> path, int i) {
        int j = down[i];
        double vx = x(j) - x(i), vz = z(j) - z(i), span = Math.hypot(vx, vz);
        double best = Double.POSITIVE_INFINITY, shift = 0;
        for (int trial = 0; trial <= step / 2; trial++) {
            double d = ((trial + 1) / 2) * (trial % 2 == 0 ? 1. : -1.);
            double score = d * d * .002;
            for (int k = 1; k + 1 < path.size() && score < best; k++) {
                PathPoint p = path.get(k);
                double t = k / (path.size() - 1.);
                double offset = d * Math.pow(4 * t * (1 - t), 2) / span;
                int gx = (int) Math.round(p.x() - vz * offset), gz = (int) Math.round(p.z() + vx * offset);
                double relief = (terrain.meters(gx, gz) * PRECISION - (level[i] * (1 - t) + level[j] * t)) / res;
                double excess = Math.max(0, Math.max(-4.3 - relief, relief - 10));
                score += excess * excess;
            }
            if (score < best) { best = score; shift = d; }
            if (best == 0) return path;
        }
        if (shift == 0) return path;
        var result = new ArrayList<PathPoint>(path.size());
        for (int k = 0; k < path.size(); k++) {
            PathPoint p = path.get(k);
            double t = k / (path.size() - 1.);
            double offset = shift * Math.pow(4 * t * (1 - t), 2) / span;
            result.add(new PathPoint(p.x() - vz * offset, p.z() + vx * offset, p.water(), p.width()));
        }
        return result;
    }

    private SurfaceRiverPlan render() {
        int a = HALO / step - margin;
        List<Segment> segments = new ArrayList<>();
        var paths = new HashMap<Segment, List<PathPoint>>();
        var hydraulics = new HashMap<Segment, SurfaceRiverPlan.ReachHydraulics>();
        double[] grid = new double[down.length], curve = new double[down.length];
        List<Integer> nodes = new ArrayList<>();
        for (int z = a; z < n - a; z++) for (int x = a; x < n - a; x++) {
            int i = z * n + x;
            if (channel(i)) nodes.add(i);
        }
        // At shared endpoints the first equally near segment supplies the current.
        // Prefer the outgoing channel over any of its tributaries in every view.
        nodes.sort(java.util.Comparator.<Integer>comparingInt(i -> level[i])
                .thenComparingInt(i -> level[i] == level[down[i]] ? 1 : 0));
        for (int i : nodes) {
            var s = edge(i);
            var points = followValley(RiverGeometry.surfacePath(s, edge(main[i]), edge(down[i]), step), i);
            var projected = new ArrayList<PathPoint>(points.size());
            PathPoint previous = null;
            int end = endWidthNode(i);
            int startTerminal = naturalBed ? mouth(i) : -1;
            int endTerminal = naturalBed ? mouth(end) : -1;
            double mouthStart = mouthBonus(i, startTerminal);
            double mouthEnd = mouthBonus(end, endTerminal);
            for (int k = 0; k < points.size(); k++) {
                var p = points.get(k);
                if (previous != null) curve[i] += Math.hypot(p.x() - previous.x(), p.z() - previous.z()) * scale;
                double extra = mouthStart + k / (points.size() - 1.) * (mouthEnd - mouthStart);
                projected.add(new PathPoint(p.x() * scale, p.z() * scale, p.water(), projectWidth(p.width() + extra)));
                previous = p;
            }
            var world = new Segment(s.source(), s.target(), s.x1() * scale, s.z1() * scale,
                    s.x2() * scale, s.z2() * scale, s.water1(), s.water2(),
                    projectWidth(s.width1() + mouthStart), projectWidth(s.width2() + mouthEnd));
            segments.add(world);
            if (improved) {
                double extra1 = gentleShore ? mouthShoulder(startTerminal, mouthStart) : 0;
                double extra2 = gentleShore ? mouthShoulder(endTerminal, mouthEnd) : 0;
                int approach = endTerminal < 0 ? -1 : dominant[endTerminal];
                SurfaceRiverMouth mouth = refinedChannel && approach >= 0 && extra2 != 0
                        ? SurfaceRiverMouth.locate(terrain, x(endTerminal), z(endTerminal),
                                x(approach), z(approach), scale, extra2, variedBanks
                                        ? projectWidth(width[endTerminal] + mouthBonus(endTerminal, endTerminal)) : 0)
                        : null;
                // Check the actual drainage node, never the end of this cropped segment list.
                // A tributary entering a fed reach and an ocean outlet both keep their flow.
                int next = down[i];
                boolean inlandEnd = inlandEnds && height[next] >= 0 && !fed(next);
                hydraulics.put(world, new SurfaceRiverPlan.ReachHydraulics(
                        projectWidth(openWidth[i] + mouthStart), projectWidth(openWidth[end] + mouthEnd), extra1, extra2,
                        mouth, inlandEnd));
            }
            paths.put(world, List.copyOf(projected));
            grid[i] = Math.hypot(x(i) - x(down[i]), z(i) - z(down[i])) * scale;
        }
        // Only the portion inside this view (plus its bank protection margin) is known.
        double longest = 0, longestCurve = 0;
        int[] incoming = new int[down.length];
        for (int i : nodes) incoming[down[i]]++;
        var queue = new java.util.ArrayDeque<Integer>();
        for (int i : nodes) if (incoming[i] == 0) queue.add(i);
        double[] g = new double[down.length], c = new double[down.length];
        while (!queue.isEmpty()) {
            int i = queue.remove(), j = down[i];
            g[j] = Math.max(g[j], g[i] + grid[i]);
            c[j] = Math.max(c[j], c[i] + curve[i]);
            longest = Math.max(longest, g[j]);
            longestCurve = Math.max(longestCurve, c[j]);
            if (--incoming[j] == 0 && grid[j] > 0) queue.add(j);
        }
        return SurfaceRiverPlan.region((ox + HALO) * scale, (oz + HALO) * scale, size * scale,
                scale, segments, paths, longest, longestCurve, hydraulics, naturalBed, gentleShore, shapedChannel,
                refinedChannel, variedBanks, bendBars, seed);
    }
}
