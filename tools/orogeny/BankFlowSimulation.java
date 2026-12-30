package com.github.xandergos.terraindiffusionmc.hydrology;

import com.google.gson.GsonBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Deterministic, closed-sided block fixtures. No Level, server, game tick or terrain inference. */
public final class BankFlowSimulation {
    private static final int ORIGINAL_PAD = 32, FIT_PAD = OrogenySpillPolicy.FITTED_BANK_HALO, WATER = 80;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};

    record Site(String id, String title, int width, int depth, int minX, int minZ) {
        Site(String id, String title) { this(id, title, 48, 32, -16, 0); }
        int size() { return width * depth; }
        boolean control() { return id.equals("control"); }
        boolean carved() { return id.equals("carvedPlain") || id.equals("carvedWide"); }
        boolean plain() { return id.equals("flat") || id.equals("notch") || id.equals("widePlain") || id.equals("gentle"); }
        int adj(int i, int d) {
            int x = i % width + DX[d], z = i / width + DZ[d];
            return x < 0 || x >= width || z < 0 || z >= depth ? -1 : z * width + x;
        }
    }

    record Relief(int length, int start, int drop) {
        static Relief generate(int seed) {
            Random random=new Random(131L*seed);
            int length=random.nextInt(1,19);
            return new Relief(length,random.nextInt(7,40-length),random.nextInt(1,5));
        }
    }

    static final class Input {
        final Site s;
        final OrogenyWaterTile t;
        final short[][] ground;
        final int start;
        final int seed;
        final int pad;
        int lowStart,lowLength,lowDrop;

        Input(Site s, int controlY) {
            this(s,controlY,0,ORIGINAL_PAD);
        }

        Input(Site s, int controlY, int seed, int pad) {
            this.s = s;
            this.seed = seed;
            this.pad = pad;
            start = s.control() ? controlY : WATER;
            ground = new short[s.depth + pad * 2][s.width + pad * 2];
            if(s.carved()) {
                t=carvePlain();
                return;
            }
            t = new OrogenyWaterTile(s.minX - pad, s.minZ - pad, s.width + pad * 2, s.depth + pad * 2);
            if (s.control()) {
                // OrogenyAudit.setupControl, including the outer walls and the two separators.
                for (short[] row : ground) Arrays.fill(row, (short) start);
                for (int drop = 0; drop <= 2; drop++) {
                    int z = pad + 3 + 5 * drop;
                    for (int x = pad + 3; x <= pad + 12; x++) {
                        river(x, z, start, 1, 1, 0, 0);
                        if (x >= pad + 6 && x <= pad + 9) ground[z + 1][x] -= (short) drop;
                    }
                }
                return;
            }
            for (int x = 0; x < t.width; x++) {
                int u = x - pad, mid = center(u), radius = radius(u);
                boolean evenWidth=s.id.equals("width44");
                int y = start - (s.id.equals("slope") ? Math.clamp(Math.floorDiv(u, 10), 0, 4) : 0);
                if(s.id.equals("gentle"))y-=Math.clamp(Math.floorDiv(u, 20),0,2);
                if(s.id.equals("steepControl"))y-=Math.clamp(Math.floorDiv(u, 3),0,12);
                if (s.id.equals("shallow") && u>=17) y-=2;
                for (int z = 0; z < t.height; z++) {
                    int dz = z - pad - mid, edge = Math.abs(dz) - radius;
                    if(evenWidth && dz<0)edge++;
                    int drop = drop(u, dz, edge);
                    int relief = Math.max(0, edge - 3 + (int)Math.round(Math.sin(.24*u+.16*(z-pad+ORIGINAL_PAD)))) / 3;
                    if(s.plain())relief=0;
                    if(s.id.equals("steepControl"))relief=Math.max(0,edge);
                    ground[z][x] = (short) (y + (drop > 0 ? -drop : relief));
                    if (edge <= 0) {
                        int width=2*radius+(evenWidth?0:1);
                        river(x, z, y, s.id.equals("thin") || s.id.equals("shallow") ? 1 : 3, width,
                                Math.abs(dz-(evenWidth?.5f:0))/(width*.5f), center(u+1)-mid);
                        if (s.id.equals("mouth")) t.nearMouth[z][x] = true;
                        if (s.id.equals("lake")) t.isLake[z][x] = true;
                    }
                }
            }
            if (seed!=0) varyDryLand();
        }

        // Real upstream plan on a controlled straight drainage line, scale 5.
        // Two dry low rows lie beyond the bank, not under the river itself.
        OrogenyWaterTile carvePlain() {
            int side=128, n=side*side, scale=5, row=3;
            byte type=s.id.equals("carvedWide")?RiverMap.RIVER:RiverMap.STREAM;
            int radius=(int)RiverCarver.halfWidth(type,scale);
            byte[] classes=new byte[n];
            int[] down=new int[n];
            float[] elevations=new float[n];
            Arrays.fill(down,-1);
            Arrays.fill(elevations,start);
            for(int x=0;x<side;x++) {
                int i=(row+side/2)*side+x;
                classes[i]=type;
                if(x+1<side)down[i]=i+1;
            }
            var plan=new RiverMap.Result(classes,down,elevations,elevations);
            var region=new RiverService.Region(-side/2,-side/2,side,side,plan,null,0,0,side);
            for(int z=0;z<ground.length;z++) {
                int edge=s.minZ+z-pad-(row*scale+scale/2)-radius;
                for(int x=0;x<ground[z].length;x++) {
                    boolean hollow=edge>=2 && edge<=3 && x-pad>=12 && x-pad<36;
                    ground[z][x]=(short)(start-(hollow?3:0));
                }
            }
            return Objects.requireNonNull(RiverCarver.apply(ground,s.minZ-pad,s.minX-pad,scale,
                    value->value,side,0,(ri,rj)->region));
        }
        void varyDryLand() {
            Relief relief=Relief.generate(seed);
            lowLength=relief.length;
            lowStart=relief.start;
            lowDrop=relief.drop;
            for(int c=0;c<t.width;c++) {
                int x=c-pad,z0=pad+center(x);
                int water=t.waterY[z0][c];
                for(int z=0;z<t.height;z++) {
                    int d=Math.abs(z-z0)-radius(x);
                    if(d<=0)continue;
                    boolean low=x>=lowStart && x<lowStart+lowLength && z>z0 && d<=7;
                    ground[z][c]=(short)(low ? water-lowDrop : water+(d>10?1:0));
                }
            }
        }

        int center(int u) {
            return s.depth/2 - 1 + (s.id.equals("bend") ? (int)Math.round(5 * Math.sin(u*.16)) : 0);
        }
        int radius(int u) {
            return switch (s.id) {
                case "thin" -> 0;
                case "wide" -> 8;
                case "widePlain" -> 16;
                case "flat","notch","gentle","steepControl" -> 3;
                case "broad25" -> 12;
                case "broad33" -> 16;
                case "width43" -> 21;
                case "width44", "width45" -> 22;
                case "widen" -> Math.clamp(1 + Math.floorDiv(u-8, 5), 1, 6);
                case "bend", "slope", "terraces" -> 2;
                default -> 1;
            };
        }
        int drop(int x, int dz, int edge) {
            if (edge < 1 || edge > 7 || dz < 0 || x < 12 || x > 34) return 0;
            return switch (s.id) {
                case "flat" -> 0;
                case "notch" -> x>=22 && x<=23 && edge<=2 ? 3 : 0;
                case "widePlain" -> x>=17 && x<=30 && edge<=3 ? 2 : 0;
                case "gentle" -> x>=15 && x<=32 && edge<=3 ? 2 : 0;
                case "steepControl" -> 2;
                case "healthy" -> 0;
                case "single" -> 1;
                case "thin", "wide", "broad25", "broad33", "width43", "width44", "width45",
                     "bend", "widen", "slope", "mouth", "lake" -> 2;
                case "shallow" -> x<17 ? 3 : 1;
                case "terraces" -> 1 + Math.min(3, (x-12)/6);
                case "deep" -> 6;
                case "seam" -> x == 15 || x == 16 ? 2 : 0;
                default -> throw new IllegalArgumentException(s.id);
            };
        }
        void river(int x, int z, int y, int depth, int width, float offset, int dz) {
            t.surfaceY[z][x] = (short)(y-depth);
            t.waterY[z][x] = (short)y;
            t.downstreamX[z][x] = 1;
            t.downstreamZ[z][x] = (byte)dz;
            t.channelWidth[z][x] = width;
            t.channelOffset[z][x] = offset;
        }
        boolean divider(int i) {
            return s.control() && (i / s.width % 5 == 0 || i % s.width == 0 || i % s.width == 15);
        }
        int raw(int i) {
            int x = i % s.width, z = i / s.width;
            if (divider(i)) return start + 2;
            return ground[z+pad][x+pad];
        }
    }

    /** Simultaneous water updates every 5 ticks. Source=8, falling=-8, moving=1..7.
     * Keep source blocks, spread down first, attenuate horizontally, favour nearby
     * drops and recreate supported sources between two horizontal sources.
     * The synchronous order and static solid surfaces are explicit simplifications. */
    static final class Water {
        final Site s;
        final int n, base;
        final int[] floor;
        byte[] cells;
        boolean stable;

        Water(Site s, int[] floor, int[] sources) {
            this.s = s;
            this.n = s.size();
            this.floor = floor;
            base = Arrays.stream(floor).min().orElseThrow();
            cells = new byte[n * (Arrays.stream(sources).max().orElseThrow() - base + 2)];
            for (int i = 0; i < n; i++)
                for (int y = floor[i]+1; y <= sources[i]; y++) cells[at(i, y)] = 8;
        }
        int at(int i, int y) { return (y-base)*n+i; }
        int get(int i, int y) {
            int a = at(i, y);
            return a < 0 || a >= cells.length ? 0 : cells[a];
        }
        boolean open(int i, int y) { return i >= 0 && y > floor[i] && get(i,y) != 8; }
        int fall(int i, int y, int previous, int depth) {
            if (floor[i] < y-1) return depth;
            if (depth == 4) return 5;
            int best = 5;
            for (int d=0; d<4; d++) {
                int j = s.adj(i,d);
                if (j != previous && open(j,y)) best = Math.min(best,fall(j,y,i,depth+1));
            }
            return best;
        }
        void run() {
            if(stable)return;
            int[] slope = new int[4];
            for (int step=0;step<20;step++) {
                byte[] next = new byte[cells.length];
                for (int a=0;a<cells.length;a++) {
                    int v=cells[a];
                    if (v == 0) continue;
                    int i=a%n, y=base+a/n;
                    if (v == 8) next[a]=8;
                    if (open(i,y-1)) { next[a-n]=-8; continue; }
                    if (v != 8 && floor[i] < y-1 || Math.abs(v) <= 1) continue;
                    int best=6;
                    for(int d=0;d<4;d++) {
                        int j=s.adj(i,d);
                        slope[d] = open(j,y) ? fall(j,y,i,0) : 6;
                        best=Math.min(best,slope[d]);
                    }
                    if (best == 6) continue;
                    for(int d=0;d<4;d++) if(slope[d]==best) {
                        int b=at(s.adj(i,d),y);
                        if (next[b] != -8) next[b]=(byte)Math.max(next[b],Math.abs(v)-1);
                    }
                }
                for (int a=n;a<next.length;a++) {
                    if (next[a] <= 0 || next[a] == 8) continue;
                    int i=a%n,y=base+a/n;
                    if (floor[i] < y-1 && cells[a-n] != 8) continue;
                    int neighbors=0;
                    for(int d=0;d<4;d++) {
                        int j=s.adj(i,d);
                        if(j>=0 && get(j,y)==8) neighbors++;
                    }
                    if(neighbors>=2) next[a]=8;
                }
                if(Arrays.equals(cells,next)) {
                    stable=true;
                    return;
                }
                cells=next;
            }
        }

        int wetBanks(int[] sources) {
            int wet=0;
            for(int i=0;i<n;i++) if(sources[i]==NONE) {
                for(int a=at(i,floor[i]+1);a<cells.length;a+=n) {
                    if(cells[a]!=0) {
                        wet++;
                        break;
                    }
                }
            }
            return wet;
        }

        // Seed each original reach at its upstream end. Count original river
        // columns not reached by face-connected water, including vertical drops.
        int disconnected(int[] source) {
            boolean[] seen=new boolean[cells.length], reached=new boolean[n];
            ArrayDeque<Integer> q=new ArrayDeque<>();
            for(int i=0;i<n;i++) if (source[i]!=NONE && (i%s.width==0 || s.control() && i%s.width==3))
                q.add(at(i,source[i]));
            while(!q.isEmpty()) {
                int a=q.removeFirst();
                if (seen[a] || cells[a]==0) continue;
                seen[a]=true;
                int i=a%n, y=base+a/n;
                reached[i]=true;
                for(int d=0;d<4;d++) {
                    int j=s.adj(i,d);
                    if(j>=0 && get(j,y)!=0)q.add(at(j,y));
                }
                if (a>=n)q.add(a-n);
                if (a+n<cells.length)q.add(a+n);
            }
            int missing=0;
            for(int i=0;i<n;i++) if (source[i]!=NONE && !reached[i])missing++;
            return missing;
        }
    }

    private static Integer[] nullable(int[] data) {
        Integer[] out=new Integer[data.length];
        for(int i=0;i<data.length;i++) if(data[i]!=NONE) out[i]=data[i];
        return out;
    }

    private static int[] distanceFromWater(Site s,int[] source) {
        // Manhattan distance measures how far the added soil extends onto dry land.
        int[] distance=new int[source.length];
        for(int i=0;i<distance.length;i++) {
            if(source[i]!=NONE)continue;
            distance[i]=source.length;
            if(i>=s.width)distance[i]=Math.min(distance[i],distance[i-s.width]+1);
            if(i%s.width!=0)distance[i]=Math.min(distance[i],distance[i-1]+1);
        }
        for(int i=distance.length-1;i>=0;i--) {
            if(i+s.width<distance.length)distance[i]=Math.min(distance[i],distance[i+s.width]+1);
            if(i%s.width!=s.width-1)distance[i]=Math.min(distance[i],distance[i+1]+1);
        }
        return distance;
    }

    // Recompute the same plan from independently cropped, padded chunks in reverse
    // order. Include the seam's immediate neighbours in the dry-side seal check.
    private static void checkSeams(Input world, int y, boolean plains) {
        Site s=world.s;
        int pad=world.pad;
        Input raw=new Input(s,y,world.seed,pad);
        for(int oz=s.depth-16;oz>=0;oz-=16) for(int ox=s.width-16;ox>=0;ox-=16) {
            var chunk = new OrogenyWaterTile(s.minX+ox-pad,s.minZ+oz-pad,16+2*pad,16+2*pad);
            short[][] local = new short[chunk.height][chunk.width];
            for(int r=0;r<chunk.height;r++) for(int c=0;c<chunk.width;c++) {
                int z=oz+r,x=ox+c;
                local[r][c]=raw.ground[z][x];
                chunk.surfaceY[r][c]=raw.t.surfaceY[z][x];
                chunk.waterY[r][c]=raw.t.waterY[z][x];
                chunk.downstreamX[r][c]=raw.t.downstreamX[z][x];
                chunk.downstreamZ[r][c]=raw.t.downstreamZ[z][x];
                chunk.channelWidth[r][c]=raw.t.channelWidth[z][x];
                chunk.channelOffset[r][c]=raw.t.channelOffset[z][x];
                chunk.nearMouth[r][c]=raw.t.nearMouth[z][x];
                chunk.isLake[r][c]=raw.t.isLake[z][x];
                chunk.coastalLink[r][c]=raw.t.coastalLink[z][x];
            }
            if(plains) OrogenySpillPolicy.fitPlains(chunk,local,h->h);
            else OrogenySpillPolicy.fitBanks(chunk,local,h->h);
            for(int r=pad;r<pad+16;r++) for(int c=pad;c<pad+16;c++) {
                int z=oz+r,x=ox+c;
                check(chunk.waterY[r][c]==world.t.waterY[z][x]
                        && chunk.surfaceY[r][c]==world.t.surfaceY[z][x],s.id+" chunk seam at "+x+","+z);
                if(chunk.waterY[r][c]!=NONE)continue;
                for(int d=0;d<4;d++) if(chunk.waterY[r+DZ[d]][c+DX[d]]!=NONE)
                    check(OrogenySpillPolicy.bankSealTop(chunk,r,c,r+DZ[d],c+DX[d])
                            ==OrogenySpillPolicy.bankSealTop(world.t,z,x,z+DZ[d],x+DX[d]),"seal seam "+s.id);
            }
        }
    }

    private static List<Map<String,Integer>> control(Site s, int original, int[] bed, int[] source,
                                                     int[] floor, Water grid) {
        List<Map<String,Integer>> rows=new ArrayList<>();
        for(int drop=0;drop<=2;drop++) {
            int line=(3+5*drop)*s.width;
            int walls=0,wet=0,above=0,missing=0;
            for(int x=6;x<=9;x++) {
                int i=line+x,j=i+s.width;
                if(grid.get(i,source[i])==0 || bed[i]!=source[i]-1)missing++;
                if(source[i]<original && grid.get(i,original)!=0) above++;
                if(drop>0 && floor[j]>=original) walls++;
                if(grid.get(j,original)!=0 || grid.get(j,original-1)!=0)wet++;
            }
            rows.add(Map.of("drop",drop,"water",source[line+7],"bed",bed[line+7],"addedWalls",walls,
                    "wetBanks",wet,"rechargedAbove",above,"missing",missing));
        }
        return rows;
    }

    private static Map<String,Object> simulate(Input input, String mode) {
        var s=input.s;
        var t=input.t;
        int n=s.size();
        int[] source=new int[n], bed=new int[n], floor=new int[n], wall=new int[n], wallBase=new int[n];
        int[] flow=new int[n],level=new int[n],oldSource=new int[n],oldBed=new int[n];
        boolean[] plainCells=new boolean[n];
        int[] plainTop=new int[n];
        Arrays.fill(plainTop,NONE);
        for(int[] arr:List.of(wall,wallBase,flow,level))Arrays.fill(arr,NONE);
        for(int i=0;i<n;i++) {
            int x=i%s.width+input.pad, z=i/s.width+input.pad;
            oldSource[i]=t.waterY[z][x];
            oldBed[i]=t.surfaceY[z][x];
        }
        if (mode.equals("B")) OrogenySpillPolicy.lowerSources(t,input.ground,h -> h);
        if (mode.equals("C") || mode.equals("D")) {
            boolean plains=mode.equals("D");
            if(plains) OrogenySpillPolicy.fitPlains(t,input.ground,h -> h);
            else OrogenySpillPolicy.fitBanks(t,input.ground,h -> h);
            checkSeams(input,input.start,plains);
        }
        int blocks=0,cut=0,changed=0,maxDrop=0,maxCut=0,sourceBlocks=0,bankCuts=0;
        int bankFill=0,channelFill=0,fullBedCut=0,restored=0,raised=0,maxRise=0,maxWater=input.start;
        int priorBankCuts=0,extraBankCuts=0,bankRestored=0,plainColumns=0;
        int riverColumns=0,groundGap=0,groundGap2=0,groundGapMax=0,belowGround=0,aboveGround=0;
        for(int i=0;i<n;i++){
            int x=i%s.width+input.pad,z=i/s.width+input.pad;
            source[i]=t.waterY[z][x];
            check(t.originalWaterY(t.minX+x,t.minZ+z)==oldSource[i],"Lost source reference");
            plainCells[i]=t.plainsAdjusted(z,x);
            if(plainCells[i])plainTop[i]=t.plainWaterTargets[z*t.width+x];
            if(plainCells[i] && source[i]!=NONE)plainColumns++;
            bed[i]=t.surfaceY[z][x]==NONE || input.divider(i) ? input.raw(i) : t.surfaceY[z][x];
            floor[i]=bed[i];
            if (source[i]!=NONE) {
                check(source[i]>bed[i] && (source[i]<=oldSource[i] || mode.equals("D")), "source location");
                check(source[i]-bed[i]==oldSource[i]-oldBed[i], "depth");
                maxWater=Math.max(maxWater,source[i]);
                cut+=Math.max(0,oldBed[i]-bed[i]);
                fullBedCut+=Math.max(0,input.raw(i)-bed[i]);
                channelFill+=Math.max(0,bed[i]-input.raw(i));
                restored+=Math.max(0,bed[i]-oldBed[i]);
                if(source[i]>oldSource[i])raised++;
                maxRise=Math.max(maxRise,source[i]-oldSource[i]);
                int gap=Math.abs(input.raw(i)-source[i]);
                groundGap+=gap;
                if(gap>=2)groundGap2++;
                groundGapMax=Math.max(groundGapMax,gap);
                if(input.raw(i)>source[i])belowGround++;
                if(input.raw(i)<source[i])aboveGround++;
                riverColumns++;
                maxCut=Math.max(maxCut, oldBed[i]-bed[i]);
                maxDrop=Math.max(maxDrop, oldSource[i]-source[i]);
                if(source[i]!=oldSource[i])changed++;
                sourceBlocks+=source[i]-bed[i];
            } else if (!t.isLake[z][x]) {
                check(bed[i]<=input.raw(i) || mode.equals("D"),"raised dry ground outside seals");
                bankCuts+=Math.max(0,input.raw(i)-bed[i]);
                bankFill+=Math.max(0,bed[i]-input.raw(i));
                int original=oldBed[i]==NONE || input.divider(i)?input.raw(i):oldBed[i];
                priorBankCuts+=Math.max(0,input.raw(i)-original);
                extraBankCuts+=Math.max(0,original-bed[i]);
                bankRestored+=Math.max(0,Math.min(input.raw(i),bed[i])-original);
                // The fixture has contiguous solid ground. No underground air pockets
                // require filling. Count each distinct above-ground wall block once.
                for(int d=0;d<4;d++) {
                    int r=z+DZ[d],c=x+DX[d];
                    if (t.waterY[r][c]==NONE)continue;
                    int top=OrogenySpillPolicy.bankSealTop(t,z,x,r,c);
                    int bottom=Math.max(bed[i]+1,t.surfaceY[r][c]+(t.fitsBanks()?1:0));
                    if (top<bottom)continue;
                    wall[i]=Math.max(wall[i],top);
                    wallBase[i]=wallBase[i]==NONE ? bottom : Math.min(bottom,wallBase[i]);
                }
                if(wall[i]!=NONE) {
                    floor[i]=wall[i];
                    blocks+=wall[i]-wallBase[i]+1;
                }
            }
        }
        var water=new Water(s,floor,source);
        Map<String,Object> v=new LinkedHashMap<>();
        if(s.control())v.put("before",control(s,input.start,bed,source,floor,water));
        water.run();
        if(s.control())v.put("after",control(s,input.start,bed,source,floor,water));
        int wet=0,recharged=0,extraWater=0,restore=0,open=0;
        int steeperBanks=0,bankRise=0,steeperDry=0,dryRise=0;
        int[] distance=distanceFromWater(s,source);
        int fillColumns=0,fillHeightMax=0,fillReachMax=0;
        int bankGap=0,bankGap2=0,bankGapMax=0,bankEdges=0,rawBankGap=0,rawBankGap2=0;
        int settledGap=0,settledGap2=0,settledGapMax=0;
        int settledBankGap=0,settledBankGap2=0,settledBankGapMax=0;
        for(int i=0;i<n;i++){
            int bottom=Math.max(floor[i],source[i]);
            for(int y=bottom+1;y<=maxWater;y++){
                int fluid=water.get(i,y);
                if(fluid==0)continue;
                flow[i]=y;
                level[i]=Math.abs(fluid);
                if(source[i]==NONE)extraWater++;
            }
            if(source[i]==NONE) {
                if(flow[i]!=NONE)wet++;
                int soil=Math.max(0,bed[i]-input.raw(i))+(wall[i]==NONE?0:wall[i]-wallBase[i]+1);
                if(soil>0) {
                    fillColumns++;
                    fillHeightMax=Math.max(fillHeightMax,soil);
                    fillReachMax=Math.max(fillReachMax,distance[i]);
                }
                // Count each dry/dry edge once. Compare with the unsealed input so
                // pre-existing slopes contribute only the newly added height.
                for(int d: new int[]{0,2}) {
                    int j=s.adj(i,d);
                    if(j<0 || source[j]!=NONE) continue;
                    int before=Math.abs(input.raw(i)-input.raw(j));
                    int after=Math.abs(floor[i]-floor[j]);
                    if(after>before && after>1) steeperDry++;
                    dryRise=Math.max(dryRise,after-before);
                }
                continue;
            }
            check(water.get(i,source[i])==8,"lost source");
            int settled=Math.abs(input.raw(i)-Math.max(source[i],flow[i]));
            settledGap+=settled;
            if(settled>=2)settledGap2++;
            settledGapMax=Math.max(settledGapMax,settled);
            if(source[i]<oldSource[i] && flow[i]!=NONE) {
                recharged++;
                if(water.get(i,oldSource[i])!=0)restore++;
            }
            for(int d=0;d<4;d++){
                int j=s.adj(i,d);
                if(j>=0 && source[j]==NONE) {
                    open+=Math.max(0,source[i]-Math.max(bed[i],floor[j]));
                    int before=Math.max(0,input.raw(j)-oldSource[i]);
                    int after=Math.max(0,floor[j]-source[i]);
                    int rawGap=Math.abs(input.raw(j)-source[i]);
                    int gap=Math.abs(floor[j]-source[i]);
                    int visible=Math.abs(floor[j]-Math.max(source[i],flow[i]));
                    settledBankGap+=visible;
                    if(visible>=2)settledBankGap2++;
                    settledBankGapMax=Math.max(settledBankGapMax,visible);
                    rawBankGap+=rawGap;
                    if(rawGap>=2)rawBankGap2++;
                    bankGap+=gap;
                    if(gap>=2)bankGap2++;
                    bankGapMax=Math.max(bankGapMax,gap);
                    bankEdges++;
                    if(after>before && after>1) steeperBanks++;
                    bankRise=Math.max(bankRise,after-before);
                }
            }
        }
        check(riverColumns>0 && bankEdges>0,"fixture does not include a water edge");
        Map<String,Number> m=new LinkedHashMap<>();
        m.put("riverColumns",riverColumns);
        m.put("groundGapTotal",groundGap);
        m.put("groundGapMean",groundGap/(double)riverColumns);
        m.put("groundGap2",groundGap2);
        m.put("groundGapMax",groundGapMax);
        m.put("belowGround",belowGround);
        m.put("aboveGround",aboveGround);
        m.put("settledGapTotal",settledGap);
        m.put("settledGapMean",settledGap/(double)riverColumns);
        m.put("settledGap2",settledGap2);
        m.put("settledGapMax",settledGapMax);
        m.put("bankEdges",bankEdges);
        m.put("bankGapTotal",bankGap);
        m.put("bankGapMean",bankGap/(double)bankEdges);
        m.put("bankGap2",bankGap2);
        m.put("bankGapMax",bankGapMax);
        m.put("settledBankGapTotal",settledBankGap);
        m.put("settledBankGapMean",settledBankGap/(double)bankEdges);
        m.put("settledBankGap2",settledBankGap2);
        m.put("settledBankGapMax",settledBankGapMax);
        m.put("rawBankGapTotal",rawBankGap);
        m.put("rawBankGapMean",rawBankGap/(double)bankEdges);
        m.put("rawBankGap2",rawBankGap2);
        m.put("fillBlocks",bankFill+channelFill+blocks);
        m.put("fillColumns",fillColumns);
        m.put("fillHeightMax",fillHeightMax);
        m.put("fillReachMax",fillReachMax);
        m.put("priorBankCuts",priorBankCuts);
        m.put("extraBankCuts",extraBankCuts);
        m.put("bankRestored",bankRestored);
        m.put("plainColumns",plainColumns);
        m.put("bankFill",bankFill);
        m.put("channelFill",channelFill);
        m.put("fullBedCut",fullBedCut);
        m.put("bedRestored",restored);
        m.put("raisedColumns",raised);
        m.put("sourceRiseMax",maxRise);
        m.put("addedWalls",blocks);
        m.put("wetBanks",wet);
        m.put("outsideWaterBlocks",extraWater);
        m.put("rechargedAbove",recharged);
        m.put("reachedOldLevel",restore);
        m.put("cutBlocks",cut);
        m.put("bankCuts",bankCuts);
        m.put("higherBankEdges",steeperBanks);
        m.put("extraBankRiseMax",bankRise);
        m.put("higherDrySteps",steeperDry);
        m.put("extraDryRiseMax",dryRise);
        m.put("bedDropMax",maxCut);
        m.put("sourceDropMax",maxDrop);
        m.put("movedColumns",changed);
        m.put("openFaces",open);
        m.put("sourceBlocks",sourceBlocks);
        m.put("disconnected",water.disconnected(source));
        check(water.wetBanks(source)==wet,"dry surface scan mismatch");
        // Preserve the 20-update snapshot. Continue separately to expose delayed
        // source regeneration on very wide rivers, beyond the server comparison.
        for(int step=40;step<=80;step+=20) {
            water.run();
            m.put("wetBanksAt"+step,water.wetBanks(source));
        }
        m.put("disconnectedAt80",water.disconnected(source));
        v.put("bed",bed);
        if(mode.equals("D"))v.put("plainTop",nullable(plainTop));
        v.put("source",nullable(source));
        v.put("wall",nullable(wall));
        v.put("wallBase",nullable(wallBase));
        v.put("flow",nullable(flow));
        v.put("flowLevel",nullable(level));
        v.put("metrics",m);
        if(s.id.equals("healthy"))check(changed==0 && wet==0 && blocks==0 && bankCuts==0, "healthy reach changed");
        if(s.id.equals("mouth") || s.id.equals("lake"))check(changed==0 && bankCuts==0,"protected reach changed");
        return v;
    }

    private static Map<String,Object> scene(Site s, int controlY) {
        Input baseline=new Input(s,controlY);
        int[] ground=new int[s.size()];
        for(int i=0;i<ground.length;i++)ground[i]=baseline.raw(i);
        Map<String,Object> variants=new LinkedHashMap<>();
        for(String mode:List.of("A","B","C","D")) {
            Input in=new Input(s,controlY,0,mode.equals("C")||mode.equals("D")?FIT_PAD:ORIGINAL_PAD);
            for(int i=0;i<ground.length;i++) {
                int x=i%s.width,z=i/s.width;
                check(ground[i]==in.raw(i)
                        && baseline.t.waterY[z+baseline.pad][x+baseline.pad]==in.t.waterY[z+in.pad][x+in.pad]
                        && baseline.t.surfaceY[z+baseline.pad][x+baseline.pad]==in.t.surfaceY[z+in.pad][x+in.pad],
                        "Input drift "+s.id);
            }
            variants.put(mode,simulate(in,mode));
        }
        return Map.of("id",s.id,"title",s.title,"width",s.width,"depth",s.depth,"minX",s.minX,"minZ",s.minZ,
                "ground",ground,"variants",variants);
    }

    private static List<Object> variations(List<Site> sites, int y, boolean holdout) throws Exception {
        var targets=Set.of("single","wide","bend","slope","widen","thin","broad25","broad33","shallow");
        var trials=new ArrayList<Callable<Object>>();
        // New seeds can repeat old terrain. Keep only previously unseen hollows
        // for the additional 112 cases per shape (1,008 independent inputs).
        Set<Relief> used=new HashSet<>();
        List<Integer> seeds=new ArrayList<>();
        for(int seed=1;seed<=48;seed++) {
            used.add(Relief.generate(seed));
            if(!holdout)seeds.add(seed);
        }
        if(holdout)for(int seed=49;seeds.size()<112;seed++) {
            if(used.add(Relief.generate(seed)))seeds.add(seed);
        }
        // The independent draw can miss short notches. Exercise every pair
        // of lengths 1..2 and drops 1..4 away from the ends of the scene.
        Set<Integer> narrow=new HashSet<>(),pairs=new HashSet<>();
        if(holdout)for(int seed=seeds.getLast()+1;narrow.size()<8;seed++) {
            Relief r=Relief.generate(seed);
            if(r.length>2 || r.start<15 || r.start>30 || used.contains(r))continue;
            if(!pairs.add(r.length*10+r.drop))continue;
            used.add(r);
            seeds.add(seed);
            narrow.add(seed);
        }
        for(var s:sites) if(targets.contains(s.id)) {
            for(int seed:seeds) {
                trials.add(()->{
                    Input in=new Input(s,y,seed,FIT_PAD);
                    var metrics=new LinkedHashMap<String,Object>();
                    for(String mode:holdout ? List.of("D") : List.of("A","B","C","D")) {
                        Input trial=mode.equals("C") || holdout ? in : new Input(s,y,seed,mode.equals("D")?FIT_PAD:ORIGINAL_PAD);
                        metrics.put(mode,simulate(trial,mode).get("metrics"));
                    }
                    return Map.of("id",s.id,"seed",seed,"start",in.lowStart,"length",in.lowLength,
                            "drop",in.lowDrop,"metrics",metrics,"shortNotch",narrow.contains(seed));
                });
            }
        }
        var out=new ArrayList<Object>();
        try(var pool=Executors.newFixedThreadPool(4)) {
            for(var item:pool.invokeAll(trials))out.add(item.get());
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        check(FIT_PAD==64,"Update the fitted-bank fixture's recorded halo");
        int y=Integer.parseInt(args[1]);
        List<Site> sites=List.of(new Site("single","한 칸 낮은 강변"),
                new Site("thin","폭 1칸의 개울"),new Site("wide","폭 17칸의 강"),
                new Site("broad25","폭 25칸의 강",48,64,-16,0),
                new Site("broad33","폭 33칸의 강",48,64,-16,0),
                new Site("shallow","수심 한 칸인 강의 급한 단차"),
                new Site("widen","폭 3칸에서 13칸으로 넓어지는 강"),
                new Site("bend","두 번 굽는 강"),new Site("terraces","한 칸에서 네 칸까지 낮아지는 땅"),
                new Site("slope","내리막 물길"),new Site("seam","청크 경계의 좁은 틈"),
                new Site("healthy","수면보다 낮은 곳이 없는 강변"),new Site("deep","여섯 칸 낮은 땅"),
                new Site("mouth","하구 보호 구간"),new Site("lake","호수 보호 구간"),
                new Site("control","서버와 같은 실험 수로 3개",16,16,Integer.parseInt(args[2]),Integer.parseInt(args[3])),
                new Site("flat","완전히 평평한 땅"),
                new Site("notch","작은 홈이 파인 평야"),
                new Site("widePlain","평야의 폭 33칸 강",48,64,-16,0),
                new Site("gentle","완만한 평야 내리막"),
                new Site("carvedPlain","옆의 낮은 땅 때문에 깊어진 개울"),
                new Site("carvedWide","옆의 낮은 땅 때문에 깊어진 넓은 강",48,48,-16,0),
                new Site("steepControl","경사가 급한 산지 대조군"));
        var scenes=new ArrayList<Map<String,Object>>();
        for(var s:sites)scenes.add(scene(s,y));
        var widths=new LinkedHashMap<String,Object>();
        for(String id:List.of("width43","width44","width45")) {
            var s=new Site(id,id,48,80,-16,0);
            widths.put(id,Map.of("C",simulate(new Input(s,y,0,FIT_PAD),"C").get("metrics"),
                    "D",simulate(new Input(s,y,0,FIT_PAD),"D").get("metrics")));
        }
        var gson=new GsonBuilder().serializeNulls().create();
        Files.writeString(Path.of(args[0]),gson.toJson(Map.of("schema",1,"scenes",scenes,
                "variations",variations(sites,y,false),"holdout",variations(sites,y,true),
                "thresholds",widths)),StandardCharsets.UTF_8);
    }

    private static void check(boolean ok,String message) {
        if(!ok) throw new AssertionError(message);
    }
}
