import com.github.xandergos.terraindiffusionmc.world.river.InfiniteRiverPlanner;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Segment;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverPlan;
import java.util.HashMap;
import java.util.Map;

/** Standalone deterministic drainage checks. No live world, models or disk caches. */
public final class InfiniteRiverPlannerTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Valley(double rainfall, boolean coast) implements InfiniteRiverPlanner.Terrain {
        @Override public int meters(int x, int z) {
            if (coast && Math.abs(x) >= 320) return -20;
            return 2400 - Math.floorDiv(coast ? Math.abs(z) : z, 8) + 2 * Math.abs(x);
        }
        @Override public double runoff(int x, int z) { return rainfall; }
    }

    private static Map<Integer, Segment> edges(SurfaceRiverPlan plan) {
        var map = new HashMap<Integer, Segment>();
        for (var s : plan.segments()) {
            check(map.put(s.source(), s) == null, "duplicate edge");
            check(s.water1() >= s.water2(), "river climbed");
        }
        return map;
    }

    private static void compare(SurfaceRiverPlan reference, SurfaceRiverPlan part) {
        var complete = edges(reference);
        check(!part.segments().isEmpty(), "no real crossing in fixture");
        for (var s : part.segments()) {
            check(s.equals(complete.get(s.source())), "order-dependent segment " + s);
            check(part.path(s).equals(reference.path(s)), "order-dependent curve");
        }
    }

    private static void seams(int scale, int step) {
        seams(scale, step, 4);
    }

    private static void seams(int scale, int step, int version) {
        var v = new Valley(1, false);
        var south = InfiniteRiverPlanner.build(-256, -512, 512, step, scale, v, version, 43);
        var north = InfiniteRiverPlanner.build(-256, -1024, 512, step, scale, v, version, 43);
        var both = InfiniteRiverPlanner.build(-512, -1024, 1024, step, scale, v, version, 43);
        compare(both, south);
        compare(both, north);
        compare(south, InfiniteRiverPlanner.build(-256, -512, 512, step, scale, v, version, 43));
        int wet = 0;
        for (int z = -512 * scale - 1; z <= -512 * scale; z++) for (int x = -256 * scale; x < 256 * scale; x++) {
            int y = 62 + v.meters(Math.floorDiv(x, scale), Math.floorDiv(z, scale)) * scale / 30;
            var q = (z < -512 * scale ? north : south).sample(x, z, y);
            check(both.sample(x, z, y).equals(q), "chunk boundary mismatch");
            if (q.column().waterY() > 62) wet++;
        }
        check(wet >= 6, "dry boundary");
    }

    private static void chain() {
        var v = new Valley(1, false);
        Segment previous = null;
        int count = 0;
        for (int region = -6; region < 6; region++) {
            int z0 = region * 1024;
            var p = InfiniteRiverPlanner.build(-512, z0, 1024, 32, 1, v);
            var graph = edges(p);
            for (int z = z0; z < z0 + 1024; z += 32) {
                var s = graph.get((z / 32) << 16);
                check(s != null && s.target() == ((z / 32 + 1) << 16), "interrupted channel at " + z);
                if (previous != null) check(previous.x2() == s.x1() && previous.z2() == s.z1()
                        && previous.water2() == s.water1() && previous.width2() == s.width1(), "trunk seam");
                previous = s;
                count++;
            }
        }
        check(count * 32 == 12288, "shortened trunk");
    }

    private static void climate() {
        int[] start = new int[2];
        double[] width = new double[2];
        for (int k = 0; k < 2; k++) {
            var p = InfiniteRiverPlanner.build(-256, 0, 512, 32, 1, new Valley(k == 0 ? .6 : 1.4, true));
            start[k] = p.segments().stream().filter(s -> s.z1() >= 0 && Math.abs(s.x1()) < 15)
                    .mapToInt(Segment::z1).min().orElseThrow();
            width[k] = p.segments().stream().mapToDouble(Segment::width1).max().orElseThrow();
        }
        System.out.printf("dry/wet source=%d/%d fullWidth=%.2f/%.2f%n", start[0], start[1], 2 * width[0], 2 * width[1]);
        check(start[1] < start[0] && width[1] > width[0], "rainfall did not affect spring and width");
    }

    // Two wet valleys meet at (0, 0). Downstream, ridges at x=+/-128 divert
    // lateral runoff away from the trunk, and the fork leaves the lookup radius.
    private static final class Fork implements InfiniteRiverPlanner.Terrain {
        @Override public int meters(int x, int z) {
            int base = 160 - Math.floorDiv(z, 8);
            if (z <= 0) return base + 2 * Math.abs(Math.abs(x) + z);
            if (Math.abs(x) > 128) return base + Math.max(0, 512 - 2 * Math.abs(x));
            return base + 2 * Math.abs(x);
        }
        @Override public double runoff(int x, int z) { return z < 0 ? 1.4 : .6; }
    }

    private static void confluence() {
        var terrain = new Fork();
        var old = edges(InfiniteRiverPlanner.build(-512, -256, 1024, 32, 1, terrain, false));
        check(old.values().stream().anyMatch(s -> s.target() == 0
                && 2 * (old.get(0).width1() - s.width2()) > .7), "missing legacy junction jump");
        check(2 * old.get(16 << 16).width1() < 5.5, "legacy drainage changed");
        for (int scale = 1; scale <= 6; scale++) {
            var plan = InfiniteRiverPlanner.build(-512, -256, 1024, 32, scale, terrain);
            var graph = edges(plan);
            var fork = graph.get(0);
            int feeders = 0;
            for (var s : graph.values()) if (s.target() == 0) {
                feeders++;
                check(s.width2() == fork.width1() && s.water2() == fork.water1(), "junction step");
                check(2 * Math.abs(s.width2() - s.width1()) < .6 * Math.sqrt(scale), "feeder flared");
            }
            check(feeders == 2, "missing tributary");
            for (int j = 0; j < 16; j++) {
                var s = graph.get(j << 16);
                check(s.target() == (j + 1) << 16 && s.width2() == graph.get(s.target()).width1(),
                        "broken reach below fork");
                check(2 * Math.abs(s.width2() - s.width1()) < 1.05 * Math.sqrt(scale),
                        "abrupt change as upstream cells leave the lookup radius");
            }
            double settled = 2 * graph.get(16 << 16).width1();
            check(settled > 4 + 3.4 * Math.sqrt(scale) && settled < 2 * fork.width1(),
                    "trunk lost its flow or retained peak width");
            if (scale == 6) compare(plan, InfiniteRiverPlanner.build(-256, 0, 512, 32, scale, terrain));
        }
    }

    // A valley leaves the coarse centreline for three cells, then rejoins it.
    // The intervening wall is invisible at every routing node and cross-section.
    private record NarrowValley(boolean blocked) implements InfiniteRiverPlanner.Terrain {
        public int meters(int x, int z) {
            int offset = Math.clamp(Math.min(z, 128 - z), 0, 32) * 3 / 8;
            int floor = 1000 - (z < 0 ? 2 * z : z);
            return floor + 13 * Math.abs(x - offset) + (blocked && z == 49 ? 240 : 0);
        }
        public double runoff(int x, int z) { return 1.2; }
    }

    private static void narrowOutlet() {
        var valley = new NarrowValley(false);
        var legacy = edges(InfiniteRiverPlanner.build(-512, -512, 1024, 32, 1, valley, 7, 43));
        check(legacy.get(-1 << 16).target() == 0 && !legacy.containsKey(0), "missing coarse-grid sink");
        for (int scale : new int[]{1, 6}) {
            var full = InfiniteRiverPlanner.build(-512, -512, 1024, 32, scale, valley, 8, 43);
            compare(full, InfiniteRiverPlanner.build(-256, 0, 512, 32, scale, valley, 8, 43));
            compare(full, InfiniteRiverPlanner.build(-256, -512, 512, 32, scale, valley, 8, 43));
            var graph = edges(full);
            for (int z = 0; z <= 4; z++) {
                var s = graph.get(z << 16);
                check(s != null && s.target() == (z + 1) << 16, "incomplete escape at " + z);
                if (z > 0 && z < 4) check(s.x1() == 12 * scale, "missed the narrow valley floor");
                check(graph.get((z - 1) << 16).water2() == s.water1(), "outlet water step");
            }
            var closed = edges(InfiniteRiverPlanner.build(-512, -512, 1024, 32, scale,
                    new NarrowValley(true), 8, 43));
            check(closed.get(-1 << 16).target() == 0 && !closed.containsKey(0), "breached a closed basin");
        }
    }

    private static void mouth() {
        var terrain = new InfiniteRiverPlanner.Terrain() {
            public int meters(int x, int z) {
                return z >= 160 ? -50 : Math.max(0, (160 - z) / 4) + 2 * Math.abs(x);
            }
            public double runoff(int x, int z) { return 1.4; }
        };
        for (int scale : new int[]{1, 6}) {
            var old = InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, terrain, 4, 11);
            var next = InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, terrain, 5, 11);
            var naturalMouth = InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, terrain, 6, 11);
            compare(next, naturalMouth);
            compare(next, InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, terrain, 7, 11));
            var original = edges(old);
            var widened = edges(next);
            check(original.keySet().equals(widened.keySet()), "mouth changed the river network");
            boolean widening = false;
            for (var s : next.segments()) {
                var base = original.get(s.source());
                check(s.target() == base.target() && s.water1() == base.water1() && s.water2() == base.water2(),
                        "mouth changed the water grade");
                var path = next.path(s);
                var originalPath = old.path(base);
                check(path.size() == originalPath.size(), "mouth changed the centreline sampling");
                for (int i = 0; i < path.size(); i++) {
                    var p = path.get(i);
                    var prior = originalPath.get(i);
                    double extra = p.width() - prior.width();
                    check(p.x() == prior.x() && p.z() == prior.z() && p.water() == prior.water(),
                            "mouth moved a bend");
                    check(extra >= -1e-9 && extra <= 2.25 * Math.sqrt(scale) + 1e-9, "excessive mouth width");
                    if (p.z() / scale < 64) check(extra == 0, "upstream got a coastal width");
                    widening |= extra > .5;
                }
            }
            check(widening, "confirmed ocean outlet stayed narrow");
        }
    }

    public static void main(String[] args) {
        climate();
        confluence();
        chain();
        for (int k = 1; k <= 6; k++) seams(k, 32);
        seams(1, 16);
        seams(1, 64);
        seams(1, 32, 5);
        seams(6, 32, 5);
        seams(1, 32, 6);
        seams(6, 32, 6);
        seams(1, 32, 7);
        seams(6, 32, 7);
        seams(1, 16, 8);
        seams(6, 64, 8);
        seams(1, 32, 9);
        seams(6, 32, 9);
        narrowOutlet();
        mouth();
        for (int slope : new int[]{0, 1}) {
            var p = InfiniteRiverPlanner.build(-512, -512, 512, 32, 1, new InfiniteRiverPlanner.Terrain() {
                public int meters(int x, int z) { return 5000 - z * slope; }
                public double runoff(int x, int z) { return 1; }
            });
            check(p.segments().isEmpty(), "parallel drainage lines on a plane");
        }
        System.out.println("InfiniteRiverPlannerTest: OK");
    }
}
