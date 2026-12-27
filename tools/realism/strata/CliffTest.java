package com.github.xandergos.terraindiffusionmc.world.ecology;

public class CliffTest {
    public static void main(String[] args) {
        short[][] tile = new short[32][32];
        for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++)
            tile[z][x] = (short) (1500 + Math.max(0, 17 - x) * 45 - x * 6);
        var apron = CliffProfile.at(tile, 17, 15, 30, 1);
        assert apron.talus(.5f) && !apron.exposed(.4f, .5f, .5f);
        assert apron.sourceX() == -6 && apron.sourceZ() == 0;
        assert apron.sourceY() == 62 + tile[15][11] / 30;
        var wall = CliffProfile.at(tile, 11, 15, 30, 1);
        assert wall.exposed(.01f, 0, 1) && !wall.talus(0);
        var plane = CliffProfile.at(tile, 25, 15, 30, 1);
        assert !plane.exposed(.2f, 1, 0) && !plane.talus(0);
        assert plane.exposed(.66f, 1, .5f) && !plane.exposed(.66f, 0, .5f);
        for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++) {
            var shape = CliffProfile.at(tile, x, z, 30, 1);
            if (shape.talus(0)) assert x >= 17 && x <= 21;
        }
        for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++)
            tile[z][x] = (short) (3000 - x * 45);
        for (int z = 0; z < 32; z++) for (int x = 0; x < 32; x++)
            assert !CliffProfile.at(tile, x, z, 30, 1).talus(0);
        System.out.println("PASS hard ledge, cliff wall, upslope source, apron, gentle soil and tile edges");
    }
}
