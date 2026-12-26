package com.github.xandergos.terraindiffusionmc.world.river;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverHydraulics.Sediment;

/** A flat beach with the final routing point twenty blocks beyond the shoreline. */
public final class SurfaceRiverMouthTest {
    private static final InfiniteRiverPlanner.Terrain BEACH = new InfiniteRiverPlanner.Terrain() {
        public int meters(int x, int z) {
            return z >= 140 ? -1 : (140 - z) / 4 + 2 * Math.abs(x);
        }
        public double runoff(int x, int z) { return 1.4; }
    };

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void coast(int scale, int version) {
        var coast = SurfaceRiverMouth.locate(BEACH, 0, 160, 0, 128, scale, 1);
        check(coast != null && coast.z() == 139.5 * scale, "used grid endpoint instead of shoreline");
        check(SurfaceRiverMouth.locate(BEACH, 0, 128, 0, 96, scale, 1) == null, "inland mouth");
        var shortExit = SurfaceRiverMouth.locate(BEACH, 0, 140, 0, 108, scale, -1);
        check(shortExit.ground(0, 140 * scale, 0, 62, 61, 4) == 61, "cut beyond a short outlet");
        int near = (int) Math.round(coast.z() - 4 * coast.unit());
        check(coast.width(0, near, 1, 2) < coast.width(0, near, -1, 0), "parallel beach edges");
        int beach = (int) Math.floor(coast.z());
        int inlet = (int) Math.round(coast.z() - 14 * coast.unit());
        check(coast.opening(0, beach, -1) > coast.opening(0, inlet, -1) + 9 * coast.unit(),
                "cut bank meets the beach at a right angle");
        check(coast.opening(0, inlet, 1) > coast.opening(0, near, 1) + 3 * coast.unit(),
                "missing spit on the opposite bank");
        check(coast.opening(100, beach, -1) == 0, "reshaped a remote reach parallel to the beach");
        check(coast.ground(0, inlet, 0, 62, 62, 2) < coast.ground(0, beach, 0, 62, 62, 2)
                        && coast.ground(0, beach, -1, 62, 62, 2) < 61,
                "deep channel did not curve off the centreline");
        check(coast.ground(0, near, .65, 62, 62, 3) > coast.ground(0, near, -.65, 62, 62, 3),
                "missing shallow bar");
        check(coast.bank(0, near, 1, 2, 62, 66, 64) == 62, "raised lip at the waterline");
        var old = InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, BEACH, 7, 11);
        var next = InfiniteRiverPlanner.build(-512, -768, 1024, 32, scale, BEACH, version, 11);
        check(old.sample(0, 160 * scale, 61).mouth() == null, "V7 inherited coastal treatment");
        double incoming = SurfaceRiverHydraulics.speedV5(next.sample(0, 139 * scale, 62));
        double offshore = SurfaceRiverHydraulics.speedV5(next.sample(0, 160 * scale, 61));
        check(offshore > 0 && offshore < incoming * .25, "abrupt current at mouth");
        int preserved = 0;
        for (int z = 128 * scale; z <= 160 * scale; z++) {
            int original = z < 140 * scale ? 62 : 61;
            var center = next.sample(0, z, original);
            check(center.column().waterY() == 62 && center.column().groundY() < 62, "broken outlet at " + z);
            if (z < 150 * scale) continue;
            for (int x = -32; x <= 32; x++) {
                var sample = next.sample(x, z, original);
                if (!sample.column().active()) continue;
                check(sample.mouth() != null && sample.column().groundY() == original, "offshore trench");
                double packed = SurfaceRiverHydraulics.speedV5(sample) * 127;
                check(Math.round(packed * sample.downstreamX()) != 0 || Math.round(packed * sample.downstreamZ()) != 0,
                        "lost packed current");
                check(SurfaceRiverChannel.material(11, x, z, sample, 1, .2) == Sediment.ORIGINAL,
                        "river sediment painted over seabed");
                check(next.sample(x, z, 49).column().groundY() == 49, "filled a deep shelf");
                preserved++;
            }
        }
        check(preserved > 25, "missing ocean samples");
        if (version == 9) shelf(next, scale);
    }

    private static void shelf(SurfaceRiverPlan plan, int scale) {
        int fork = -1, last = -1, deep = 0, wet = 0;
        for (int z = 140 * scale; z < 150 * scale; z++) {
            int arms = 0;
            boolean previous = false;
            for (int x = -32; x <= 32; x++) {
                var s = plan.sample(x, z, 61);
                var c = s.column();
                boolean cut = c.groundY() < 61;
                if (cut && !previous) arms++;
                previous = cut;
                if (!c.active()) continue;
                wet++;
                check(c.waterY() == 62 && c.groundY() >= 60 && c.groundY() <= 61, "shelf depth");
                check(plan.sample(x, z, 60).column().groundY() == 60, "changed deeper seabed");
                var material = SurfaceRiverChannel.material(11, x, z, s, 62 - c.groundY(), .2);
                check(material == (cut ? Sediment.SAND : Sediment.ORIGINAL), "gravel trail on shelf");
                if (cut) deep++;
            }
            check(arms <= 2, "scattered holes");
            if (arms == 2) fork = z;
            if (arms > 0) {
                check(z == 140 * scale || z == last + 1, "detached scour");
                last = z;
            }
        }
        check(fork >= 140 * scale && last > fork, "missing unequal arms around shoal");
        check(last >= 140 * scale + 6 * Math.sqrt(scale) && last < 140 * scale + 10 * Math.sqrt(scale),
                "exit too short or offshore trench");
        check(deep * 2 < wet, "lost shallow bar");
    }

    private static void crossSlope(int direction) {
        var tilted = new InfiniteRiverPlanner.Terrain() {
            public int meters(int x, int z) {
                return direction * x < 140 ? 1 : z < 0 ? -6 : -1;
            }
            public double runoff(int x, int z) { return 1; }
        };
        int x = direction * 160;
        var coast = SurfaceRiverMouth.locate(tilted, x, 0, direction * 128, 0, 1, 1, 7);
        var narrow = SurfaceRiverMouth.locate(tilted, x, 0, direction * 128, 0, 1, 1, 4);
        var shortExit = SurfaceRiverMouth.locate(tilted, direction * 140, 0, direction * 108, 0, 1, 1, 7);
        check(shortExit.ground(direction * 140, 0, -.8, 62, 61, 4) == 61, "crossed terminal");
        check(coast.ground(direction * 148, -4 * direction, -.57, 62, 61, 3) == (direction > 0 ? 60 : 61),
                "ignored direction of seabed slope");
        check(narrow.ground(direction * 148, -2 * direction, -.5, 62, 61, 3) == 61, "narrow outlet overcut");
    }

    private static void approach(int scale) {
        double unit = Math.sqrt(scale);
        var broad = SurfaceRiverMouth.locate(BEACH, 0, 160, 0, 128, scale, 1, 8 * unit);
        var narrow = SurfaceRiverMouth.locate(BEACH, 0, 160, 0, 128, scale, 1, 4 * unit);
        int edge = (int) Math.round(19 * unit), beach = (int) Math.floor(broad.z());
        check(broad.opening(edge, beach, -1) > narrow.opening(edge, beach, -1), "identical beach openings");
        int flank = (int) Math.round(6 * unit);
        double min = Double.MAX_VALUE, max = 0;
        for (int i = 20; i <= 48; i++) {
            int z = (int) Math.round(broad.z() - i * unit);
            double left = broad.width(-flank, z, 1, unit, 11);
            double right = broad.width(flank, z, -1, 0, 11);
            check(Math.min(left, right) >= 0 && Math.max(left, right) <= SurfaceRiverChannel.MOUTH_WIDTH * unit,
                    "outside indexed mouth width");
            min = Math.min(min, left + right);
            max = Math.max(max, left + right);
        }
        check(max - min > unit, "parallel approach on a flat beach");
        int bend = (int) Math.round(broad.z() - 26 * unit);
        check(broad.ground(flank, bend, -.85, 62, 62, 2) == 61, "isolated pocket on widening shoulder");
    }

    public static void main(String[] args) {
        for (int version : new int[]{8, 9}) {
            coast(1, version);
            coast(6, version);
        }
        crossSlope(1);
        crossSlope(-1);
        approach(1);
        approach(6);
        System.out.println("Surface river mouth checks passed");
    }
}
