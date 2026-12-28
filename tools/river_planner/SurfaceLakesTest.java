package com.github.xandergos.terraindiffusionmc.world.river;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.function.IntBinaryOperator;

public final class SurfaceLakesTest {
    static final IntBinaryOperator BOWL = (x, z) -> {
        int radius = Math.max(Math.abs(x + 1), Math.abs(z));
        // Perched depression centered at (-1, 0). Single outlet over a 180 m sill.
        if (z == 0 && x >= 7) return 180 - (x - 7);
        return radius <= 12 ? 120 + radius * radius : 264 - 6 * (radius - 12);
    };

    private static InfiniteRiverPlanner.Terrain terrain(IntBinaryOperator ground, double rainfall) {
        return new InfiniteRiverPlanner.Terrain() {
            public int meters(int x, int z) { return ground.applyAsInt(x, z); }
            public double runoff(int x, int z) { return .6 + .4 * rainfall; }
        };
    }

    private static void budget(SurfaceLakes.Lake l) {
        assert l.catchment() >= l.area() && l.storage() > 0 && l.recharge() > 0;
        assert l.outflow() >= 0 && l.sillMeters() >= l.stageMeters();
        assert Math.abs(l.runoff() + l.rain() - l.evaporation() - l.recharge() - l.outflow()) < 1e-7 : l;
    }

    private static InfiniteRiverPlanner.Terrain corners(int a, int b, int shoulder) {
        return terrain((x,z) -> {
            if (x >= -5 && x < 0 && z >= -5 && z < 0) return a;
            if (x >= 0 && x < 4 && z >= 0 && z < 4) return b;
            if (x == -1 && z == 0) return shoulder;
            if (x == 3 && z >= 4) return 180 - (z-4);
            return 260;
        }, 1.8);
    }

    private record Point(int x, int z) {}

    // Use the actual atlas interpolation, including negative coordinates. At
    // scale 2 the native shoulder passes but its east edge touches only diagonally.
    private static void projected(int scale, boolean shallow) {
        var ground = shallow ? corners(174,179,180+29/scale) : corners(120,125,181);
        short[] grid = new short[34*34];
        for (int z=0; z<34; z++) for (int x=0; x<34; x++)
            grid[z*34+x] = (short) ground.meters(x-17,z-17);
        IntBinaryOperator bed = (x,z) -> 62 + (int) (SurfaceRiverTerrain.interpolate(
                grid,-17,-17,34,x,z,scale) / (30f/scale));
        var legacy = SurfaceLakes.plan(-16,-16,32,scale,ground,true);
        var joined = SurfaceLakes.plan(-16,-16,32,scale,ground,true,true);
        assert joined.lakes().equals(legacy.lakes()) && joined.lakes().size()==1;
        var lake = joined.lakes().getFirst();
        assert lake.area()==41 && lake.waterY()==62+6*scale;
        int water = lake.waterY(), cuts=0, oldSize=0;
        var wet = new HashSet<Point>();
        for (int ox : new int[]{-16,0}) for (int oz : new int[]{-16,0}) {
            var split = SurfaceLakes.plan(ox,oz,16,scale,ground,true,true);
            for (int z=oz*scale; z<(oz+16)*scale; z++) for (int x=ox*scale; x<(ox+16)*scale; x++) {
                int y = bed.applyAsInt(x,z), level = joined.surface(x,z,y);
                assert level==split.surface(x,z,y) : "split shore at "+x+","+z;
                if (legacy.surface(x,z,y)>0) {
                    oldSize++;
                    assert level==water;
                }
                if (level<=0) continue;
                assert level==water && joined.touchesChunk(x>>4,z>>4);
                wet.add(new Point(x,z));
                if (y>water) {
                    cuts++;
                    assert x==0 && z==0 && y==water+1 && joined.surface(x,z,y+1)<0;
                }
            }
        }
        assert joined.surface(lake.spillX(),lake.spillZ(),bed.applyAsInt(lake.spillX(),lake.spillZ()))==-water;
        assert cuts==(shallow && scale==2 ? 1 : 0);
        if (shallow && scale==2) {
            assert oldSize==106 && wet.size()==108;
            assert wet.contains(new Point(-1,0)) && wet.contains(new Point(0,1)) && wet.contains(new Point(0,0));
            assert !wet.contains(new Point(-1,1)) && !wet.contains(new Point(0,-1));
        }
        var remaining = new HashSet<>(wet);
        var queue = new ArrayDeque<Point>();
        var center = new Point(lake.x(),lake.z());
        assert remaining.contains(center);
        remaining.remove(center);
        queue.add(center);
        while (!queue.isEmpty()) {
            Point p = queue.remove();
            for (var q : List.of(new Point(p.x-1,p.z),new Point(p.x+1,p.z),
                                 new Point(p.x,p.z-1),new Point(p.x,p.z+1))) {
                if (remaining.remove(q)) queue.add(q);
                if (!wet.contains(q)) assert joined.surface(q.x,q.z,bed.applyAsInt(q.x,q.z))==-water;
            }
        }
        assert remaining.isEmpty() : "disconnected lake at scale "+scale;
    }

    public static void main(String[] args) {
        // Two native depressions touch only at a corner. Keep their physical
        // budget but join their projected water at a one-block shoulder.
        for (int scale = 1; scale <= 6; scale++) {
            projected(scale, false);
            projected(scale, true);
            var corner = corners(120,125,181);
            var old = SurfaceLakes.plan(-16,-16,32,scale,corner,true);
            var joined = SurfaceLakes.plan(-16,-16,32,scale,corner,true,true);
            assert !old.lakes().isEmpty() && old.lakes().equals(joined.lakes()) : old.lakes();
            assert old.surface(-1,0,62 + 6*scale) <= 0;
            assert joined.surface(-1,0,62 + 6*scale) == 62 + 6*scale;
            assert joined.surface(0,-1,62 + 6*scale) <= 0;
            assert joined.surface(3*scale,4*scale,62 + 6*scale) <= 0;
            for (int x : new int[]{-16,0}) for (int z : new int[]{-16,0}) {
                var split = SurfaceLakes.plan(x,z,16,scale,corner,true,true);
                for (int r=z*scale; r<(z+16)*scale; r++) for (int c=x*scale; c<(x+16)*scale; c++)
                    assert split.surface(c,r,62 + 6*scale) == joined.surface(c,r,62 + 6*scale);
            }
        }
        // Feed a single convergent tributary down the north side of the test basin.
        var inlet = terrain((x,z) -> z < -7 && z >= -26 && Math.abs(x) <= 15
                ? 182 + (-8 - z) * 4 + 14 * Math.abs(x) : BOWL.applyAsInt(x,z), 1.8);
        for (int s : new int[]{1, 3, 6}) {
            var prior = SurfaceLakes.plan(-32,-32,64,s,inlet);
            var delta = SurfaceLakes.plan(-32,-32,64,s,inlet,true);
            assert prior.lakes().equals(delta.lakes()) && !delta.lakes().isEmpty();
            assert prior.delta(0,-7*s) == 0 && delta.delta(0,-7*s) >= 65;
            assert delta.delta(0,-7*s) > delta.delta(0,-3*s) && delta.delta(0,-3*s) >= 24;
            assert delta.delta(0,6*s) == 0;
            assert delta.deltaBed(0,-7*s,61,63) == 62 && delta.deltaBed(0,-7*s,62,63) == 62;
            assert delta.deltaBed(0,-7*s,1,63) == 1;
            for (int origin : new int[]{-32,0}) {
                var split = SurfaceLakes.plan(origin,-32,32,s,inlet,true);
                for (int z=-16; z<0; z++) for (int x=origin; x<origin+32; x++)
                    assert delta.delta(x*s,z*s) == split.delta(x*s,z*s);
            }
        }
        assert SurfaceRiverChannel.bendWidth(8,1,1,1) < 0;
        assert SurfaceRiverChannel.bendWidth(8,1,1,-1) > 0;
        assert SurfaceRiverChannel.bendWidth(8,1,1,0) == 1;
        var wet = terrain(BOWL, 1.8);
        for (int scale = 1; scale <= 6; scale++) {
            var full = SurfaceLakes.plan(-32, -32, 64, scale, wet);
            var current = SurfaceLakes.plan(-32, -32, 64, scale, wet, true, true);
            assert full.lakes().equals(current.lakes()) && current.surface(0, 0, 62) == 62 + 6*scale;
            assert full.lakes().size() == 1 : full.lakes();
            var lake = full.lakes().getFirst();
            budget(lake);
            assert lake.spillX() == 7 * scale + scale / 2 && lake.spillZ() == scale / 2 : lake;
            assert lake.stageMeters() == 180 && lake.waterY() == 62 + 6 * scale;
            assert lake.outflow() > 0 && lake.area() == 225 : lake;
            assert full.rechargedDepth(-1, 0, 25) == 1.5f;
            assert full.rechargedDepth(-24 * scale, 0, 25) == 25;
            int owners = 0, water = 0;
            for (int z0 = -32; z0 <= 0; z0 += 32) for (int x0 = -32; x0 <= 0; x0 += 32) {
                var part = SurfaceLakes.plan(x0, z0, 32, scale, wet);
                owners += part.lakes().size();
                assert part.lakes().stream().allMatch(lake::equals);
                for (int z = z0 * scale; z < (z0 + 32) * scale; z++)
                    for (int x = x0 * scale; x < (x0 + 32) * scale; x++) {
                        int ground = 62 + wet.meters(Math.floorDiv(x, scale), Math.floorDiv(z, scale)) * scale / 30;
                        int level = part.surface(x, z, ground);
                        assert level == full.surface(x, z, ground) : "lake seam at " + x + " / " + z;
                        assert part.rechargedDepth(x, z, 18) == full.rechargedDepth(x, z, 18);
                        assert part.backwater(x, z) == full.backwater(x, z);
                        assert level == 0 || part.touchesChunk(x >> 4, z >> 4);
                        if (level > 0) {
                            assert level == lake.waterY();
                            water++;
                        }
                    }
            }
            assert owners == 1 && water == lake.area() * scale * scale;
        }
        var reduced = SurfaceLakes.plan(-32, -32, 64, 1, terrain(BOWL, .71));
        assert reduced.lakes().size() == 1;
        var low = reduced.lakes().getFirst();
        budget(low);
        assert low.stageMeters() < low.sillMeters() && low.outflow() == 0 && low.area() < 225 : low;
        assert SurfaceLakes.plan(-32, -32, 64, 1, terrain(BOWL, .1)).lakes().isEmpty();
        assert SurfaceLakes.plan(-32, -32, 64, 1, terrain((x,z) -> 300 + x, 2)).lakes().isEmpty();
        assert SurfaceLakes.plan(-32, -32, 64, 1, terrain((x,z) -> -5, 2)).lakes().isEmpty();
        assert SurfaceLakes.plan(-32, -32, 64, 1, terrain((x,z) ->
                z == 0 && x >= 0 ? 119 - x : BOWL.applyAsInt(x, z), 2)).lakes().isEmpty();
        // A 15 m hollow between two heights both mapping to Y=66 cannot hold a block.
        assert SurfaceLakes.plan(-32, -32, 64, 1,
                terrain((x,z) -> 120 + Math.floorDiv(BOWL.applyAsInt(x, z) - 120, 4), 2)).lakes().isEmpty();
        // The edge of the bounded search must never double as an artificial sill.
        assert SurfaceLakes.plan(-32, -32, 64, 1,
                terrain((x,z) -> 120 + Math.max(Math.abs(x), 12 * Math.abs(z)), 2)).lakes().isEmpty();
        assert SurfaceLakes.EMPTY.rechargedDepth(0, 0, 10) == 10;
        System.out.println("SurfaceLakesTest PASS: spill / drawdown / dry / open / recharge / identical seams at scales 1..6");
    }
}
