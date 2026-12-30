package com.github.xandergos.terraindiffusionmc.hydrology;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

public final class ContourRouteTest {
    private static void check(boolean value, String problem) {
        if (!value) throw new AssertionError(problem);
    }

    private static int run(boolean alongX, int sign, String mode, int offset) {
        int halo = OrogenySpillPolicy.CONTOUR_HALO;
        int origin = -16 - halo - offset;
        int size = 32 + halo * 2 + offset;
        var tile = new OrogenyWaterTile(origin+16, origin+16, size, size);
        var g = new short[size][size];
        for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) {
            int a = origin + (alongX ? x : z), side = origin + (alongX ? z : x);
            int along = sign > 0 ? a : -1-a;
            boolean hill = Math.abs(along) < 7 && side >= -1 && side <= 1 && !mode.equals("flat");
            g[z][x] = (short) (hill ? 85 : mode.equals("rising") && along > 8 ? 81 : 80);
            if (side < -1 || side > 1) continue;
            tile.waterY[z][x] = 80;
            tile.surfaceY[z][x] = (short) (77 + Math.abs(side));
            tile.downstreamX[z][x] = (byte) (alongX ? sign : 0);
            tile.downstreamZ[z][x] = (byte) (alongX ? 0 : sign);
            tile.channelWidth[z][x] = 3;
            tile.channelOffset[z][x] = Math.abs(side);
            if (along == 0 && mode.equals("mouth")) tile.nearMouth[z][x] = true;
            if (along == 0 && mode.equals("lake")) tile.isLake[z][x] = true;
        }
        OrogenySpillPolicy.fitContours(tile, g, y -> y);
        check(tile.fitsContours(), "wrong profile");
        int shifted = 0, hash = 0, last = 0;
        for (int i = 0; i < 32; i++) {
            int a = (sign > 0 ? i : 31 - i) - 16 - origin, count = 0, first = 0;
            for (int j = -16; j < 16; j++) {
                int x = alongX ? a : j-origin, z = alongX ? j-origin : a;
                int y = tile.waterY[z][x];
                hash = 31 * hash + y + tile.surfaceY[z][x] * 7;
                if (y == NONE) continue;
                if (count == 0) first = j;
                check(j == first+count && tile.channelWidth[z][x] == 3, "gap/width");
                check(y - tile.surfaceY[z][x] == (count == 1 ? 3 : 2), "bed changed");
                check(tile.originalWaterY(x+tile.minX,z+tile.minZ) == 80, "lost original water");
                check((alongX ? tile.downstreamX[z][x] : tile.downstreamZ[z][x]) == sign, "flow");
                count++;
            }
            check(count == 3 && Math.abs(first-last) <= 1, "disconnected");
            if (i < 2 || i >= 30) check(first == -1, "anchor");
            if (first != -1) shifted++;
            last = first;
        }
        check(mode.equals("hill") ? shifted > 0 : shifted == 0, mode + " moved " + shifted);
        return hash;
    }

    public static void main(String[] args) {
        for (boolean axis : new boolean[]{false,true}) for (int sign : new int[]{-1,1})
            for (String mode : new String[]{"hill","flat","mouth","lake","rising"})
                check(run(axis,sign,mode,0) == run(axis,sign,mode,11), "seam");
        System.out.println("Passed 4 flow directions x 5 terrains x 2 independent origins");
    }
}
