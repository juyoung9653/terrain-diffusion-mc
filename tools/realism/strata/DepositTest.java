package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.TerrainTrace;

import static com.github.xandergos.terraindiffusionmc.world.ecology.SlopeDeposits.*;

public final class DepositTest {
    private static final TerrainTrace FINE = new TerrainTrace(0, 1, 0, 0, 0, 1, 0);
    private static final TerrainTrace RUBBLE = new TerrainTrace(0, 1, 1, 1, 0, 1, 0);
    private static final TerrainTrace CUT = new TerrainTrace(1, 0, 0, 0, 0, 0, 0);

    private static void profiles() {
        var flat = new Sample(1, .5f, 15, 1.5f, .08f);
        var slope = new Sample(1, .5f, 15, 1.5f, .45f);
        var bare = soil(slope, CUT, 2, .8f, .5f);
        assert bare.depth() == 0;
        assert soil(flat, TerrainTrace.NONE, 3, .8f, .5f).depth() == 3;
        assert soil(flat, CUT, 3, .8f, .5f).depth() == 1;
        assert soil(flat, FINE, 3, .8f, .5f).equals(new Soil(6, Layer.KEEP, Layer.CLAY));
        var rubble = soil(flat, RUBBLE, 3, .8f, .5f);
        assert rubble.depth() == 4 && rubble.top() == Layer.GRAVEL;
        assert soil(flat, FINE, 0, .8f, .5f).depth() == 0;
        for (int depth = 0; depth <= 5; depth++) {
            for (int cut = 0; cut < 16; cut++) for (int load = 0; load < 16; load++) {
                var t = TerrainTrace.decode(cut | load << 4 | 7 << 8);
                int result = soil(flat, t, depth, .7f, .5f).depth();
                assert result >= 0 && result <= 6;
            }
        }
    }

    private static void apron() {
        short[][] tile = new short[32][32];
        for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++)
            tile[z][x] = (short) (1300 + 87 * Math.max(0, 13 - x) - x * 4);
        var near = CliffProfile.at(tile, 13, 15, 30, 1, true);
        var far = CliffProfile.at(tile, 17, 15, 30, 1, true);
        assert near.talus(.5f) && far.talus(.5f);
        assert near.runout() == 0 && far.runout() > .6f;
        float a = sorting(near, TerrainTrace.NONE, .4f), b = sorting(far, TerrainTrace.NONE, .4f);
        assert a < b && b < sorting(far, RUBBLE, .4f);
        var hill = new Hillslope(.13f, 0);
        var s = new Sample(14, .14f, 4, .72f, .13f);
        int nearBlocks = 0, farBlocks = 0, large = 0;
        for (int x = -128; x < 128; x++) for (int z = -128; z < 128; z++) {
            nearBlocks += hill.debris(s, 8541, x, z, false, a).height();
            var f = hill.debris(s, 8541, x, z, false, b);
            farBlocks += f.height();
            if (f.height() >= 2) large++;
        }
        assert nearBlocks > 0 && farBlocks > nearBlocks && large > 0;
        System.out.printf("Apron blocks, same 65536 positions near=%d far=%d%n", nearBlocks, farBlocks);
    }

    private static void ice() {
        var north = new TerrainTrace(0, 0, 0, 0, .6f, 0, -1);
        var west = new TerrainTrace(0, 0, 0, 0, .6f, -1, 0);
        var northwest = TerrainTrace.decode(9 << 16 | 7 << 20);
        assert !iceTrail(new TerrainTrace(0, 0, 0, 0, 1, 0, 0));
        assert !iceTrail(RUBBLE);
        for (int scale = 1; scale <= 6; scale++) {
            short[][] tile = new short[9 * scale][9 * scale];
            for (int z = 0; z < tile.length; z++) for (int x = 0; x < tile.length; x++)
                tile[z][x] = (short) (1440 - 30 * ((x + z) / scale));
            int start = 6 * scale, turn = 2 * scale;
            Traces bend = (x, z) -> x > turn ? west : north;
            var src = origin(tile, bend, start, start, scale, 30f / scale);
            assert src.equals(new Source(turn, 62 + 44 * scale, turn)) : src;
            Traces diagonal = (x, z) -> x > turn && z > turn ? northwest : TerrainTrace.NONE;
            var across = origin(tile, diagonal, start, start, scale, 30f / scale);
            assert src.equals(across) : scale + " expected " + src + " but found " + across;
            assert origin(tile, bend, 0, 0, scale, 30f / scale) == null;
            assert origin(tile, (x, z) -> TerrainTrace.NONE, start, start, scale, 30f / scale) == null;
        }
        var s = new Sample(18, .05f, -8, .7f, .12f);
        int crossing = 0;
        for (int x = -128; x < 128; x += 16) for (int z = 127; z >= -128; z--) {
            var right = Hillslope.FLAT.debris(s, 93, x, z, true, 0);
            var left = Hillslope.FLAT.debris(s, 93, x - 1, z, true, 0);
            if (left.height() > 0 && right.height() > 0) {
                assert left.centreX() == right.centreX() && left.centreZ() == right.centreZ();
                crossing++;
            }
            assert right.equals(Hillslope.FLAT.debris(s, 93, x, z, true, 0));
        }
        assert crossing > 0;
    }

    public static void main(String[] args) {
        profiles();
        apron();
        ice();
        System.out.println("PASS soil layers, abrasion, runout, glacial turns, tile and chunk edges");
    }
}
