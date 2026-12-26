import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverPlan;
import java.util.Arrays;
import java.util.HashMap;

/** Standalone JDK test. Timings exclude terrain sampling, Minecraft and block placement. */
public final class SurfaceRiverPlanTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static int valley(int x, int z, int size) {
        int coast = size * 3 / 8;
        return z >= coast && Math.abs(x) < 12 ? 60 : 63 + Math.max(0, Math.floorDiv(coast - z, 96)) + Math.abs(x) / 10;
    }

    private static double[] terrain(int size, int step) {
        int n = size / step + 1;
        double[] heights = new double[n * n];
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++)
            heights[z * n + x] = valley(x * step - size / 2, z * step - size / 2, size);
        return heights;
    }

    private static void verify(int size, int spacing) {
        double[] ground = terrain(size, spacing);
        long start = System.nanoTime();
        RiverGeometry.GroundSampler detail = (x, z) -> valley(x, z, size);
        var plan = SurfaceRiverPlan.build(-size / 2, -size / 2, size, spacing, ground, null, detail);
        long elapsed = System.nanoTime() - start;
        var bySource = new HashMap<Integer, RiverGeometry.Segment>();
        int mouths = 0;
        for (var s : plan.segments()) {
            check(bySource.put(s.source(), s) == null, "unexpected split");
            check(s.water1() >= s.water2() && s.water2() >= 62, "uphill or submerged water");
            double span = Math.hypot(s.x2() - s.x1(), s.z2() - s.z1());
            check(s.width1() >= 2 && s.width2() <= 18 && s.width2() >= s.width1(), "half width");
            check(s.width2() - s.width1() <= span * .012 + 1e-8, "abrupt width growth");
        }
        for (var s : plan.segments()) {
            var next = bySource.get(s.target());
            if (next == null) {
                check(s.water2() == 62 && ground[s.target()] <= 62, "lost outlet");
                mouths++;
            } else {
                check(next.water1() == s.water2() && next.width1() >= s.width2(), "junction");
            }
        }
        check(mouths > 0 && plan.longestMainstem() > size / 2., "missing valley trunk");
        int maxDrop = 0, previous = -1;
        long raster = System.nanoTime();
        // Sweep both signs of the world origin, chunk boundaries and the old 2048-block seam.
        for (int z = -size / 4; z <= size * 3 / 8; z++) {
            int y = valley(0, z, size);
            var sample = plan.sample(0, z, y);
            var column = sample.column();
            check(plan.touchesChunk(0, z >> 4), "missing chunk at z=" + z);
            check(column.active() && column.waterY() > column.groundY(), "dry axis at z=" + z);
            check(column.groundY() >= y - 16 && column.sealY() < column.groundY(), "excavation");
            check(Math.abs(Math.hypot(sample.downstreamX(), sample.downstreamZ()) - 1) < 1e-8,
                    "direction not normalized");
            check(sample.slope() >= 0 && Math.abs(sample.normalizedOffset()) <= 1, "hydraulics");
            if (previous != -1) {
                check(previous >= column.waterY(), "rising axis");
                maxDrop = Math.max(maxDrop, previous - column.waterY());
            }
            previous = column.waterY();
        }
        long rasterNanos = System.nanoTime() - raster;
        check(maxDrop <= 1 && previous == 62, "axis ends above sea or has a cliff");
        check(!plan.column(0, 0, 300).active() && !plan.column(0, 0, -40).active(), "unsafe cliff");
        check(!plan.column(size, size, 80).active(), "outside world window");
        var copy = SurfaceRiverPlan.build(-size / 2, -size / 2, size, spacing, ground, null, detail);
        check(plan.segments().equals(copy.segments()), "non-repeatable route");
        Arrays.fill(ground, 0);
        check(copy.column(0, 0, valley(0, 0, size)).equals(plan.column(0, 0, valley(0, 0, size))),
                "retained mutable heights");
        System.out.printf("size=%d spacing=%d samples=%d segments=%d longest=%.1f planMs=%.2f axisMs=%.2f%n",
                size, spacing, ground.length, plan.segments().size(), plan.longestMainstem(),
                elapsed / 1.e6, rasterNanos / 1.e6);
    }

    private static int basin(int x, int z) {
        return z >= 448 ? 60 : 64 + (448 - z) / 64 + Math.abs(x) / 12;
    }

    private static int scaledGround(int x, int z, int scale) {
        int y = basin(Math.floorDiv(x, scale), Math.floorDiv(z, scale));
        return y < 62 ? y : 62 + (y - 62) * scale;
    }

    private static SurfaceRiverPlan scaled(int scale, double runoff) {
        int side = 33;
        double[] heights = new double[side * side];
        double[] weights = new double[heights.length];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = basin(i % side * 32 - 512, i / side * 32 - 512);
            weights[i] = runoff;
        }
        return SurfaceRiverPlan.buildScaled(-512 * scale, -512 * scale, 1024, 32, heights, null,
                (x, z) -> basin(Math.floorDiv(x, scale), Math.floorDiv(z, scale)),
                scale, (x, z) -> scaledGround(x, z, scale), runoff == 0 ? null : weights);
    }

    private static void verifyScaling() {
        var unit = scaled(1, 0);
        check(!unit.segments().isEmpty(), "empty native plan");
        check(unit.segments().equals(scaled(1, 1).segments()), "unit runoff changed default routing");
        var dry = scaled(1, .6);
        var wet = scaled(1, 1.4);
        check(dry.longestMainstem() < wet.longestMainstem(), "wet headwaters did not extend upstream");
        check(dry.segments().stream().mapToDouble(RiverGeometry.Segment::width2).max().orElseThrow()
                < wet.segments().stream().mapToDouble(RiverGeometry.Segment::width2).max().orElseThrow(),
                "runoff did not change width");
        for (int scale = 1; scale <= 6; scale++) {
            var plan = scale == 1 ? unit : scaled(scale, 0);
            check(unit.segments().size() == plan.segments().size(), "scale changed drainage");
            check(Math.abs(unit.longestMainstem() * scale - plan.longestMainstem()) < 1e-6, "grid length");
            check(Math.abs(unit.longestCenterline() * scale - plan.longestCenterline()) < 1e-6, "curve length");
            var channels = new HashMap<Integer, RiverGeometry.Segment>();
            for (var s : plan.segments()) channels.put(s.source(), s);
            boolean bend = false;
            for (var base : unit.segments()) {
                var s = channels.get(base.source());
                check(s != null && s.target() == base.target(), "scale changed outlet");
                var path = plan.path(s);
                var reference = unit.path(base);
                check(path.size() == reference.size(), "scale resampled centreline");
                var next = channels.get(s.target());
                check(next == null ? s.water2() == 62 : s.water2() == next.water1()
                        && s.x2() == next.x1() && s.z2() == next.z1(), "junction seam");
                int previousY = s.water1();
                for (int i = 1; i < path.size(); i++) {
                    var a = path.get(i - 1);
                    var b = path.get(i);
                    check(b.x() == reference.get(i).x() * scale && b.z() == reference.get(i).z() * scale,
                            "scale moved bend");
                    int steps = (int) Math.ceil(Math.hypot(b.x() - a.x(), b.z() - a.z()) * 3);
                    for (int k = 0; k <= steps; k++) {
                        int x = (int) Math.round(a.x() + (b.x() - a.x()) * k / steps);
                        int z = (int) Math.round(a.z() + (b.z() - a.z()) * k / steps);
                        var q = plan.sample(x, z, scaledGround(x, z, scale));
                        check(q.scale() == scale && Math.abs(q.bend()) <= 1, "missing hydraulic profile");
                        bend |= Math.abs(q.bend()) > .05;
                        var c = q.column();
                        check(c.active() && c.waterY() > c.groundY(), "dry centreline");
                        check(previousY >= c.waterY() && previousY - c.waterY() <= 1, "reversed or stepped grade");
                        previousY = c.waterY();
                    }
                }
            }
            check(bend, "straightened river");
        }
    }

    public static void main(String[] args) {
        verify(2048, 16);
        verify(4096, 32);
        verify(8192, 64);
        verifyScaling();
        double[] ground = terrain(2048, 32);
        var inland = SurfaceRiverPlan.build(-1024, -1024, 2048, 32, ground, new boolean[ground.length]);
        check(inland.segments().isEmpty(), "an unconfirmed outlet leaked into the window");
        var blocked = SurfaceRiverPlan.build(-1024, -1024, 2048, 32, ground, null,
                (x, z) -> z == 17 ? 300 : valley(x, z, 2048));
        check(!blocked.segments().isEmpty(), "pruning destroyed lower reaches");
        check(blocked.segments().stream().noneMatch(s -> s.z1() < 17), "unsampled ridge left an isolated upstream arm");
        boolean[] mask = new boolean[ground.length];
        for (int i = 0; i < ground.length; i++) mask[i] = ground[i] <= 62;
        Arrays.fill(ground, ground.length - 65, ground.length, 90);
        check(SurfaceRiverPlan.build(-1024, -1024, 2048, 32, ground, null).segments().isEmpty(),
                "isolated inland low treated as ocean");
        check(!SurfaceRiverPlan.build(-1024, -1024, 2048, 32, ground, mask).segments().isEmpty(),
                "explicit ocean ignored");
        Arrays.fill(ground, 160);
        Arrays.fill(ground, ground.length - 65, ground.length, 58);
        check(SurfaceRiverPlan.build(-1024, -1024, 2048, 32, ground, null).segments().isEmpty(),
                "cliff routed as an ordinary channel");
        System.out.println("SurfaceRiverPlanTest: OK");
    }
}
