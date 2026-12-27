package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.*;
import com.google.gson.Gson;
import java.nio.file.*;
import java.util.*;

/** Reads private input copies only. No game, provider, or inference dependencies. */
public final class WidthReview {
    record Edge(int source, int target) {}
    record Tile(int x, int z) {}
    record Saved(int x, int z, int bed, int water, double vx, double vz) {}
    record Run(long seed, int profile, int naturalProfile, int resolution, List<Tile> order, List<Edge> route,
               int checkScale, List<Saved> samples) {}
    record Velocity(int x, int z) {}
    record Center(int x, int z, int water, int depth, double speed, boolean downstream, boolean linked, boolean seam,
                  boolean lake) {}
    record Section(double distance, double x, double z, double planned, double main, double total,
                   boolean clippedMain, boolean clippedTotal, int water, int depth, double speed, double confinement) {}
    record Leg(double start, double end, PathPoint a, PathPoint b) {
        double fraction(double d) { return (d - start) / (end - start); }
        double x(double d) { return a.x() + fraction(d) * (b.x() - a.x()); }
        double z(double d) { return a.z() + fraction(d) * (b.z() - a.z()); }
        double width(double d) { return 2 * (a.width() + fraction(d) * (b.width() - a.width())); }
    }

    private final SurfaceRiverAtlas atlas;
    private final Map<Segment, List<PathPoint>> paths = new TreeMap<>(Comparator.comparingInt(Segment::x1)
            .thenComparingInt(Segment::z1).thenComparingInt(Segment::x2).thenComparingInt(Segment::z2));
    private final Map<Long, SurfaceRiverPlan> main = new HashMap<>();
    private final List<Center> centers = new ArrayList<>();
    private final List<Leg> legs = new ArrayList<>();
    private double length;

    private WidthReview(SurfaceRiverAtlas atlas) { this.atlas = atlas; }
    private SurfaceRiverAtlas.Core core(int x, int z) { return atlas.cached(atlas.key(x, z)); }
    private static Velocity flow(SurfaceRiverPlan.Sample s, int depth) {
        double norm = Math.hypot(s.downstreamX(), s.downstreamZ());
        if (norm == 0 || depth == 0) return new Velocity(0, 0);
        double speed = Flow.speed(s, depth);
        return new Velocity((int) Math.round(s.downstreamX() / norm * speed * 127),
                            (int) Math.round(s.downstreamZ() / norm * speed * 127));
    }
    private static boolean wet(Column c) { return c.active() && c.waterY() > c.groundY(); }
    private static boolean overlap(Column a, Column b) {
        return wet(a) && wet(b) && Math.max(a.groundY(), b.groundY()) < Math.min(a.waterY(), b.waterY());
    }
    private boolean bridge(int x, int z, Column a, Column b) {
        var owner = core(x, z);
        if (owner == null) return false;
        var mid = owner.column(x, z);
        return overlap(a, mid) && overlap(mid, b);
    }

    private void trace(Segment segment, List<PathPoint> path) {
        for (int i = 1; i < path.size(); i++) {
            var a = path.get(i-1);
            var b = path.get(i);
            double dx = b.x() - a.x(), dz = b.z() - a.z(), distance = Math.hypot(dx, dz);
            if (distance == 0) continue;
            legs.add(new Leg(length, length + distance, a, b));
            length += distance;
            int steps = (int) Math.ceil(distance * 2);
            for (int j = 0; j <= steps; j++) {
                double f = j / (double) steps;
                int x = (int) Math.round(a.x() + f * dx), z = (int) Math.round(a.z() + f * dz);
                var last = centers.isEmpty() ? null : centers.getLast();
                if (last != null && x == last.x && z == last.z) continue;
                var owner = Objects.requireNonNull(core(x, z), "center outside survey");
                var s = owner.plan().sample(x, z, owner.ground(x, z));
                var c = owner.column(x,z); // Includes the completed lake mask in version 10.
                boolean seam = false, linked = true;
                if (last != null) {
                    int px = last.x, pz = last.z;
                    if (Math.max(Math.abs(x-px), Math.abs(z-pz)) != 1) throw new AssertionError("route gap");
                    var prior = core(px, pz);
                    seam = owner != prior;
                    if (seam && (!path.equals(prior.plan().path(segment)) || !path.equals(owner.plan().path(segment))))
                        throw new AssertionError("different seam curves");
                    var prev = prior.column(px, pz);
                    linked = x == px || z == pz ? overlap(prev, c)
                            : bridge(px, z, prev, c) || bridge(x, pz, prev, c);
                }
                int depth = wet(c) ? c.waterY() - c.groundY() : 0;
                boolean lake = wet(c) && c.halfWidth() == 0;
                var v = lake ? new Velocity(0,0) : flow(s,depth);
                centers.add(new Center(x, z, c.waterY(), depth, Math.hypot(v.x, v.z) / 127,
                        v.x * dx + v.z * dz > 0, linked, seam, lake));
            }
        }
    }

    // Traverse unit cells exactly along the normal. A diagonal pixel contributes
    // its intersection length, not an entire block. Stop at the first dry cell.
    private Section section(Leg leg, double distance) {
        double X = leg.x(distance), Z = leg.z(distance), mainWidth = 0, total = 0;
        double len = leg.end - leg.start;
        boolean clippedMain = false, clippedTotal = false;
        for (int side : new int[]{-1, 1}) {
            double nx = side * (leg.a.z() - leg.b.z()) / len, nz = side * (leg.b.x() - leg.a.x()) / len;
            int x = (int) Math.round(X), z = (int) Math.round(Z);
            int sx = (int) Math.signum(nx), sz = (int) Math.signum(nz);
            double t = 0;
            boolean onMain = true;
            while (true) {
                var owner = core(x, z);
                if (owner == null || t > 128) {
                    clippedTotal = true;
                    clippedMain |= onMain;
                    break;
                }
                int ground = owner.ground(x, z);
                var combined = owner.column(x,z);
                if (!wet(combined)) break;
                if (onMain) onMain = combined.halfWidth() > 0 && wet(main.get(atlas.key(x, z)).column(x, z, ground));
                double tx = sx == 0 ? Double.POSITIVE_INFINITY : (x + .5 * sx - X) / nx;
                double tz = sz == 0 ? Double.POSITIVE_INFINITY : (z + .5 * sz - Z) / nz;
                double end = Math.min(tx, tz);
                if (onMain) mainWidth += end - t;
                total += end - t;
                if (tx <= tz) x += sx;
                if (tz <= tx) z += sz;
                t = end;
            }
        }
        int x = (int) Math.round(X), z = (int) Math.round(Z);
        var owner = core(x, z);
        var sample = owner.plan().sample(x, z, owner.ground(x, z));
        var c = owner.column(x,z);
        int depth = wet(c) ? c.waterY() - c.groundY() : 0;
        var v = c.halfWidth() == 0 ? new Velocity(0,0) : flow(sample,depth);
        return new Section(distance, X, Z, leg.width(distance), mainWidth, total, clippedMain, clippedTotal,
                c.waterY(), depth, Math.hypot(v.x, v.z) / 127, Flow.confinement(sample));
    }

    private Map<String, Object> survey(Run run, int scale) {
        int span = atlas.span(), duplicates = 0;
        var route = new HashSet<>(run.route);
        for (var tile : run.order) {
            int x = tile.x * span, z = tile.z * span;
            var key = atlas.key(x, z);
            var plan = atlas.request(key).join().plan();
            var selected = new ArrayList<Segment>();
            for (var s : plan.segments()) {
                var curve = plan.path(s);
                var old = paths.putIfAbsent(s, curve);
                if (old != null) {
                    if (!old.equals(curve)) throw new AssertionError("overlapping curves disagree");
                    duplicates++;
                }
                if (route.contains(new Edge(s.source(), s.target()))) selected.add(s);
            }
            // Retain overlap in the main corridor, excluding tributary-only water.
            main.put(key, SurfaceRiverPlan.region(x, z, span, scale, selected, paths, 0, 0));
        }
        if (scale == run.checkScale) for (var saved : run.samples) {
            var owner = core(saved.x, saved.z);
            var s = owner.plan().sample(saved.x, saved.z, owner.ground(saved.x, saved.z));
            var v = flow(s, saved.water - saved.bed);
            if (s.column().groundY() != saved.bed || s.column().waterY() != saved.water
                    || v.x / 127. != saved.vx || v.z / 127. != saved.vz)
                throw new AssertionError("saved bed, water or current mismatch at " + saved);
        }
        var index = new HashMap<Edge, Segment>();
        for (var s : paths.keySet()) index.put(new Edge(s.source(), s.target()), s);
        for (var edge : run.route) {
            var seg = Objects.requireNonNull(index.get(edge), "missing frozen edge " + edge);
            trace(seg, paths.get(seg));
        }
        var sections = new ArrayList<Section>();
        int i = 0;
        for (int d = 0; d < length; d += scale) {
            while (i + 1 < legs.size() && d >= legs.get(i).end) i++;
            sections.add(section(legs.get(i), d));
        }
        sections.add(section(legs.getLast(), length));
        return Map.of("plan", paths.keySet(), "curves", paths.values(), "sharedCurves", duplicates,
                "order", run.order, "tileSize", span, "centers", centers, "sections", sections);
    }

    public static void main(String[] args) throws Exception {
        var gson = new Gson();
        Run run = gson.fromJson(Files.readString(Path.of(args[0])), Run.class);
        int scale = Integer.parseInt(args[1]);
        var settings = new SurfaceRiverTiles.Settings(run.seed, scale, run.profile, run.resolution, run.naturalProfile);
        var tiles = new SurfaceRiverTiles(Path.of(args[2]), settings, (x,z,n,s,m,w) -> {
            throw new AssertionError("attempt to generate missing input at " + x + ", " + z);
        }, false);
        try (var atlas = new SurfaceRiverAtlas(tiles, HeightConverter::convertToMinecraftHeight);
             var out = Files.newBufferedWriter(Path.of(args[3]))) {
            gson.toJson(new WidthReview(atlas).survey(run, scale), out);
        }
    }
}
