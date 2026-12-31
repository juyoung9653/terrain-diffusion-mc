package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Model-free cross-section and dry-bank regression fixtures. */
public final class ChannelTest {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static short[][] flat(int h, int w, int y) {
        short[][] grid = new short[h][w];
        for (short[] row : grid) Arrays.fill(row, (short) y);
        return grid;
    }

    // One straight discharge class. Sample the final segment just before its end,
    // where the estuary's class-specific widening reaches its maximum.
    private static void section(int scale, byte cls, int coast) {
        int len = 256;
        byte[] classes = new byte[len * len];
        int[] direction = new int[classes.length];
        Arrays.fill(direction, -1);
        float[] elev = new float[classes.length];
        Arrays.fill(elev, coast == 2 ? 10 : 60);
        for (int x = 12; x < 128; x++) {
            int k = 128 * len + x;
            direction[k] = k + 1;
            classes[k] = cls;
        }
        if (coast != 0) elev[128 * len + 128] = 0;
        var rr = new RiverMap.Result(classes, direction, elev.clone(), elev);
        var region = new RiverService.Region(0, 0, len, len, rr, null, 0, 0, len);
        int centre = 128 * scale + scale / 2;
        short[][] ground = flat(80, 64, 80);
        int[] reads = {0, 0};
        var plan = RiverCarver.plan(ground.length, ground[0].length, centre-40, centre-32, scale,
                y -> { reads[0]++; return y; }, len, 16, (i,j) -> { reads[1]++; return region; });
        require(reads[0] == 0 && reads[1] > 0, "plan should read only native drainage");
        if (cls == 0) {
            require(plan == null, "empty drainage requested padded terrain");
            return;
        }
        require(plan != null, "missing channel plan");
        int nativeReads = reads[1];
        var tile = plan.carve(ground);
        require(reads[0] > 0 && reads[1] == nativeReads, "carving must not request more regions");
        require(tile != null, "missing reach");
        float max = switch (cls) { case 1 -> 1.5f; case 2 -> 2.5f; default -> 3.5f; };
        float widen = coast == 0 ? 1 : 1 + ((coast == 2 && cls > 1 ? 1.3f : max)-1)
                * (1-1/30f) * (1-1/30f);
        float half = switch (cls) { case 1 -> 1f; case 2 -> 3.5f; default -> 6f; };
        half *= widen;
        int end = 32 + scale%2 - 1;
        String at = "scale " + scale + ", class " + cls + ", coast " + coast;
        int wet = 0;
        for (int z = 0; z < 80; z++) {
            float distance = Math.abs(z - 40 + (scale%2 == 0 ? .5f : 0));
            if (distance > half) {
                require(tile.waterY[z][end] == NONE, "too wide " + at);
                continue;
            }
            int depth = 1 + Math.round((2*cls-2) * Math.min(1f, (half-distance)/(.6f*half)));
            if (widen > 1.01f) depth += Math.round(2 * (widen-1)/(max-1));
            require(tile.waterY[z][end] == 80, "missing water " + at);
            require(Math.abs(tile.channelWidth[z][end] - 2*half) < .001, "width " + at);
            require(tile.surfaceY[z][end] == 80-depth, "depth " + at + ", z " + z);
            wet++;
        }
        require(wet > 0, "empty profile");
    }

    private static int detour(boolean alongX, int sign, int offset, boolean protectedSite) {
        int n = 96 + 2*offset;
        var t = new OrogenyWaterTile(-offset, -offset, n, n);
        var grid = flat(n,n,80);
        for (int i=0;i<96;i++) for (int j=0;j<96;j++) {
            int a = (sign > 0 ? i : 95-i)+offset;
            int z = alongX ? j+offset : a, x = alongX ? a : j+offset;
            int y = i < 45 ? 81 : 80;
            boolean wet = j >= 15 && j <= 17;
            grid[z][x] = (short)(wet && Math.abs(i-48) < 8 ? y+5 : y);
            if (!wet) continue;
            t.waterY[z][x] = (short)y;
            t.surfaceY[z][x] = (short)(y-1-(j-15));
            t.channelWidth[z][x] = 3;
            t.channelOffset[z][x] = Math.abs(j-16)*.75f;
            t.downstreamX[z][x] = (byte)(alongX ? sign : 0);
            t.downstreamZ[z][x] = (byte)(alongX ? 0 : sign);
            if (protectedSite && i==48) t.nearMouth[z][x] = true;
        }
        OrogenyContourBanks.fitRiver(t,grid,y->y);
        int moved = 0, hash = 0, previous = 15;
        for (int i=0;i<96;i++) {
            int count = 0, first = -1;
            for (int j=0;j<96;j++) {
                int a = (sign > 0 ? i : 95-i)+offset;
                int z = alongX ? j+offset : a, x = alongX ? a : j+offset;
                if (t.waterY[z][x] == NONE) {
                    if (j >= 15 && j <= 17) {
                        require(t.channelWidth[z][x] == 0 && t.channelOffset[z][x] == 0
                                && t.downstreamX[z][x] == 0 && t.downstreamZ[z][x] == 0, "old channel");
                    }
                    continue;
                }
                if (count == 0) first = j;
                int y = i < 45 ? 81 : 80;
                require(first + count == j && t.waterY[z][x] > t.surfaceY[z][x] && t.surfaceY[z][x] == y-1-count,
                        "water or bed changed");
                require(t.channelWidth[z][x] == 3 && t.channelOffset[z][x] == Math.abs(count-1)*.75f,
                        "lost profile");
                require((alongX ? t.downstreamX[z][x] : t.downstreamZ[z][x]) == sign, "lost flow");
                count++;
            }
            require(count == 3 && Math.abs(first-previous) <= 1, "gap or changed width");
            if (i==0 || i==95) require(first==15, "moved anchor");
            if (first!=15) moved++;
            hash = hash*31 + first;
            previous = first;
        }
        require(protectedSite ? moved==0 : moved>0, "wrong detour result " + moved);
        return hash;
    }

    private static void dryOnly() {
        var t = new OrogenyWaterTile(0,0,48,48);
        var g = flat(48,48,78);
        for(int x=2;x<45;x++) {
            t.waterY[24][x] = (short)(x < 22 ? 80 : 79);
            t.surfaceY[24][x] = (short)(t.waterY[24][x]-1);
            t.downstreamX[24][x] = 1;
            t.channelWidth[24][x] = 1;
        }
        t.isLake[23][21] = true;
        t.nearMouth[24][4] = t.nearMouth[24][5] = true;
        short[][] water = Arrays.stream(t.waterY).map(short[]::clone).toArray(short[][]::new);
        OrogenyContourBanks.fitRiver(t,g,y->y);
        require(Arrays.deepEquals(water,t.waterY), "dry fit changed inundation");
        require(t.surfaceY[23][21] == NONE && t.surfaceY[23][4] == NONE && t.surfaceY[23][5] == NONE,
                "changed protected wetland, mouth or coast");
        require(t.surfaceY[23][12] == 80, "low dry bank not repaired");
        for(int x=2;x<45;x++) require(t.surfaceY[24][x] == water[24][x]-1,
                "changed wet bed at " + x);
    }

    static final class Scenario implements RiverCarver.Regions {
        static final int R = 128, PAD = 72, LEN = R+2*PAD;
        final Map<String,RiverService.Region> regions = new HashMap<>();

        static int top(int x) {
            int d = Math.max(40-x,x-87);
            return d<=0 ? -1 : 1+d/8;
        }

        @Override public RiverService.Region get(int i, int j) {
            return regions.computeIfAbsent(i+","+j, unused -> create(i,j));
        }

        private RiverService.Region create(int ri,int rj) {
            int rows = LEN*LEN, iz = ri*R-PAD, jx = rj*R-PAD;
            byte[] cls = new byte[rows];
            int[] downstream = new int[rows];
            Arrays.fill(downstream,-1);
            float[] elev = new float[rows], climate = new float[rows];
            for(int k=0;k<rows;k++) {
                int z = iz+k/LEN,x = jx+k%LEN;
                elev[k] = top(x);
                if (ri!=0 || z!=24 && z!=50 && z!=76 && z!=102) continue;
                boolean west = z==76;
                int direction = west ? -1 : 1;
                if((west ? x<=87 : x>=40) || k%LEN+direction<0 || k%LEN+direction>=LEN) continue;
                if(z!=50 || x!=29) downstream[k] = k+direction;
                if(z==102 && x==29) climate[k] = -20;
                if(rj==(west?1:-1) && x>=-32 && x<160) cls[k] = RiverMap.STREAM;
            }
            var result = new RiverMap.Result(cls,downstream,elev.clone(),elev);
            return new RiverService.Region(iz,jx,LEN,LEN,result,climate,ri,rj,R);
        }

        static void same(OrogenyWaterTile a,OrogenyWaterTile b,int x,int z) {
            int i=z-a.minZ,j=x-a.minX,k=z-b.minZ,l=x-b.minX;
            require(a.surfaceY[i][j]==b.surfaceY[k][l] && a.waterY[i][j]==b.waterY[k][l]
                    && a.downstreamX[i][j]==b.downstreamX[k][l] && a.downstreamZ[i][j]==b.downstreamZ[k][l]
                    && a.nearMouth[i][j]==b.nearMouth[k][l], "seam at "+x+","+z);
        }

    }

    private static void crossing() {
        // Donor sees a river, receiver sees only the drainage direction.
        var source = new Scenario();
        RiverCarver.Regions regions = (i, j) -> {
            var region = source.get(i, j);
            for (int k=0; k<region.cls.length; k++)
                if (region.cls[k] == RiverMap.STREAM) region.cls[k] = RiverMap.RIVER;
            return region;
        };
        var g = flat(96,384,80);
        var t = RiverCarver.apply(g,96,-64,6,y->y,128,16,regions);
        var other = RiverCarver.apply(g,101,-39,6,y->y,128,16,regions);
        int z = 24*6+3;
        float width = t.channelWidth[z-t.minZ][120-t.minX];
        require(width >= 7 && width <= 7*1.3f, "wrong transferred width " + width);
        OrogenyContourBanks.fitRiver(t,g,y->y);
        OrogenyContourBanks.fitRiver(other,g,y->y);
        for (int x=0; x<236; x++) {
            require(t.waterY[z-t.minZ][x-t.minX]==80, "missing transferred water at " + x);
            for (int row=z-20; row<=z+20; row++) Scenario.same(t,other,x,row);
        }
        require(t.waterY[z-t.minZ][259-t.minX]==NONE, "river extended past outlet");
    }

    private static void shallowEdges() {
        var t = new OrogenyWaterTile(-64,0,96,48);
        var grid = flat(48,96,80);
        for (int x=0; x<96; x++) for (int z=20; z<=24; z++) {
            t.waterY[z][x] = 83;
            t.surfaceY[z][x] = (short) (78 + 2*Math.abs(z-22));
            t.channelWidth[z][x] = 5;
            t.downstreamX[z][x] = 1;
        }
        OrogenyContourBanks.fitRiver(t,grid,y->y);
        for (int x=0; x<96; x++) for (int z=20; z<=24; z++) {
            require(t.surfaceY[z][x]==78 + 2*Math.abs(z-22), "changed shallow bed");
            require(t.waterY[z][x]==83, "dipped water surface at " + z);
        }
    }

    private static void levels() {
        for (int original : new int[]{77,83}) {
            var t = new OrogenyWaterTile(0,0,96,48);
            var grid = flat(48,96,80);
            for (int x=0; x<96; x++) for (int z=20; z<=24; z++) {
                t.waterY[z][x] = (short) original;
                t.surfaceY[z][x] = (short) (74 + Math.abs(z-22));
                t.channelWidth[z][x] = 5;
                t.downstreamX[z][x] = 1;
            }
            OrogenyContourBanks.fitRiver(t,grid,y->y);
            for (int x=0; x<96; x++) for (int z=0; z<48; z++) {
                boolean channel = z>=20 && z<=24;
                require(t.hasWater(x,z)==channel, "width changed after level fit");
                if (!channel) continue;
                require(t.surfaceY[z][x]==74+Math.abs(z-22), "level fit changed bed");
                require(t.waterY[z][x]>t.surfaceY[z][x], "level fit exposed bed");
                if (x>30 && x<65) require(t.waterY[z][x]==80, "level fit " + original + " -> " + t.waterY[z][x]);
            }
        }
    }

    public static void main(String[] args) {
        section(5, (byte) 0, 0); // Native flow directions without a channel.
        for(int scale=1;scale<=6;scale++) for(byte cls=1;cls<=3;cls++)
            for(int coast=0;coast<=2;coast++) section(scale,cls,coast);
        for(boolean x : new boolean[]{true,false}) for(int sign : new int[]{1,-1})
            for(boolean protectedSite : new boolean[]{true,false})
                require(detour(x,sign,0,protectedSite) == detour(x,sign,11,protectedSite), "tile seam");
        dryOnly();
        levels();
        shallowEdges();
        crossing();
        System.out.println("deferred ground, empty drainage, 54 reference sections, 16 detours and controls, protected water, high/low levels, shallow edges, dry banks and a regional crossing passed");
    }
}
