package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Column;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.PathPoint;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Segment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Immutable, finite surface drainage. Planning never reads a chunk or calls the terrain provider. */
public final class SurfaceRiverPlan {
    private static final int SEA = 62;
    private static final int DRY = Integer.MIN_VALUE;
    private static final int MAX_CUT = 16;
    private static final int MAX_FILL = 4;
    private static final int MARGIN = 48;
    private static final double SOURCE = 2.0, MAX_WIDTH = 18.0;
    private final List<Segment> segments;
    record ReachHydraulics(double openHalfWidth1, double openHalfWidth2, double mouthSide1, double mouthSide2,
                           SurfaceRiverMouth mouth, boolean inlandEnd) {
        ReachHydraulics(double openHalfWidth1, double openHalfWidth2, double mouthSide1, double mouthSide2,
                        SurfaceRiverMouth mouth) {
            this(openHalfWidth1, openHalfWidth2, mouthSide1, mouthSide2, mouth, false);
        }

        ReachHydraulics(double openHalfWidth1, double openHalfWidth2, double mouthSide1, double mouthSide2) {
            this(openHalfWidth1, openHalfWidth2, mouthSide1, mouthSide2, null);
        }

        ReachHydraulics(double openHalfWidth1, double openHalfWidth2) {
            this(openHalfWidth1, openHalfWidth2, 0, 0);
        }

        ReachHydraulics {
            if (!Double.isFinite(openHalfWidth1) || !Double.isFinite(openHalfWidth2)
                    || openHalfWidth1 <= 0 || openHalfWidth2 <= 0)
                throw new IllegalArgumentException("Invalid unconfined river width");
        }
    }
    private record Direction(double x, double z) {}
    private record Reach(List<PathPoint> path, int from, int through, ReachHydraulics hydraulics, Direction outlet,
                         SurfaceRiverChannel.Junction upperJoin, SurfaceRiverChannel.Junction lowerJoin,
                         double incomingGrade) {
        Reach(List<PathPoint> path, int from, int through) {
            this(path, from, through, null, null, null, null, 0);
        }
    }
    private final Map<Long, List<Reach>> chunks;
    private final Map<Segment, List<PathPoint>> paths;
    private final double longest, centerline;
    private final int originX, originZ, size, scale;
    private final boolean naturalBed, gentleShore, shapedChannel, refinedChannel, variedBanks, bendBars;
    private final long seed;

    /** Right is positive for both offset and bend. A positive product marks the inside bar. */
    public record Sample(Column column, double downstreamX, double downstreamZ, double slope,
                         double normalizedOffset, double bend, int scale, double confinement,
                         double riffle, boolean rockLedge, SurfaceRiverShore.Bank shore, double deposition,
                         boolean rapids, SurfaceRiverMouth mouth, float oceanMix, boolean variedBanks, float inlandMix) {
        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale, double confinement,
                      double riffle, boolean rockLedge, SurfaceRiverShore.Bank shore, double deposition,
                      boolean rapids, SurfaceRiverMouth mouth, float oceanMix, boolean variedBanks) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, confinement,
                    riffle, rockLedge, shore, deposition, rapids, mouth, oceanMix, variedBanks, 0);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale, double confinement,
                      double riffle, boolean rockLedge, SurfaceRiverShore.Bank shore, double deposition,
                      boolean rapids, SurfaceRiverMouth mouth, float oceanMix) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, confinement,
                    riffle, rockLedge, shore, deposition, rapids, mouth, oceanMix, false);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale, double confinement,
                      double riffle, boolean rockLedge, SurfaceRiverShore.Bank shore, double deposition) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, confinement,
                    riffle, rockLedge, shore, deposition, false, null, 0);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale, double confinement,
                      double riffle, boolean rockLedge) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, confinement,
                    riffle, rockLedge, null, 0);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale, double confinement) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, confinement, 0, false);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope,
                      double normalizedOffset, double bend, int scale) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, bend, scale, 1);
        }

        public Sample(Column column, double downstreamX, double downstreamZ, double slope, double normalizedOffset) {
            this(column, downstreamX, downstreamZ, slope, normalizedOffset, 0, 0);
        }

        public double shoreDistance() { return shore == null ? Double.POSITIVE_INFINITY : shore.distance(); }
        public int shoreWater() { return shore == null ? DRY : shore.water(); }
        boolean exposedRock() { return rapids && rockLedge && shore == null && column.waterY() == DRY; }

        /** Keep the actual terrain's small relief away from the soft waterline. */
        public int bankDetail(int realGround) {
            if (!column.active() || column.waterY() > column.groundY() || exposedRock()) return 0;
            int detail = Math.clamp(realGround - column.originalGroundY(), 0, Math.min(2, scale));
            return shore == null ? detail : (int) Math.round(detail * shore.detailWeight());
        }
    }

    private SurfaceRiverPlan(int originX, int originZ, int size, List<Segment> segments,
                             Map<Long, List<Reach>> chunks, double longest, int scale,
                             Map<Segment, List<PathPoint>> paths, double centerline) {
        this(originX, originZ, size, segments, chunks, longest, scale, paths, centerline, false, false, false, false, false, false, 0);
    }

    private SurfaceRiverPlan(int originX, int originZ, int size, List<Segment> segments,
                             Map<Long, List<Reach>> chunks, double longest, int scale,
                             Map<Segment, List<PathPoint>> paths, double centerline,
                             boolean naturalBed, boolean gentleShore, boolean shapedChannel, boolean refinedChannel,
                             boolean variedBanks, boolean bendBars, long seed) {
        this.originX = originX;
        this.originZ = originZ;
        this.size = size;
        this.segments = List.copyOf(segments);
        this.chunks = Map.copyOf(chunks);
        this.longest = longest;
        this.scale = scale;
        this.paths = Map.copyOf(paths);
        this.centerline = centerline;
        this.naturalBed = naturalBed;
        this.gentleShore = gentleShore;
        this.shapedChannel = shapedChannel;
        this.refinedChannel = refinedChannel;
        this.variedBanks = variedBanks;
        this.bendBars = bendBars;
        this.seed = seed;
    }

    /** Sample both corners, row-major X first. The optional ocean mask distinguishes inland lows. */
    public static SurfaceRiverPlan build(int originX, int originZ, int size, int spacing,
                                         double[] ground, boolean[] ocean) {
        return build(originX, originZ, size, spacing, ground, ocean, null);
    }

    /** Detail reads the frozen block-resolution height field, never a live chunk. */
    public static SurfaceRiverPlan build(int originX, int originZ, int size, int spacing,
                                         double[] ground, boolean[] ocean, RiverGeometry.GroundSampler detail) {
        return route(originX, originZ, size, spacing, ground, ocean, detail, null, null);
    }

    /** All X/Z arguments except size and spacing are world coordinates. Ground and detail
     * are native (scale-one) Y. The optional actual sampler supplies subpixel world heights. */
    public static SurfaceRiverPlan buildScaled(int originX, int originZ, int size, int spacing,
            double[] ground, boolean[] ocean, RiverGeometry.GroundSampler detail, int scale) {
        return buildScaled(originX, originZ, size, spacing, ground, ocean, detail, scale, null);
    }

    public static SurfaceRiverPlan buildScaled(int originX, int originZ, int size, int spacing,
            double[] ground, boolean[] ocean, RiverGeometry.GroundSampler detail, int scale,
            RiverGeometry.GroundSampler actual) {
        return buildScaled(originX, originZ, size, spacing, ground, ocean, detail, scale, actual, null);
    }

    /** Runoff is a dimensionless per-cell multiplier. Null gives unit runoff everywhere. */
    public static SurfaceRiverPlan buildScaled(int originX, int originZ, int size, int spacing,
            double[] ground, boolean[] ocean, RiverGeometry.GroundSampler detail, int scale,
            RiverGeometry.GroundSampler actual, double[] runoff) {
        if (scale < 1 || scale > 6) throw new IllegalArgumentException("Expected scale 1..6");
        int extent = Math.multiplyExact(size, scale);
        Math.addExact(originX, extent);
        Math.addExact(originZ, extent);
        Projection p = new Projection(scale, Math.floorMod(originX, scale), Math.floorMod(originZ, scale), actual);
        return route(Math.floorDiv(originX, scale), Math.floorDiv(originZ, scale), size, spacing,
                ground, ocean, detail == null ? null : (x, z) -> detail.ground(p.x(x), p.z(z)), p, runoff);
    }

    private record Projection(int scale, int offsetX, int offsetZ, RiverGeometry.GroundSampler actual) {
        int x(int x) { return offsetX + x * scale; }
        int z(int z) { return offsetZ + z * scale; }
        double width(double w) { return SOURCE + (w - SOURCE) * Math.sqrt(scale); }

        int surface(Segment s, int end, int spacing) {
            int y = SEA + (s.water1() - SEA) * scale;
            if (actual != null && scale > 1) {
                // Preserve the subpixel relief lost when native Y was rounded. Do not scale
                // the entire three-block incision into an eighteen-block canyon.
                int desired = actual.ground(x(s.x1()), z(s.z1())) - 3;
                y += Math.clamp(desired - y, 1 - scale, 4 * (scale - 1));
            }
            return Math.clamp(y, end, end + spacing * scale / 2);
        }

        List<PathPoint> project(List<PathPoint> path, Segment s) {
            List<PathPoint> result = new ArrayList<>(path.size());
            for (int i = 0; i < path.size(); i++) {
                PathPoint p = path.get(i);
                double t = i / (double) (path.size() - 1);
                result.add(new PathPoint(offsetX + scale * p.x(), offsetZ + scale * p.z(),
                        s.water1() + t * (s.water2() - s.water1()), width(p.width())));
            }
            return List.copyOf(result);
        }
    }

    private static SurfaceRiverPlan route(int originX, int originZ, int size, int spacing,
            double[] ground, boolean[] ocean, RiverGeometry.GroundSampler detail, Projection projection,
            double[] runoff) {
        if (size < 256 || size > 8192 || spacing < 16 || spacing > 64 || size % spacing != 0)
            throw new IllegalArgumentException("Expected a 256..8192 block window divisible by spacing 16..64");
        Math.addExact(originX, size);
        Math.addExact(originZ, size);
        int n = size / spacing + 1;
        if (ground.length != n * n) throw new IllegalArgumentException("Incomplete routing grid");
        if (ocean == null) ocean = openWater(ground, n);
        double threshold = Math.min(131072., (double) size * size / 64.);
        var plan = DrainagePlanner.plan(originX, originZ, spacing, n, n, ground, runoff,
                new DrainagePlanner.Settings(SEA, threshold, 1, 3), ocean);
        // Each approved cell adds a positive area, so this is upstream-to-downstream order.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n * n; i++) if (plan.channel(i)) order.add(i);
        order.sort(Comparator.comparingDouble(plan::renderedAccumulation));
        boolean[] safe = new boolean[n * n];
        for (int k = order.size() - 1; k >= 0; k--) {
            int i = order.get(k), j = plan.downstream(i);
            boolean mouth = plan.downstream(j) < 0 && plan.terminal(j) == DrainagePlanner.Terminal.OCEAN;
            // An unsafe downstream link invalidates every source feeding it.
            safe[i] = (mouth || safe[j]) && usable(plan, i, j, n, spacing);
        }
        Segment[] outgoing = new Segment[n * n], incoming = new Segment[n * n];
        for (int i : order) {
            if (!safe[i]) continue;
            int j = plan.downstream(i);
            int x = originX + i % n * spacing, z = originZ + i / n * spacing;
            int x2 = originX + j % n * spacing, z2 = originZ + j / n * spacing;
            outgoing[i] = new Segment(i, j, x, z, x2, z2, water(plan, i), water(plan, j), SOURCE, SOURCE);
            // Freeze tangents before the block-resolution pass. Removing an unsafe tributary
            // later must not move a downstream curve away from its validated centreline.
            incoming[j] = outgoing[i];
        }
        if (projection != null) RiverGeometry.meander(plan, order, incoming, outgoing, threshold);
        if (detail != null) for (int k = order.size() - 1; k >= 0; k--) {
            int i = order.get(k), j = plan.downstream(i);
            if (!safe[i]) continue;
            boolean mouth = plan.downstream(j) < 0;
            if (!mouth && !safe[j]) { safe[i] = false; continue; }
            Segment s = outgoing[i];
            int end = mouth ? SEA : outgoing[j].water1();
            var path = RiverGeometry.surfacePath(s, incoming[i], outgoing[j], spacing);
            int start = fitGrade(path, s.water1(), end, detail, originX, originZ, size, spacing);
            safe[i] = start != DRY;
            if (safe[i]) outgoing[i] = new Segment(i, j, s.x1(), s.z1(), s.x2(), s.z2(), start, end, SOURCE, SOURCE);
        }
        double[] lengths = new double[n * n], widths = new double[n * n];
        for (int i : order) {
            if (!safe[i]) continue;
            Segment s = outgoing[i];
            int j = s.target();
            double length = Math.hypot(s.x2() - s.x1(), s.z2() - s.z1());
            double width = Math.max(SOURCE, widths[i]);
            // A tributary keeps its own width until the junction. The main channel then
            // responds gradually to the added catchment, without a one-cell widening.
            double target = SOURCE + 1.55 * Math.sqrt(Math.max(0, plan.renderedAccumulation(i) - threshold) / 65536.);
            if (projection != null) {
                double slope = (s.water1() - s.water2()) / length;
                target = SOURCE + (target - SOURCE) / Math.sqrt(1 + 6 * slope);
            }
            double end = Math.min(MAX_WIDTH, Math.min(width + length * .012, Math.max(width, target)));
            outgoing[i] = new Segment(i, j, s.x1(), s.z1(), s.x2(), s.z2(), s.water1(), s.water2(), width, end);
            widths[j] = Math.max(widths[j], end);
            double grid = projection == null ? length : Math.hypot(i % n - j % n, i / n - j / n) * spacing;
            lengths[j] = Math.max(lengths[j], lengths[i] + grid);
        }
        Map<Long, List<Reach>> bins = new HashMap<>();
        List<Segment> retained = new ArrayList<>();
        Map<Segment, List<PathPoint>> paths = new HashMap<>();
        int scale = projection == null ? 1 : projection.scale;
        int[] waterY = new int[n * n];
        double[] distance = new double[n * n];
        double centerline = 0;
        double longest = 0;
        for (int k = order.size() - 1; k >= 0; k--) {
            Segment s = outgoing[order.get(k)];
            if (!safe[order.get(k)]) continue;
            int j = s.target();
            if (plan.downstream(j) < 0) {
                safe[j] = lengths[j] >= Math.min(384, size / 8);
                if (safe[j]) longest = Math.max(longest, lengths[j]);
            }
            if (!safe[j]) {
                safe[s.source()] = false;
                continue;
            }
            var path = RiverGeometry.surfacePath(s, incoming[s.source()], outgoing[j], spacing);
            if (projection != null) {
                int end = plan.downstream(j) < 0 ? SEA : waterY[j];
                int start = projection.surface(s, end, spacing);
                waterY[s.source()] = start;
                s = new Segment(s.source(), j, projection.x(s.x1()), projection.z(s.z1()),
                        projection.x(s.x2()), projection.z(s.z2()), start, end,
                        projection.width(s.width1()), projection.width(s.width2()));
                path = projection.project(path, s);
            }
            double length = 0;
            for (int h = 1; h < path.size(); h++) {
                var a = path.get(h - 1);
                var b = path.get(h);
                length += Math.hypot(b.x() - a.x(), b.z() - a.z());
            }
            distance[s.source()] = length + distance[j];
            centerline = Math.max(centerline, distance[s.source()]);
            retained.add(s);
            paths.put(s, path);
            // Keep neighbours for curvature even when a long reach spans many chunks.
            int stride = scale == 1 ? path.size() : Math.max(2, 16 / scale);
            for (int h = 0; h + 1 < path.size(); h += stride)
                index(bins, new Reach(path, h, Math.min(path.size() - 1, h + stride)));
        }
        return new SurfaceRiverPlan(projection == null ? originX : projection.x(originX),
                projection == null ? originZ : projection.z(originZ), size * scale,
                retained, bins, longest * scale, projection == null ? 0 : scale, paths, centerline);
    }

    // No supplied biome mask: only low terrain connected to a window edge is an outlet.
    static boolean[] openWater(double[] ground, int n) {
        boolean[] ocean = new boolean[ground.length];
        int[] queue = new int[ground.length];
        int count = 0;
        for (int i = 0; i < ground.length; i++) {
            int x = i % n, z = i / n;
            if (ground[i] <= SEA && (x == 0 || z == 0 || x == n - 1 || z == n - 1)) {
                ocean[i] = true;
                queue[count++] = i;
            }
        }
        int[] delta = {-1, 1, -n, n};
        for (int k = 0; k < count; k++) for (int d : delta) {
            int i = queue[k], j = i + d;
            if (j < 0 || j >= ground.length || Math.abs(j % n - i % n) > 1) continue;
            if (!ocean[j] && ground[j] <= SEA) {
                ocean[j] = true;
                queue[count++] = j;
            }
        }
        return ocean;
    }

    /** Intersect all centreline cut/fill limits with one continuous downstream-anchored grade. */
    private static int fitGrade(List<PathPoint> path, int desired, int end, RiverGeometry.GroundSampler detail,
                                int ox, int oz, int size, int spacing) {
        double low = 0, high = spacing / 2.;
        for (int k = 1; k < path.size(); k++) {
            PathPoint a = path.get(k - 1), b = path.get(k);
            double dx = b.x() - a.x(), dz = b.z() - a.z(), length2 = dx * dx + dz * dz;
            if (length2 < 1e-9) continue;
            int minX = (int) Math.floor(Math.min(a.x(), b.x())) - 1, maxX = (int) Math.ceil(Math.max(a.x(), b.x())) + 1;
            int minZ = (int) Math.floor(Math.min(a.z(), b.z())) - 1, maxZ = (int) Math.ceil(Math.max(a.z(), b.z())) + 1;
            for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) {
                if (x < ox || z < oz || x > ox + size || z > oz + size) continue;
                double rx = x - a.x(), rz = z - a.z();
                double t = Math.clamp((rx * dx + rz * dz) / length2, 0., 1.);
                double ex = rx - t * dx, ez = rz - t * dz;
                if (ex * ex + ez * ez > 1.01) continue;
                int y = detail.ground(x, z);
                double upstream = 1 - (k - 1 + t) / (path.size() - 1);
                int min = y - MAX_CUT + 5, max = Math.max(SEA, y + MAX_FILL);
                if (upstream <= 1e-9) {
                    if (end < min || end > max) return DRY;
                } else {
                    low = Math.max(low, (min - end - .49999) / upstream);
                    high = Math.min(high, (max - end + .49999) / upstream);
                }
            }
        }
        if (Math.ceil(low) > Math.floor(high)) return DRY;
        return end + Math.clamp(desired - end, (int) Math.ceil(low), (int) Math.floor(high));
    }

    private static int water(DrainagePlanner.Plan plan, int i) {
        return Math.max(SEA, (int) Math.floor(plan.drainageLevel(i)) - 3);
    }

    private static boolean usable(DrainagePlanner.Plan p, int i, int j, int n, int spacing) {
        int x = i % n, z = i / n, x2 = j % n, z2 = j / n;
        int rim = Math.min(Math.min(x, z), Math.min(n - x - 1, n - z - 1));
        if (rim * spacing < MARGIN || water(p, i) - water(p, j) > spacing / 2) return false;
        // D8 can cross a saddle diagonally between high orthogonal neighbours.
        if (x != x2 && z != z2) {
            double saddle = Math.min(p.ground(x + z2 * n), p.ground(x2 + z * n));
            if (saddle > water(p, i) + MAX_CUT) return false;
        }
        return true;
    }

    // Long.hashCode folds the two halves with XOR. Mix X first to avoid long probe
    // chains when rivers run down a diagonal through hundreds of chunk coordinates.
    private static long key(int cx, int cz) { return ((long) (cx * 0x9e3779b9) << 32) ^ (cz & 0xffffffffL); }
    private static double bank(double width) { return 5 + width * .75; }

    private static void index(Map<Long, List<Reach>> bins, Reach reach) {
        index(bins, reach, 1, 0);
    }

    private static void index(Map<Long, List<Reach>> bins, Reach reach, double bankExtent, double edgeMargin) {
        double x0 = Double.POSITIVE_INFINITY, x1 = Double.NEGATIVE_INFINITY;
        double z0 = Double.POSITIVE_INFINITY, z1 = Double.NEGATIVE_INFINITY;
        for (int k = reach.from; k <= reach.through; k++) {
            PathPoint point = reach.path.get(k);
            double width = point.width() + edgeMargin;
            double r = width + bankExtent * bank(width);
            x0 = Math.min(x0, point.x() - r);
            z0 = Math.min(z0, point.z() - r);
            x1 = Math.max(x1, point.x() + r);
            z1 = Math.max(z1, point.z() + r);
        }
        for (int cz = (int) Math.floor(z0 / 16); cz <= (int) Math.floor(z1 / 16); cz++)
            for (int cx = (int) Math.floor(x0 / 16); cx <= (int) Math.floor(x1 / 16); cx++)
                bins.computeIfAbsent(key(cx, cz), ignored -> new ArrayList<>()).add(reach);
    }

    public List<Segment> segments() { return segments; }
    /** Assemble a bounded view of global paths. Neighbouring views can share the same
     * segment, including its tangent controls outside this view's writable columns. */
    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength, Map.of());
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength, hydraulics, false, 0);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, long seed) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength, hydraulics, naturalBed, false, seed);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, boolean gentleShore, long seed) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength,
                hydraulics, naturalBed, gentleShore, false, seed);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, boolean gentleShore,
            boolean shapedChannel, long seed) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength,
                hydraulics, naturalBed, gentleShore, shapedChannel, false, seed);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, boolean gentleShore,
            boolean shapedChannel, boolean refinedChannel, long seed) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength,
                hydraulics, naturalBed, gentleShore, shapedChannel, refinedChannel, false, seed);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, boolean gentleShore,
            boolean shapedChannel, boolean refinedChannel, boolean variedBanks, long seed) {
        return region(x, z, span, scale, segments, paths, gridLength, curveLength,
                hydraulics, naturalBed, gentleShore, shapedChannel, refinedChannel, variedBanks, false, seed);
    }

    static SurfaceRiverPlan region(int x, int z, int span, int scale, List<Segment> segments,
            Map<Segment, List<PathPoint>> paths, double gridLength, double curveLength,
            Map<Segment, ReachHydraulics> hydraulics, boolean naturalBed, boolean gentleShore,
            boolean shapedChannel, boolean refinedChannel, boolean variedBanks, boolean bendBars, long seed) {
        Map<Long, List<Reach>> bins = new HashMap<>();
        Map<Integer, Direction> outgoing = new HashMap<>();
        if (!hydraulics.isEmpty()) {
            for (var segment : segments) {
                var route = paths.get(segment);
                PathPoint start = route.getFirst();
                for (int i = 1; i < route.size(); i++) {
                    double dx = route.get(i).x() - start.x(), dz = route.get(i).z() - start.z();
                    double length = Math.hypot(dx, dz);
                    if (length <= 1e-9) continue;
                    outgoing.put(segment.source(), new Direction(dx / length, dz / length));
                    break;
                }
            }
        }
        Map<Integer, Double> grades = new HashMap<>();
        Map<Integer, SurfaceRiverChannel.Junction> joins = new HashMap<>();
        if (shapedChannel) {
            Map<Integer, List<Segment>> incoming = new HashMap<>();
            for (var s : segments) {
                double length = Math.hypot(s.x2() - s.x1(), s.z2() - s.z1());
                if (length < 1) continue;
                grades.merge(s.target(), (s.water1() - s.water2()) / length, Math::max);
                incoming.computeIfAbsent(s.target(), ignored -> new ArrayList<>()).add(s);
            }
            incoming.forEach((node, arms) -> {
                if (arms.size() < 2) return;
                arms.sort(Comparator.comparingDouble(Segment::width2).reversed().thenComparingInt(Segment::source));
                var a = arms.get(0);
                var b = arms.get(1);
                var join = depositionWedge(paths.get(a), paths.get(b), a.width2(), b.width2());
                if (join != null) joins.put(node, join);
            });
        }
        for (var s : segments) {
            var path = paths.get(s);
            int stride = Math.max(2, 16 / scale);
            for (int i = 0; i + 1 < path.size(); i += stride)
                index(bins, new Reach(path, i, Math.min(path.size() - 1, i + stride),
                        hydraulics.get(s), outgoing.get(s.target()), joins.get(s.source()), joins.get(s.target()),
                        grades.getOrDefault(s.source(), 0.)),
                        bankExtent(naturalBed, gentleShore), edgeMargin(scale, naturalBed, gentleShore, shapedChannel));
        }
        return new SurfaceRiverPlan(x, z, span - 1, segments, bins, gridLength, scale, paths, curveLength,
                naturalBed, gentleShore, shapedChannel, refinedChannel, variedBanks, bendBars, seed);
    }

    private static SurfaceRiverChannel.Junction depositionWedge(List<PathPoint> a, List<PathPoint> b,
                                                                 double mainWidth, double branchWidth) {
        var end = a.getLast();
        var ap = a.get(Math.max(0, a.size() - 5));
        var bp = b.get(Math.max(0, b.size() - 5));
        double ax = ap.x() - end.x(), az = ap.z() - end.z();
        double bx = bp.x() - end.x(), bz = bp.z() - end.z();
        double d1 = Math.hypot(ax, az), d2 = Math.hypot(bx, bz);
        if (d1 < .1 || d2 < .1) return null;
        double separation = (ax * bx + az * bz) / (d1 * d2);
        if (separation > .94 || separation < -.88) return null;
        double bias = .18 + .24 * (1 - branchWidth / mainWidth);
        double dx = (1 - bias) * ax / d1 + (1 + bias) * bx / d2;
        double dz = (1 - bias) * az / d1 + (1 + bias) * bz / d2;
        double norm = Math.hypot(dx, dz);
        return new SurfaceRiverChannel.Junction(end.x(), end.z(), dx / norm, dz / norm,
                Math.clamp(2.35 * branchWidth, 6, 23), Math.clamp(.95 * branchWidth, 2.2, 10));
    }

    /** Longest source-to-ocean length on the original drainage graph, in horizontal blocks. */
    public double longestMainstem() { return longest; }
    /** Horizontal length along the curves actually sampled, including all subsegments. */
    public double longestCenterline() { return centerline; }
    public List<PathPoint> path(Segment segment) { return paths.get(segment); }
    public boolean touchesChunk(int chunkX, int chunkZ) { return chunks.containsKey(key(chunkX, chunkZ)); }
    public Column column(int x, int z, int originalGroundY) { return sample(x, z, originalGroundY).column(); }

    private Sample inactive(int original) {
        return new Sample(new Column(false, original, DRY, original, 0, original - 3), 0, 0, 0, 0, 0, scale);
    }

    // Use identical limits for bank sealing and actual carving. On tight turns tame
    // outward flares and let the point bar occupy part of the inner shoulder.
    private double bankWidth(double width, double relief, List<PathPoint> path, int i, double cross) {
        double shift = SurfaceRiverChannel.inlandWidth(width, scale, relief);
        if (!bendBars || i <= 1 || i >= path.size() - 1) return shift;
        double inside = bend(path, i) * Math.signum(cross);
        return SurfaceRiverChannel.bendWidth(width, scale, shift, inside);
    }

    private static double bend(List<PathPoint> path, int i) {
        var a = path.get(Math.max(0, i - 2));
        var b = path.get(i - 1);
        var c = path.get(i);
        var d = path.get(Math.min(path.size() - 1, i + 1));
        double x = c.x() - a.x(), z = c.z() - a.z(), u = d.x() - b.x(), v = d.z() - b.z();
        return Math.clamp(5 * (x * v - z * u) / Math.max(1e-9, Math.hypot(x, z) * Math.hypot(u, v)), -1., 1.);
    }

    private static boolean leavesJunction(List<PathPoint> path, int index, double along,
                                          Reach best, int nearest, double bestAlong) {
        if (best == null || index != 1 || along > 1e-9 || nearest != best.path.size() - 1 || bestAlong < 1 - 1e-9)
            return false;
        PathPoint start = path.getFirst(), end = best.path.getLast();
        return start.x() == end.x() && start.z() == end.z() && start.water() == end.water();
    }

    /** Turn smoothly toward the outlet as the incoming centerline reaches the junction. */
    private static Direction junctionFlow(Reach reach, int nearest, double along, double width, double dirX, double dirZ) {
        if (reach.outlet == null) return new Direction(dirX, dirZ);
        var path = reach.path;
        var a = path.get(nearest - 1);
        var b = path.get(nearest);
        var end = path.getLast();
        double distance = Math.hypot(end.x() - (a.x() + along * (b.x() - a.x())),
                end.z() - (a.z() + along * (b.z() - a.z())));
        double weight = Math.clamp(1 - distance / Math.clamp(width, 2, 12), 0, 1);
        if (weight == 0) return new Direction(dirX, dirZ);
        if (weight == 1) return reach.outlet;
        double angle = Math.atan2(dirX * reach.outlet.z - dirZ * reach.outlet.x,
                dirX * reach.outlet.x + dirZ * reach.outlet.z) * weight * weight * (3 - 2 * weight);
        return new Direction(dirX * Math.cos(angle) - dirZ * Math.sin(angle),
                dirZ * Math.cos(angle) + dirX * Math.sin(angle));
    }

    private static double bankExtent(boolean naturalBed, boolean gentleShore) {
        return gentleShore ? SurfaceRiverShore.MAX_BANK_FACTOR : naturalBed ? SurfaceRiverMorphology.MAX_BANK_FACTOR : 1;
    }

    private static double edgeMargin(int scale, boolean naturalBed, boolean gentleShore, boolean shapedChannel) {
        if (!naturalBed) return 0;
        if (shapedChannel)
            return SurfaceRiverMorphology.edgeMargin(scale)
                    + (SurfaceRiverChannel.MOUTH_WIDTH + SurfaceRiverChannel.MAX_POOL_WIDTH) * Math.sqrt(scale);
        return SurfaceRiverMorphology.edgeMargin(scale) + (gentleShore ? SurfaceRiverShore.MAX_MOUTH_EXTRA * Math.sqrt(scale) : 0);
    }

    private static double pool(Reach reach, double slope, double x, double z, int scale) {
        if (reach.incomingGrade - slope <= .055) return 0;
        var start = reach.path.getFirst();
        return SurfaceRiverChannel.pool(reach.incomingGrade, slope, Math.hypot(x - start.x(), z - start.z()), scale);
    }

    private static double deposit(Reach reach, int x, int z) {
        double upper = reach.upperJoin == null ? 0 : reach.upperJoin.deposit(x, z);
        double lower = reach.lowerJoin == null ? 0 : reach.lowerJoin.deposit(x, z);
        return Math.max(upper, lower);
    }

    private double mouthWidth(Reach reach, int index, double along, double cross, int x, int z) {
        var hydraulics = reach.hydraulics;
        if (hydraulics == null || hydraulics.mouthSide1 == 0 && hydraulics.mouthSide2 == 0) return 0;
        double fraction = (index - 1 + along) / (reach.path.size() - 1);
        double width = hydraulics.mouthSide1 + fraction * (hydraulics.mouthSide2 - hydraulics.mouthSide1);
        double extra = Math.max(0, Math.signum(cross) * width);
        return hydraulics.mouth == null ? extra : hydraulics.mouth.width(x, z, cross, extra, seed);
    }

    private double rapidStrength(double gradeY, double slope) {
        return refinedChannel && gradeY > SEA + 1 ? SurfaceRiverChannel.rapid(slope) : 0;
    }

    private int rapidWater(Reach reach, int x, int z, double gradeY, double slope, double cross) {
        var start = reach.path.getFirst();
        int shifted = SurfaceRiverChannel.rapidWater(seed ^ key((int) start.x(), (int) start.z()),
                scale, gradeY, slope, cross, deposit(reach, x, z));
        // A tributary can touch the common pool sideways before reaching
        // the node. Keep a second lip from advancing into that last step.
        var join = reach.lowerJoin;
        if (join != null && shifted > reach.path.getLast().water() + 1 && gradeY < reach.path.getLast().water() + 1.5
                && Math.hypot(x - join.x(), z - join.z()) < join.length()) return (int) Math.round(gradeY);
        return shifted;
    }

    /** A cut can expose water from a taller adjoining bend or incoming reach. */
    private int retainWetNeighbour(int x, int z, int proposed, int oldGround, double margin) {
        if (proposed >= oldGround) return proposed;
        double inset = refinedChannel ? SurfaceRiverChannel.MAX_SPUR_WIDTH * Math.sqrt(scale)
                : shapedChannel ? SurfaceRiverChannel.MAX_ROCK_WIDTH * Math.sqrt(scale) : 0;
        for (int direction = 0; direction < 4; direction++) {
            int nx = x + (direction == 0 ? -1 : direction == 1 ? 1 : 0);
            int nz = z + (direction == 2 ? -1 : direction == 3 ? 1 : 0);
            var nearby = chunks.get(key(nx >> 4, nz >> 4));
            if (nearby == null) continue;
            double edge = -1, relief = Double.NaN;
            for (var reach : nearby) for (int i = reach.from + 1; i <= reach.through; i++) {
                PathPoint a = reach.path.get(i - 1), b = reach.path.get(i);
                if (Math.max(a.water(), b.water()) < proposed + (refinedChannel ? .10 : .5)) continue;
                double dx = b.x() - a.x(), dz = b.z() - a.z(), len2 = dx * dx + dz * dz;
                if (len2 < 1e-9) continue;
                double rx = nx - a.x(), rz = nz - a.z();
                double t = Math.clamp((rx * dx + rz * dz) / len2, 0., 1.);
                double gradeY = a.water() + t * (b.water() - a.water());
                if (gradeY < proposed + (refinedChannel ? .10 : .5)) continue;
                double w = a.width() + t * (b.width() - a.width());
                double ex = rx - t * dx, ez = rz - t * dz;
                double dist = Math.sqrt(ex * ex + ez * ez);
                if (dist > w + margin) continue;
                double slope = shapedChannel ? Math.max(0, (a.water() - b.water()) / Math.sqrt(len2)) : 0;
                boolean rocky = rapidStrength(gradeY, slope) > 0;
                int water = (int) Math.round(gradeY);
                // A cut/fill limit can keep the unshifted level. Only a
                // raised lip needs additional protection from this bank.
                if (water <= proposed && rocky)
                    water = rapidWater(reach, nx, nz, gradeY, slope, (dx * rz - dz * rx) / Math.sqrt(len2));
                if (water <= proposed) continue;
                if (dist > w - inset) {
                    double cross = dx * rz - dz * rx;
                    if (cross * cross >= .67 * dist * dist * len2) {
                        if (edge < 0) edge = SurfaceRiverMorphology.edge(seed, nx, nz, scale);
                        double mouth = mouthWidth(reach, i, t, cross, nx, nz);
                        if (variedBanks && !rocky && gradeY >= SEA + 1.5 && mouth == 0) {
                            if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, nx, nz, scale);
                            w += bankWidth(w, relief, reach.path, i, cross);
                        }
                        w += edge + mouth;
                        if (shapedChannel) {
                            double pool = pool(reach, slope, a.x() + t * dx, a.z() + t * dz, scale);
                            if (rocky) {
                                if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, nx, nz, scale);
                                double phase = a.water() + (rx * dx + rz * dz) / len2 * (b.water() - a.water());
                                w += SurfaceRiverChannel.spurWidth(w, slope, scale, pool, relief, phase);
                            } else w += SurfaceRiverChannel.rapidWidth(seed, nx, nz, scale, w, slope, cross, pool);
                        }
                    }
                    if (dist > w) continue;
                }
                proposed = Math.min(oldGround, water);
                if (proposed == oldGround) return proposed;
            }
        }
        return proposed;
    }

    public Sample sample(int x, int z, int original) {
        if (x < originX || x > originX + size || z < originZ || z > originZ + size) return inactive(original);
        var paths = chunks.get(key(x >> 4, z >> 4));
        if (paths == null) return inactive(original);
        double best = Double.POSITIVE_INFINITY, width = 0, distance = 0, dirX = 0, dirZ = 0, slope = 0, offset = 0;
        double gradeY = DRY, bankShift = 0;
        double bankExtent = bankExtent(naturalBed, gentleShore);
        double edgeMargin = edgeMargin(scale, naturalBed, gentleShore, shapedChannel);
        double inset = shapedChannel ? SurfaceRiverChannel.MAX_ROCK_WIDTH * Math.sqrt(scale) : 1;
        double maxInset = refinedChannel ? SurfaceRiverChannel.MAX_SPUR_WIDTH * Math.sqrt(scale) : inset;
        double edge = -1, relief = Double.NaN;
        int nearest = 0;
        double along = 0;
        Reach center = null;
        for (var reach : paths) {
            var path = reach.path;
            for (int i = reach.from + 1; i <= reach.through; i++) {
                PathPoint a = path.get(i - 1), b = path.get(i);
                double dx = b.x() - a.x(), dz = b.z() - a.z(), len2 = dx * dx + dz * dz;
                if (len2 < 1e-9) continue;
                double rx = x - a.x(), rz = z - a.z();
                double t = Math.clamp((rx * dx + rz * dz) / len2, 0., 1.);
                double w = a.width() + t * (b.width() - a.width());
                double ex = rx - t * dx, ez = rz - t * dz;
                double dist = Math.sqrt(ex * ex + ez * ez);
                // Scallop the shore selectively without narrowing the existing
                // wet core or inflating the round ends at a confluence.
                double shapeLimit = w + edgeMargin;
                double shift = 0;
                if (gentleShore) shapeLimit += bankExtent * bank(shapeLimit);
                if (edgeMargin > 0 && dist > w - maxInset && dist <= shapeLimit) {
                    double cross = dx * rz - dz * rx;
                    double grade = shapedChannel ? Math.max(0, (a.water() - b.water()) / Math.sqrt(len2)) : 0;
                    double level = a.water() + t * (b.water() - a.water());
                    boolean rocky = rapidStrength(level, grade) > 0;
                    if ((rocky || dist > w - inset) && cross * cross >= .67 * dist * dist * len2) {
                        if (edge < 0) edge = SurfaceRiverMorphology.edge(seed, x, z, scale);
                        double mouth = gentleShore ? mouthWidth(reach, i, t, cross, x, z) : 0;
                        if (variedBanks && !rocky && level >= SEA + 1.5 && mouth == 0) {
                            if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, x, z, scale);
                            shift = bankWidth(w, relief, reach.path, i, cross);
                            w += shift;
                        }
                        w += edge + mouth;
                        if (shapedChannel) {
                            double pool = pool(reach, grade, a.x() + t * dx, a.z() + t * dz, scale);
                            if (rocky) {
                                if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, x, z, scale);
                                // Extend the slope only for shoulder width. A clamped
                                // phase would leave a round cap at every path vertex.
                                double phase = a.water() + (rx * dx + rz * dz) / len2 * (b.water() - a.water());
                                w += SurfaceRiverChannel.spurWidth(w, grade, scale, pool, relief, phase);
                            } else w += SurfaceRiverChannel.rapidWidth(seed, x, z, scale, w, grade, cross, pool);
                        }
                    }
                }
                // Prefer water over a bank. Within the channel follow the nearest axis.
                double score = dist <= w ? dist - (scale > 1 ? 48 : MAX_WIDTH) : dist - w;
                if (dist > w + bankExtent * bank(w) || (score >= best && !(reach.hydraulics != null && score == best
                        && leavesJunction(path, i, t, center, nearest, along)))) continue;
                best = score;
                center = reach;
                nearest = i;
                along = t;
                width = w;
                bankShift = shift;
                distance = dist;
                double length = Math.sqrt(len2);
                dirX = dx / length;
                dirZ = dz / length;
                slope = Math.max(0, (a.water() - b.water()) / length);
                offset = Math.clamp((dirX * rz - dirZ * rx) / width, -1., 1.);
                gradeY = a.water() + t * (b.water() - a.water());
            }
        }
        if (center == null) return inactive(original);
        double rapid = rapidStrength(gradeY, slope);
        int water = (int) Math.round(gradeY);
        if (rapid > 0) {
            if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, x, z, scale);
            int shifted = rapidWater(center, x, z, gradeY, slope, offset * width);
            if (shifted <= original + MAX_FILL * scale && shifted > original - MAX_CUT * scale)
                water = shifted;
        }
        double turn = scale == 0 ? 0 : bend(center.path, nearest);
        double inside = turn * offset;
        int ground, surface = DRY;
        double confinement = 1;
        double riffle = 0;
        double deposition = 0;
        boolean shallowMouth = false;
        float inlandMix = 0;
        SurfaceRiverMouth coast = water == SEA && center.hydraulics != null ? center.hydraulics.mouth : null;
        if (coast != null && original == SEA && distance > width) {
            // Flood only the low shelf on the selected reach. This cannot
            // widen an elevated river, move a junction, or cover dry hills.
            width += coast.opening(x, z, offset);
            offset = Math.copySign(Math.min(1, distance / width), offset);
        }
        boolean rockLedge = false;
        SurfaceRiverShore.Bank shore = null;
        if (distance <= width) {
            double f = distance / width;
            int depth = Math.max(1, (int) Math.round((2 + width * .16) * (1 - f * f)));
            if (scale > 0) {
                // The outside of a meander scours a deeper pool. The inside builds a
                // shallow point bar. Keep the centre wet even at the excavation limit.
                double core = 1.65 + width * .20 + Math.min(1., 5 * slope);
                int limit = Math.max(1, Math.min(5 + scale, MAX_CUT * scale + water - original));
                if (center.hydraulics != null) {
                    double fraction = (nearest - 1 + along) / (center.path.size() - 1);
                    if (center.hydraulics.inlandEnd) {
                        // Spread the settling reach over roughly one and a half channel
                        // widths. Leave the upstream join and the water level untouched.
                        var first = center.path.getFirst();
                        var end = center.path.getLast();
                        double length = Math.max(1, Math.hypot(end.x() - first.x(), end.z() - first.z()));
                        double span = Math.min(.85, 3 * end.width() / length);
                        inlandMix = (float) SurfaceRiverMorphology.smooth(1 - span, 1, fraction);
                    }
                    double openWidth = Math.max(width, center.hydraulics.openHalfWidth1 + fraction
                            * (center.hydraulics.openHalfWidth2 - center.hydraulics.openHalfWidth1));
                    confinement = SurfaceRiverHydraulics.confinement(openWidth, width);
                    double steer = 0;
                    if (shapedChannel) {
                        var a = center.path.get(nearest - 1);
                        var b = center.path.get(nearest);
                        double pool = pool(center, slope, a.x() + along * (b.x() - a.x()),
                                a.z() + along * (b.z() - a.z()), scale);
                        double mouth = mouthWidth(center, nearest, along, offset, x, z) / (1.75 * Math.sqrt(scale));
                        var bed = SurfaceRiverChannel.bed(seed, x, z, scale, width, openWidth, confinement,
                                slope, f, offset, turn, pool, deposit(center, x, z), mouth);
                        if (rapid > 0) bed = SurfaceRiverChannel.rapidBed(bed, rapid, relief, offset);
                        depth = SurfaceRiverMorphology.rasterDepth(bed.depth(), gradeY, water, limit);
                        if (f <= .40 || rapid > 0 && water > Math.round(gradeY))
                            depth = Math.max(depth, Math.min(2, limit));
                        riffle = bed.riffle();
                        rockLedge = bed.rock() || refinedChannel && rapid == 0 && water > SEA + 1
                                && depth <= 2 && f > .45 && confinement > 1.10
                                && SurfaceRiverChannel.valleyRock(seed, x, z, scale, confinement, bed.deposit());
                        deposition = bed.deposit();
                        shallowMouth = mouth > .15 && deposition > .28;
                        steer = bed.turn();
                    } else if (naturalBed) {
                        var bed = SurfaceRiverMorphology.bed(seed, x, z, scale, width, openWidth,
                                confinement, slope, f, offset, turn);
                        if (gentleShore) bed = SurfaceRiverShore.rapid(bed, seed, x, z, scale, offset, slope);
                        depth = SurfaceRiverMorphology.rasterDepth(bed.depth(), gradeY, water, limit);
                        riffle = bed.riffle();
                        rockLedge = bed.rockLedge() && depth >= 2;
                    } else {
                        depth = SurfaceRiverHydraulics.depthV4(openWidth, confinement, slope, f, inside, limit);
                    }
                    var current = junctionFlow(center, nearest, along, width, dirX, dirZ);
                    dirX = current.x;
                    dirZ = current.z;
                    if (steer != 0) {
                        dirX = current.x * Math.cos(steer) - current.z * Math.sin(steer);
                        dirZ = current.z * Math.cos(steer) + current.x * Math.sin(steer);
                    }
                } else {
                    depth = Math.clamp((int) Math.round(core * (1 - f * f) * (1 - .85 * inside)), 1, limit);
                }
            }
            // Keep full depth across every upstream drop. Thinning the top of a
            // one-block step can leave its water touching the lower pool only diagonally.
            if (inlandMix > 0 && rapid == 0 && water == center.path.getLast().water())
                depth = 1 + (int) Math.round((depth - 1) * (1. - inlandMix));
            ground = water - depth;
            if (coast != null) {
                // Width includes scalloping only near the edge. Use the
                // continuous axis width for the sandbar all the way across.
                double start = center.path.get(nearest - 1).width();
                double radius = start + along * (center.path.get(nearest).width() - start);
                ground = coast.ground(x, z, offset * width / radius, water, original, depth);
                if (original - ground > MAX_CUT * scale) ground = water - depth;
            } else if (water == SEA) ground = Math.min(original + (shallowMouth ? 2 : 0), ground);
            surface = water;
            // Raise only shallow shoulders of an existing rapid ledge.
            // Keep a clear central lane and never create a detached block.
            if (rapid > 0 && slope >= .10 && rockLedge && depth == 1 && deposition < .30
                    && original > water - MAX_FILL * scale
                    && Math.abs(offset) >= .50 && Math.abs(offset * width) >= 2) {
                ground = Math.min(water + 1, (int) Math.ceil(Math.min(center.path.getFirst().water(), gradeY + slope)));
                surface = DRY;
            }
        } else {
            double shape = naturalBed ? SurfaceRiverMorphology.bankWidth(seed, x, z, scale, offset, turn)
                    : 1 + .28 * Math.min(0, inside);
            double t = Math.min(1., (distance - width) / (bank(width) * shape));
            double blend = t * t * (3 - 2 * t);
            ground = (int) Math.round((water + 1) * (1 - blend) + original * blend);
            if (water == SEA && original <= SEA) return inactive(original);
            if (gentleShore) {
                double fromWet = distance - width;
                if (variedBanks && rapid == 0 && water > SEA + 1) {
                    if (Double.isNaN(relief)) relief = SurfaceRiverChannel.rockRelief(seed, x, z, scale);
                    shore = SurfaceRiverChannel.inlandBank(seed, x, z, scale, fromWet, bank(width - bankShift),
                            bankShift, shape, inside, relief, slope, gradeY, original);
                } else {
                    shore = SurfaceRiverShore.bank(seed, x, z, scale, fromWet, bank(width) * shape,
                            inside, slope, water, original);
                }
                if (rapid > 0) shore = SurfaceRiverChannel.rapidBank(shore, rapid, relief,
                        bank(width) * shape, original, gradeY);
                int adjusted = shore.ground();
                if (shapedChannel) {
                    deposition = deposit(center, x, z) * (1 - SurfaceRiverMorphology.smooth(1.25, 4.5, fromWet));
                    adjusted = Math.max(Math.min(adjusted, water), adjusted - (int) Math.round(1.65 * deposition));
                    rockLedge = rapid > 0 ? fromWet < 2 && rapid * relief > .38
                            : fromWet < 1.3 && SurfaceRiverChannel.rapidWidth(seed, x, z, scale, width, slope, offset, 0) < -.4;
                }
                if (coast != null) adjusted = coast.bank(x, z, offset, fromWet, water, original, adjusted);
                double neighbourMargin = shapedChannel ? Math.max(2.5, 1 + maxInset) : SurfaceRiverShore.WET_NEIGHBOUR_MARGIN;
                if (fromWet <= neighbourMargin) {
                    // A widening pool or a narrowed shoulder can put a higher
                    // water block next to a bank that V6 never had to retain.
                    int top = shapedChannel ? Math.max(ground, original + MAX_FILL * scale) : ground;
                    adjusted = retainWetNeighbour(x, z, adjusted, top, edgeMargin);
                }
                ground = adjusted;
            }
            // Keep the same-elevation lip in the carver's work so it remains
            // solid even if the live terrain differed from the stored heights.
            if (ground == original && (shore == null || shore.distance() > 1 || ground != water))
                return inactive(original);
        }
        // The actual chunk may contain an unsampled cliff. Do not excavate a shaft or
        // fill a deep ravine from a coarse estimate. Such sites need a finer plan.
        int factor = Math.max(1, scale);
        if (original - ground > MAX_CUT * factor || (water > SEA && water - original > MAX_FILL * factor))
            return inactive(original);
        return new Sample(new Column(true, ground, surface, original, width, ground - 3),
                dirX, dirZ, slope, offset, turn, scale, confinement, riffle, rockLedge, shore, deposition,
                rapid > 0, coast, coast == null || original >= water ? 0 : coast.oceanMix(x, z),
                variedBanks && water > SEA + 1, inlandMix);
    }
}
