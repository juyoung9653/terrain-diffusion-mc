package com.github.xandergos.terraindiffusionmc.world.river;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;

/** Compare routing on the same native elevations and climate, without loading extra chunks. */
public final class SurfaceScaleAudit {
    private SurfaceScaleAudit() {}

    public record Row(int scale, int segments, double length, double maxWidth,
                      int sampled, int dry, int rises, int largestDrop) {}

    public static List<Row> measure(ServerLevel level) {
        var state = WorldSurfaceRiverState.state(level);
        var terrain = state.terrain();
        var s = terrain.settings;
        // This fixture has an interpolation apron around both sides of the native grid.
        if (s.scale() != 6 || s.originX() % 6 != 0 || s.originZ() % 6 != 0) return List.of();
        var rows = new ArrayList<Row>();
        var grid = terrain.routingGrid();
        var ocean = terrain.oceanMask();
        var runoff = terrain.runoff();
        for (int n = 1; n <= 6; n++) {
            final int scale = n;
            var plan = scale == 6 ? state.plan() : SurfaceRiverPlan.buildScaled(
                    s.originX()/6 * scale, s.originZ()/6 * scale, s.size(), s.spacing(), grid, ocean,
                    (x,z) -> terrain.unitGround(x,z,scale), scale, (x,z) -> terrain.ground(x,z,scale), runoff);
            if (plan.segments().size() != state.plan().segments().size()
                    || Math.abs(plan.longestCenterline()/scale - state.plan().longestCenterline()/6) > 1e-6)
                throw new AssertionError("different drainage at scale " + scale);
            int count = 0, dry = 0, rises = 0, drop = 0;
            double maxWidth = 0;
            for (int k = 0; k < plan.segments().size(); k++) {
                var seg = plan.segments().get(k);
                var ref = state.plan().segments().get(k);
                if (seg.source() != ref.source() || seg.target() != ref.target()
                        || seg.x1()*6 != ref.x1()*scale || seg.z1()*6 != ref.z1()*scale
                        || seg.x2()*6 != ref.x2()*scale || seg.z2()*6 != ref.z2()*scale)
                    throw new AssertionError("changed channel at scale " + scale + " " + seg);
                maxWidth = Math.max(maxWidth, 2*seg.width2());
                var path = plan.path(seg);
                int prevX = Integer.MIN_VALUE, prevZ = Integer.MIN_VALUE, previous = Integer.MAX_VALUE;
                for (int i = 1; i < path.size(); i++) {
                    var a = path.get(i-1);
                    var b = path.get(i);
                    int steps = Math.max(1, (int) Math.ceil(2 * Math.hypot(b.x()-a.x(), b.z()-a.z())));
                    for (int j = 0; j <= steps; j++) {
                        double f = (double) j / steps;
                        int x = (int) Math.round(a.x() + f*(b.x()-a.x()));
                        int z = (int) Math.round(a.z() + f*(b.z()-a.z()));
                        if (prevX == x && prevZ == z) continue;
                        prevX = x;
                        prevZ = z;
                        count++;
                        var c = plan.column(x, z, terrain.ground(x, z, scale));
                        if (!c.active() || c.groundY() >= c.waterY()) {
                            if (++dry <= 3) System.out.println("[TD-SURFACE] dry axis " + scale + " " + x + "," + z);
                            continue;
                        }
                        if (c.waterY() > previous && ++rises <= 3)
                            System.out.println("[TD-SURFACE] rising axis " + scale + " " + x + "," + z);
                        if (previous != Integer.MAX_VALUE) drop = Math.max(drop, previous - c.waterY());
                        previous = c.waterY();
                    }
                }
            }
            var row = new Row(scale, plan.segments().size(), plan.longestCenterline(), maxWidth,
                    count, dry, rises, drop);
            rows.add(row);
            System.out.println("[TD-SURFACE] projected " + row);
        }
        return rows;
    }
}
