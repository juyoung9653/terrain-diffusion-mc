package com.github.xandergos.terraindiffusionmc.world.river;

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

    public static void main(String[] args) {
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
