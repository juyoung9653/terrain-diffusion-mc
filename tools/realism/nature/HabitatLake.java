package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.IOException;
import java.nio.file.Path;
import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverTiles.*;

/** Re-evaluate current lake geometry over previously saved native tiles. Never create a tile. */
public final class HabitatLake implements InfiniteRiverPlanner.Terrain {
    private final Tile[] tiles = new Tile[36];
    private final int tx, tz;

    private HabitatLake(Path dir, long seed, int left, int top) throws IOException {
        tx = left / SIDE - 2;
        tz = top / SIDE - 2;
        var store = new SurfaceRiverTiles(dir, new Settings(seed,1,1,30,3),
                (x,z,n,s,m,r) -> { throw new IllegalStateException("Missing river input"); }, false);
        for (int i=0;i<tiles.length;i++) tiles[i] = store.get(tx+i%6,tz+i/6);
        if (store.generated != 0) throw new AssertionError();
    }

    private Tile at(int x, int z) {
        return tiles[(Math.floorDiv(z,SIDE)-tz)*6 + Math.floorDiv(x,SIDE)-tx];
    }
    public int resolution() { return 30; }
    public int meters(int x,int z) {
        return at(x,z).meters()[Math.floorMod(z,SIDE)*SIDE+Math.floorMod(x,SIDE)];
    }
    public double runoff(int x,int z) {
        return at(x,z).runoff()[Math.floorMod(z,SIDE)/SPACING*WEIGHT_SIDE+Math.floorMod(x,SIDE)/SPACING];
    }

    public static void main(String[] args) throws IOException {
        int x=Integer.parseInt(args[2]), z=Integer.parseInt(args[3]);
        int left=Math.floorDiv(x,CORE)*CORE, top=Math.floorDiv(z,CORE)*CORE;
        if (x-left<32 || z-top<32 || x-left>CORE-32 || z-top>CORE-32)
            throw new IllegalArgumentException("64x64 sample crosses lake survey core");
        var terrain=new HabitatLake(Path.of(args[0]),Long.parseLong(args[1]),left,top);
        var map=SurfaceLakes.plan(left,top,CORE,1,terrain);
        for(int i=x-32;i<x+32;i++) for(int j=z-32;j<z+32;j++) {
            int y=62+Math.floorDiv(terrain.meters(i,j),30);
            int water=map.surface(i,j,y);
            if (water!=0 || (i==x && j==z)) System.out.println(i+" "+j+" "+y+" "+water);
        }
    }
}
