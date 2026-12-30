package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

public final class CoastalOutletTest {
    // Synthetic shelf at scale 5. Negative metres always round below the dry Y=62 coast.
    static final IntUnaryOperator HEIGHT = m -> m < 0 ? 61 : 62 + m / 6;
    final OrogenyWaterTile tile;
    final short[][] meters;

    CoastalOutletTest(int minX, int width, int seaX) {
        tile = new OrogenyWaterTile(minX, -36, width, 73);
        meters = new short[tile.height][width];
        for (short[] row : meters) Arrays.fill(row, seaX - minX, width, (short) -1);
        river(0, 0);
    }

    void river(int x, int z) {
        int r = z - tile.minZ, c = x - tile.minX;
        tile.waterY[r][c] = 62;
        tile.surfaceY[r][c] = 59;
        tile.nearMouth[r][c] = true;
        tile.downstreamX[r][c] = 1;
    }

    int run() {
        return CoastalOutlet.connect(tile, meters, HEIGHT, 5);
    }

    static CoastalOutletTest coast() {
        return new CoastalOutletTest(-40, 82, 5);
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var a = coast();
        check(a.run() == 4, "four dry shore blocks");
        for (int x = 41; x <= 44; x++) {
            check(a.tile.coastalLink[36][x] && a.tile.surfaceY[36][x] == 61 && a.tile.waterY[36][x] == 62, "one deep");
            check(a.tile.downstreamX[36][x] == 1 && a.tile.downstreamZ[36][x] == 0, "downstream");
        }
        check(a.tile.surfaceY[36][40] == 59 && a.tile.surfaceY[36][45] == OrogenyWaterTile.NONE, "endpoints");
        check(a.run() == 0, "already connected");
        var b = coast();
        b.river(0, 1);
        check(b.run() == 4, "one channel, not a strip");
        var c = coast();
        c.meters[37][40] = -1;
        check(c.run() == 0, "existing wet side");
        var d = coast();
        d.tile.downstreamZ[36][40] = 1;
        check(d.run() == 8 && d.tile.downstreamZ[36][41] == 1, "D8 staircase");
        var other = coast();
        other.tile.downstreamZ[36][40] = -1;
        other.meters[36][41] = 12;
        check(other.run() == 9 && other.tile.waterY[35][40] == 62 &&
                other.tile.surfaceY[36][41] == OrogenyWaterTile.NONE, "other D8 face stays low");
        var e = coast();
        e.meters[36][42] = 6;
        check(e.run() == 0, "hill");
        var f = coast();
        f.tile.isLake[36][40] = true;
        check(f.run() == 0, "lake");
        var g = coast();
        g.tile.nearMouth[36][40] = false;
        check(g.run() == 0, "inland river");
        var h = coast();
        h.tile.downstreamX[36][40] = -1;
        check(h.run() == 0, "upstream");
        var i = coast();
        for (short[] row : i.meters) Arrays.fill(row, (short) 0);
        i.meters[36][45] = -1;
        check(i.run() == 0, "isolated depression");
        var j = coast();
        j.tile.waterY[36][40] = 63;
        check(j.run() == 0, "elevated river");
        var bend = coast();
        bend.river(0, 1);
        bend.river(0, 2);
        Arrays.fill(bend.meters[38], 41, 45, (short) -1);
        check(bend.run() == 0, "nearby open outlet along the same front");
        var delta = coast();
        delta.tile.surfaceY[36][45] = 63;
        check(delta.run() == 0, "never cut across solid delta ground");
        var small = new CoastalOutletTest(-1, 3, 2);
        check(small.run() == 0, "short input cannot prove an outlet");
        check(new CoastalOutletTest(-40, 82, 12).run() == 0, "wide gap");
        var left = new CoastalOutletTest(-64, 98, 11);
        var right = new CoastalOutletTest(-30, 98, 11);
        check(left.run() == 10 && right.run() == 10, "limit");
        for (int x = -8; x <= 20; x++) for (int z = 0; z < 73; z++) {
            check(left.tile.waterY[z][x+64] == right.tile.waterY[z][x+30] &&
                    left.tile.surfaceY[z][x+64] == right.tile.surfaceY[z][x+30], "halo overlap");
        }
        System.out.println("CoastalOutletTest passed");
    }
}
