import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.GsonBuilder;
import com.github.xandergos.terraindiffusionmc.hydrology.*;
import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Offline route comparison on shared synthetic heightfields. No game classes or saves. */
public final class RouteExperiment {
    static final int W=96,H=64,MID=32,N=W*H,DEPTH=3;
    static final int[] DX={1,-1,0,0},DZ={0,0,1,-1};
    static final String[] MODES={"D","E","F"};
    record Site(String id,String title) {}
    static final Site[] SITES={
        new Site("valley","굽은 골짜기"),new Site("ridge","앞을 가로막은 언덕"),
        new Site("basin","출구가 높은 분지"),new Site("hollow","강 옆의 낮은 홈"),
        new Site("rolling","완만한 구릉"),new Site("flat","평평한 땅")
    };
    static void check(boolean value,String reason) {
        if(!value)throw new AssertionError(reason);
    }
    static int index(int x,int z){return z*W+x;}
    static double sq(double x){return x*x;}
    static double hill(double x,double z,double cx,double cz,double rx,double rz) {
        return Math.exp(-sq((x-cx)/rx)-sq((z-cz)/rz));
    }
    static int profile(int x) {
        return 88-(int)Math.round(6*Math.clamp((x-14)/67.0,0,1));
    }
    static final class Terrain {
        final Site site;
        final int version,radius;
        final short[][] ground=new short[H][W];
        final int[] raw=new int[N],initial=new int[W];
        Terrain(Site site,int version) {
            this.site=site;
            this.version=version;
            radius=switch(version){case 1->1;case 2->3;default->2;};
            double phase=version*1.93;
            for(int x=0;x<W;x++){
                double u=Math.clamp((x-11)/73.0,0,1);
                double envelope=Math.min(1,Math.min(u,1-u)*5);
                double wave=Math.sin(2*Math.PI*u);
                double center=(12+version)*wave+2*Math.sin(4*Math.PI*u+phase);
                for(int z=0;z<H;z++) {
                    double v=(z-MID)*(version==1?-1:1);
                    double noise=.47*Math.sin(.23*x+.14*v+phase)+.32*Math.cos(.18*x-.35*v+phase);
                    double side=Math.max(0,Math.abs(v)-18)*.24;
                    double detail=switch(site.id) {
                        case "valley" -> .43*Math.max(0,Math.abs(v-center)-radius-1)+.58*noise;
                        case "ridge" -> 8*hill(x,v,45+version*2,-1,12,10)
                                +2*hill(x,v,59,-12,17,7)+.65*noise+side;
                        case "basin" -> -5.5*hill(x,v,33+version,1,13,8)
                                +6.5*hill(x,v,55,-2,10,11)+.6*noise+side;
                        case "hollow" -> -2.6*hill(x,v,48,6+version,23,4)
                                +2.2*hill(x,v,43,-5,21,8)+.6*noise+side;
                        case "rolling" -> 1.55*Math.sin(.14*x+.16*v+phase)+1.25*Math.cos(.16*x-.17*v)
                                +.8*noise+side;
                        case "flat" -> 0;
                        default -> throw new IllegalArgumentException(site.id);
                    };
                    int y=site.id.equals("flat")?84:profile(x)+(int)Math.round(envelope*detail);
                    raw[index(x,z)]=ground[z][x]=(short)y;
                }
                // An eastward control trace on the same landscape. Local depressions
                // affect its level even when the next cross-section climbs again.
                int y=Integer.MAX_VALUE;
                for(int z=MID-radius-1;z<=MID+radius+1;z++)y=Math.min(y,ground[z][x]);
                initial[x]=y;
            }
        }
        OrogenyWaterTile plan() {
            OrogenyWaterTile t=new OrogenyWaterTile(0,0,W,H);
            for(int x=0;x<W;x++)for(int z=MID-radius;z<=MID+radius;z++) {
                t.waterY[z][x]=(short)initial[x];
                t.surfaceY[z][x]=(short)(initial[x]-DEPTH);
                t.channelWidth[z][x]=2*radius+1;
                t.channelOffset[z][x]=Math.abs(z-MID)/(radius+.5f);
                t.downstreamX[z][x]=1;
            }
            return t;
        }
        String label(String key){return site.id+" version "+version+" "+key;}
    }

    static int addRun(boolean active,int[] run,int side) {
        run[side]=active?run[side]+1:0;
        return run[side];
    }
    static Integer[] values(int[] a){
        Integer[] v=new Integer[a.length];
        for(int i=0;i<a.length;i++)if(a[i]!=NONE)v[i]=a[i];
        return v;
    }
    static final class Model {
        final Terrain in;
        final String mode;
        final OrogenyWaterTile t;
        final int[] bed=new int[N],source=new int[N],wall=new int[N],wallBase=new int[N],floor=new int[N];
        final int[] flow=new int[N],flowLevel=new int[N],center=new int[W];
        final Map<String,Number> metrics=new LinkedHashMap<>();
        Model(Terrain in,String mode) {
            this.in=in;
            this.mode=mode;
            t=in.plan();
            for(int[] a:List.of(wall,wallBase,flow,flowLevel))Arrays.fill(a,NONE);
            if(mode.equals("D"))OrogenySpillPolicy.fitPlains(t,in.ground,y->y);
            else {
                ValleyRoute.route(t,in.ground);
                if(mode.equals("F"))ValleyBanks.blend(t,in.ground);
            }
            int maxWater=fill();
            settle(maxWater);
            edges();
        }
        int fill() {
            int bedCut=0,channelFill=0,bankCuts=0,bankFill=0,walls=0,maxWater=0,sourceBlocks=0;
            int depthMin=Integer.MAX_VALUE,depthMax=0,columnCount=0,pressureWalls=0;
            int above=0,aboveMax=0,aboveBlocks=0;
            for(int x=0;x<W;x++) {
                int left=H,right=-1,count=0;
                for(int z=0;z<H;z++) {
                    int i=index(x,z),ground=in.raw[i];
                    check(in.ground[z][x]==ground,in.label(mode)+" changed terrain input");
                    int top=t.surfaceY[z][x]==NONE?ground:t.surfaceY[z][x];
                    floor[i]=bed[i]=top;
                    source[i]=t.waterY[z][x];
                    if(source[i]!=NONE) {
                        left=Math.min(left,z);
                        right=Math.max(right,z);
                        count++;
                        maxWater=Math.max(maxWater,source[i]);
                        int depth=source[i]-bed[i];
                        check(depth==DEPTH,in.label(mode)+" depth at "+x+","+z);
                        depthMin=Math.min(depthMin,depth);
                        depthMax=Math.max(depthMax,depth);
                        bedCut+=Math.max(0,ground-bed[i]);
                        channelFill+=Math.max(0,bed[i]-ground);
                        sourceBlocks+=depth;
                        int rise=Math.max(0,source[i]-ground);
                        if(rise>0)above++;
                        aboveMax=Math.max(aboveMax,rise);
                        aboveBlocks+=rise;
                        columnCount++;
                        continue;
                    }
                    bankCuts+=Math.max(0,ground-top);
                    bankFill+=Math.max(0,top-ground);
                    if(mode.equals("F"))continue; // The blend owns the entire shore.
                    int direct=NONE;
                    for(int d=0;d<4;d++) {
                        int xx=x+DX[d],zz=z+DZ[d];
                        if(xx<0||xx>=W||zz<0||zz>=H||t.waterY[zz][xx]==NONE)continue;
                        direct=Math.max(direct,t.waterY[zz][xx]);
                        int seal=OrogenySpillPolicy.bankSealTop(t,z,x,zz,xx);
                        // E uses the same one-block head allowance as the blend.
                        if(mode.equals("E"))seal=Math.max(seal,Math.min(t.waterY[zz][xx]+1,ValleyFlowBridge.pressure(t,zz,xx)));
                        int low=Math.max(top+1,t.surfaceY[zz][xx]+1);
                        if(seal<low)continue;
                        wall[i]=Math.max(wall[i],seal);
                        wallBase[i]=wallBase[i]==NONE?low:Math.min(wallBase[i],low);
                    }
                    if(wall[i]!=NONE) {
                        floor[i]=wall[i];
                        walls+=wall[i]-wallBase[i]+1;
                        pressureWalls+=Math.max(0,wall[i]-Math.max(direct,wallBase[i]-1));
                    }
                }
                check(count==2*in.radius+1 && right-left+1==count,in.label(mode)+" width at "+x);
                center[x]=(left+right)/2;
                check(x==0||Math.abs(center[x]-center[x-1])<=1,in.label(mode)+" nonadjacent route");
                if(mode.equals("D"))check(center[x]==MID,"Reference moved");
                if(x==0||x==W-1)check(center[x]==MID && source[index(x,MID)]==in.initial[x],
                        in.label(mode)+" endpoint "+x+" expected "+in.initial[x]+" got "+source[index(x,MID)]);
            }
            metrics.put("riverColumns",columnCount);
            metrics.put("sourceBlocks",sourceBlocks);
            metrics.put("aboveGround",above);
            metrics.put("aboveGroundMax",aboveMax);
            metrics.put("aboveGroundBlocks",aboveBlocks);
            metrics.put("fullBedCut",bedCut);
            metrics.put("bankCuts",bankCuts);
            metrics.put("channelFill",channelFill);
            metrics.put("bankFill",bankFill);
            metrics.put("dryFillTotal",bankFill+walls);
            metrics.put("addedWalls",walls);
            metrics.put("pressureWalls",pressureWalls);
            metrics.put("fillBlocks",bankFill+walls+channelFill);
            metrics.put("totalEarthwork",bedCut+bankCuts+channelFill+bankFill+walls);
            metrics.put("minDepth",depthMin);
            metrics.put("maxDepth",depthMax);
            return maxWater;
        }
        void settle(int maxWater) {
            var water=new ValleyFlowBridge(W,H,floor,source);
            water.advance();
            int extra=0,recharged=0,groundGap=0,settledGap=0,high=0,settledHigh=0;
            for(int i=0;i<N;i++) {
                for(int y=Math.max(floor[i],source[i])+1;y<=maxWater;y++) {
                    int amount=water.get(i,y);
                    if(amount==0)continue;
                    flow[i]=y;
                    flowLevel[i]=Math.abs(amount);
                    if(source[i]==NONE)extra++;
                }
                if(source[i]==NONE)continue;
                if(flow[i]!=NONE)recharged++;
                int a=Math.abs(source[i]-in.raw[i]),b=Math.abs(top(i)-in.raw[i]);
                groundGap+=a;
                settledGap+=b;
                if(a>=2)high++;
                if(b>=2)settledHigh++;
            }
            double river=metrics.get("riverColumns").doubleValue();
            metrics.put("groundGapMean",groundGap/river);
            metrics.put("settledGapMean",settledGap/river);
            metrics.put("groundGap2",high);
            metrics.put("settledGap2",settledHigh);
            metrics.put("outsideWaterBlocks",extra);
            metrics.put("rechargedAbove",recharged);
            metrics.put("wetBanks",water.wet());
            metrics.put("disconnected",water.disconnected());
            for(int step=40;step<=80;step+=20) {
                water.advance();
                metrics.put("wetBanksAt"+step,water.wet());
            }
            metrics.put("disconnectedAt80",water.disconnected());
        }
        int top(int i){return Math.max(source[i],flow[i]);}
        void edges() {
            int gap=0,gap2=0,settled2=0,edgeCount=0,higherDry=0,peak=0;
            int up=0,afterUp=0,moved=0,detour=0,offset=0,longest=0,longestSettled=0,longestWall=0;
            int raisedRun=0,cliffRun=0,raisedCells=0,cliffCells=0;
            double length=0;
            int[] runs=new int[2],wallRuns=new int[2],afterRuns=new int[2];
            int[] raisedRuns=new int[2],cliffRuns=new int[2];
            for(int x=0;x<W;x++) {
                int j=index(x,center[x]),move=Math.abs(center[x]-MID);
                if(move>0)moved++;
                detour=Math.max(detour,move);
                offset+=move;
                if(x>0) {
                    int prev=index(x-1,center[x-1]);
                    if(source[j]>source[prev])up++;
                    if(top(j)>top(prev))afterUp++;
                    length+=Math.hypot(1,center[x]-center[x-1]);
                }
                for(int side=0;side<2;side++) {
                    int dir=side*2-1;
                    int wet=index(x,center[x]+dir*in.radius),dry=wet+dir*W;
                    int outside=dry+dir*W;
                    boolean raised=floor[dry]>in.raw[dry];
                    boolean cliff=outside>=0 && outside<N && Math.abs(floor[dry]-floor[outside])>=2;
                    if(raised)raisedCells++;
                    if(cliff)cliffCells++;
                    raisedRun=Math.max(raisedRun,addRun(raised,raisedRuns,side));
                    cliffRun=Math.max(cliffRun,addRun(cliff,cliffRuns,side));
                    longest=Math.max(longest,addRun(Math.abs(floor[dry]-source[wet])>=2,runs,side));
                    longestSettled=Math.max(longestSettled,addRun(Math.abs(floor[dry]-top(wet))>=2,afterRuns,side));
                    longestWall=Math.max(longestWall,addRun(wall[dry]!=NONE,wallRuns,side));
                }
                for(int z=0;z<H;z++) {
                    int i=index(x,z);
                    if(source[i]!=NONE)continue;
                    for(int d=0;d<4;d++) {
                        int xx=x+DX[d],zz=z+DZ[d];
                        if(xx<0||xx>=W||zz<0||zz>=H)continue;
                        int k=index(xx,zz);
                        if(source[k]==NONE) {
                            if(k>i && Math.abs(floor[i]-floor[k])>Math.max(1,Math.abs(in.raw[i]-in.raw[k])))higherDry++;
                        } else {
                            int height=Math.abs(floor[i]-source[k]);
                            gap+=height;
                            edgeCount++;
                            peak=Math.max(peak,height);
                            if(height>=2)gap2++;
                            if(Math.abs(floor[i]-top(k))>=2)settled2++;
                        }
                    }
                }
            }
            metrics.put("uphillSteps",up);
            metrics.put("settledUphillSteps",afterUp);
            metrics.put("movedSections",moved);
            metrics.put("maxDetour",detour);
            metrics.put("meanDetour",offset/(double)W);
            metrics.put("routeLength",length);
            metrics.put("bankGapMean",gap/(double)edgeCount);
            metrics.put("bankGap2",gap2);
            metrics.put("bankGapMax",peak);
            metrics.put("settledBankGap2",settled2);
            metrics.put("higherDrySteps",higherDry);
            metrics.put("longestBankStep",longest);
            metrics.put("longestSettledBankStep",longestSettled);
            metrics.put("longestWall",longestWall);
            metrics.put("longestRaisedBank",raisedRun);
            metrics.put("longestDryCliff",cliffRun);
            metrics.put("raisedBankCells",raisedCells);
            metrics.put("dryCliffCells",cliffCells);
        }
        Map<String,Object> view() {
            return Map.of("bed",bed,"source",values(source),"flow",values(flow),"flowLevel",values(flowLevel),
                    "wall",values(wall),"wallBase",values(wallBase),"metrics",metrics,"center",center);
        }
    }

    static Map<String,Object> experiment(Terrain in) {
        var variants=new TreeMap<String,Object>();
        int[] routed=null;
        for(String mode:MODES) {
            Model m=new Model(in,mode);
            if(mode.equals("E"))routed=m.source;
            if(mode.equals("F"))check(Arrays.equals(routed,m.source),"Bank blend changed the river");
            variants.put(mode,in.version==0?m.view():m.metrics);
        }
        if(in.version!=0)return Map.of("id",in.site.id,"version",in.version,"channelWidth",2*in.radius+1,"metrics",variants);
        return Map.of("id",in.site.id,"title",in.site.title,"minX",0,"minZ",0,"width",W,"depth",H,
                "ground",in.raw,"variants",variants,"initial",in.initial);
    }
    public static void main(String[] args)throws Exception {
        List<Object> scenes=new ArrayList<>(),variations=new ArrayList<>();
        for(Site site:SITES)for(int version=0;version<3;version++) {
            var sample=experiment(new Terrain(site,version));
            (version==0?scenes:variations).add(sample);
        }
        Files.writeString(Path.of(args[0]),new GsonBuilder().serializeNulls().create().toJson(
                Map.of("schema",1,"scenes",scenes,"variations",variations)),StandardCharsets.UTF_8);
    }
}
