package com.github.xandergos.terraindiffusionmc.hydrology;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.function.IntUnaryOperator;
import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Compares identical captured native inference windows, not saved structure or decoration data. */
public final class RegionalRiverTest {
    static final int X = 512, Z = -1280, W = 1024, H = 512, SIDE = 256, SCALE = 2;
    static final int HALO = OrogenySpillPolicy.CONTOUR_HALO, D = SIDE + HALO*2;
    final Path input;
    final RiverService service;
    final short[][] planes = new short[5][W*H];
    final Map<Integer,Integer> heights = new HashMap<>();
    final IntUnaryOperator ground = m -> heights.get(m);

    RegionalRiverTest(Path input) {
        this.input = input;
        var p = new RiverMap.Params().forScale(SCALE, 1);
        p.blockScale = SCALE;
        service = new RiverService(256, p.flowSteps + 16, p);
    }

    static void require(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    float[][] raw(int i1, int j1, int i2, int j2) throws IOException {
        int ri = Math.floorDiv(i1+240,256), rj = Math.floorDiv(j1+240,256);
        int n = (i2-i1)*(j2-j1);
        require(i1==ri*256-240 && j1==rj*256-240 && n==736*736, "wrong region");
        var f = ByteBuffer.wrap(Files.readAllBytes(input.resolve("region-"+ri+"-"+rj+".bin"))).asFloatBuffer();
        require(f.remaining()==6*n,"region channels");
        float[][] arrays = {new float[n],new float[n*5]};
        f.get(arrays[0]).get(arrays[1]);
        return arrays;
    }

    RiverService.Region region(int i, int j) {
        return service.region(i,j,this::raw);
    }

    void trace() {
        for (int ri=-3;ri<=-2;ri++) for (int rj=1;rj<=2;rj++) {
            var r=region(ri,rj);
            int k=r.index(-571,496), steps=0;
            StringBuilder path=new StringBuilder("route "+ri+","+rj+" ");
            while(k>=0 && steps++<400) {
                int a=(r.i0+k/r.width)*2,b=(r.j0+k%r.width)*2;
                if(steps<5||steps%20==0||r.downstream[k]<0||r.elev[k]<=0) path.append(" ").append(b).append(",").append(a).append("/").append((int)r.elev[k]).append(":").append(r.cls[k]);
                if(r.elev[k]<=0) break;
                k=r.downstream[k];
            }
            System.out.println(path+" total="+steps);
        }
        for (int rj = 1; rj <= 3; rj++) {
            RiverService.Region r = region(-3,rj);
            int n = 0;
            for (int c = 0; c < r.cls.length; c++) if (r.cls[c] >= 1 && r.cls[c] <= 3) n++;
            System.out.println("region -3,"+rj+" count="+n);
            for (int bx : new int[]{900,952,976,990,992,994,998,1008,1024,1088,1440,1496,1504,1512,1536}) {
                var summary = new ArrayList<String>();
                for (int bz = -1340; bz < -1000; bz+=2) {
                    int k = r.index(bz/2,bx/2);
                    if (k<0 || r.cls[k] == 0) continue;
                    int d=r.downstream[k];
                    summary.add(bz+":"+r.cls[k]+" to "+(d<0?"-":((d%r.width+r.j0)*2)+","+((d/r.width+r.i0)*2)));
                }
                if(!summary.isEmpty()) System.out.println(bx+" : "+summary);
            }
        }
    }

    static short[][] field(ByteBuffer input) {
        short[][] out = new short[D][D];
        for(short[] row : out) for (int x = 0; x<D; x++) row[x] = input.getShort();
        return out;
    }

    void tile(int x0,int z0) throws IOException {
        var data = ByteBuffer.wrap(Files.readAllBytes(input.resolve("tile-"+x0+"-"+z0+".bin")));
        short[][] meters = field(data), wetlands=field(data), base=field(data);
        require(!data.hasRemaining(), "extra terrain data");
        for (int z=0; z<D; z++) for(int x=0; x<D; x++) {
            Integer old = heights.put((int)meters[z][x], (int)base[z][x]);
            require(old==null || old==base[z][x],"inconsistent height conversion");
        }
        for (int mode=0; mode<2; mode++) {
            OrogenyWaterTile t = RiverCarver.apply(meters,z0-HALO,x0-HALO,SCALE,ground,
                service.regionSize(),service.trust(),this::region, mode==1);
            if (t == null) t = new OrogenyWaterTile(x0-HALO,z0-HALO,D,D);
            for(int z=0;z<D;z++) for(int x=0;x<D;x++) {
                if(wetlands[z][x]==0 || base[z][x]>=wetlands[z][x]-1) continue;
                t.isLake[z][x]=true;
                t.waterY[z][x]=t.surfaceY[z][x]=NONE;
                t.nearMouth[z][x]=false;
                t.downstreamX[z][x]=t.downstreamZ[z][x]=0;
            }
            int added = CoastalOutlet.connect(t,meters,ground,SCALE);
            OrogenySpillPolicy.fitContours(t,meters,ground);
            int count = 0;
            for(int z=HALO;z<HALO+SIDE;z++) for(int x=HALO;x<HALO+SIDE;x++) {
                int i=(z+z0-HALO-Z)*W + x+x0-HALO-X;
                planes[0][i]=base[z][x];
                planes[1+mode*2][i]=t.surfaceY[z][x];
                short y=t.waterY[z][x];
                if(y!=NONE) count++;
                else if(t.isLake[z][x]) y=(short)(wetlands[z][x]-1);
                else if(base[z][x]<62) y=62;
                planes[2+mode*2][i]=y;
            }
            System.out.printf("tile %d,%d %s river=%d shelf=%d%n",x0,z0,mode==0?"before":"after",count,added);
        }
    }

    void write(Path output) throws IOException {
        try(var file = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))) {
            for(int n : new int[]{X,Z,W,H,1}) file.writeInt(n);
            for (int i=0; i<W*H; i++) for(short[] p : planes) file.writeShort(p[i]);
        }
    }

    static int bed(short[][] planes,int m,int i) {
        short b=planes[m-1][i];
        return b==NONE ? planes[0][i] : b;
    }

    boolean check(int m) {
        int seed = ( -1140-Z )*W + 992-X;
        short[] y=planes[m];
        require(y[seed]!=NONE, "original river missing at 992,-1140");
        int[] work = new int[y.length], dist = new int[y.length];
        Arrays.fill(dist,-1);
        work[0]=seed;
        dist[seed]=0;
        int first=-1, leastX = W;
        int tail=1;
        for(int a=0;a<tail;a++) {
            int i=work[a];
            leastX=Math.min(leastX, i%W);
            if (first<0 && y[i]==62 && planes[0][i]<62) first=i;
            for(int nb:new int[]{i+1,i-1,i+W,i-W}) {
                if(nb<0 || nb>=y.length || dist[nb]>=0 || Math.abs(i%W-nb%W)>1 || y[nb]==NONE) continue;
                if(y[nb] > y[i] || y[nb] < y[i]-1 || y[nb] <= Math.max(bed(planes,m,i),bed(planes,m,nb))) continue;
                work[tail++]=nb;
                dist[nb]=dist[i]+1;
            }
        }
        int target = ( -919-Z )*W + 654-X;
        System.out.printf("m=%d connected=%d minX=%d oceanAt=%s distance=%d target=%d%n",m,tail,leastX+X,
              first<0?"none":((first%W+X)+","+(first/W+Z)),first<0?-1:dist[first],dist[target]);
        return dist[target]>=0;
    }

    /** Two opposing outlets, a sink and a protected frozen valley, on a translated grid. */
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

        OrogenyWaterTile make(int x0,int z0,int width,int height,int mode) {
            short[][] grid = new short[height][width];
            for(short[] row:grid) for(int x=0;x<width;x++) row[x]=(short) top(Math.floorDiv(x+x0,2));
            IntUnaryOperator y = h->62+h;
            var t=mode<0?RiverCarver.apply(grid,z0,x0,2,y,R,16,this)
                    :RiverCarver.apply(grid,z0,x0,2,y,R,16,this,mode>0);
            require(t!=null,"missing test river");
            CoastalOutlet.connect(t,grid,y,2);
            OrogenySpillPolicy.fitContours(t,grid,y);
            return t;
        }

        static int water(OrogenyWaterTile t,int x,int z) {
            return t.waterY[z-t.minZ][x-t.minX];
        }

        static void same(OrogenyWaterTile a,OrogenyWaterTile b,int x,int z) {
            int i=z-a.minZ,j=x-a.minX,k=z-b.minZ,l=x-b.minX;
            require(a.surfaceY[i][j]==b.surfaceY[k][l] && a.waterY[i][j]==b.waterY[k][l]
                    && a.downstreamX[i][j]==b.downstreamX[k][l] && a.downstreamZ[i][j]==b.downstreamZ[k][l]
                    && a.nearMouth[i][j]==b.nearMouth[k][l], "seam at "+x+","+z);
        }

        static void test() {
            Scenario shared = new Scenario();
            var prior=shared.make(-96,-64,448,384,-1);
            var after=shared.make(-96,-64,448,384,1);
            var check=shared.make(-96,-64,448,384,0);
            var left=new Scenario().make(-102,-56,296,368,1);
            var right=new Scenario().make(50,-48,311,352,1);
            for(int z=0;z<256;z++) for(int x=-32;x<288;x++) {
                same(prior,check,x,z);
                if(x<152) same(after,left,x,z);
                if(x>=104) same(after,right,x,z);
            }
            for(int z : new int[]{48,152}) {
                boolean east = z==48;
                int start = east ? -16 : 271, end = east ? 80 : 175;
                int step = east ? 1 : -1, before = east ? 48 : 207, prev=1000;
                require(water(prior,before,z)==NONE,"expected boundary break");
                for(int x=start;x!=end;x+=step) {
                    int y=water(after,x,z);
                    require(y>=62 && y<=prev,"disconnected/uphill at "+x+","+z);
                    require(after.downstreamX[z-after.minZ][x-after.minX]==step,"lost flow direction");
                    prev=y;
                }
            }
            for(int z : new int[]{100,204}) for(int x=40;x<80;x++)
                require(water(after,x,z)==NONE,"partial channel into a sink or frozen valley");
            System.out.println("Synthetic east/west crossings, cold/sink controls, independently tiled overlap and v4 passed");
        }
    }

    public static void main(String[] args) throws Exception {
        Scenario.test();
        if (args[2].equals("test")) return;
        var replay = new RegionalRiverTest(Path.of(args[0]));
        if(args[2].equals("trace")) { replay.trace(); return; }
        for(int z=Z; z<Z+H; z+=SIDE) for(int x=X;x<X+W;x+=SIDE) replay.tile(x,z);
        require(!replay.check(2),"expected broken prior reach");
        require(replay.check(4),"river does not reach the ocean");
        int added=0;
        for(int i=0;i<W*H;i++) {
            if(replay.planes[2][i]!=NONE) {
                require(replay.planes[2][i]==replay.planes[4][i],"changed an existing water level");
                require(replay.planes[1][i]==replay.planes[3][i],"changed an existing bed");
            } else if(replay.planes[4][i]!=NONE) added++;
        }
        System.out.println("Added "+added+" columns, all previous water levels and beds retained.");
        replay.write(Path.of(args[1]));
    }
}
