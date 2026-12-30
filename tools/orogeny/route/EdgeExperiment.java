import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.google.gson.GsonBuilder;
import com.github.xandergos.terraindiffusionmc.hydrology.*;
import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Re-test the exact valley experiment's positions. No variant gets a wall pass. */
public final class EdgeExperiment {
    static final int W=RouteExperiment.W,H=RouteExperiment.H,N=W*H;
    static void check(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
    }

    private static boolean[] affected(RouteExperiment.Model f) {
        boolean[] targets=new boolean[N];
        // Select once from F, before reverting the bank. No diagonals or iterative expansion.
        for(int i=0;i<N;i++) {
            if(f.source[i]!=NONE || f.bed[i]==f.in.raw[i])continue;
            for(int d=0;d<4;d++) {
                int x=i%W+RouteExperiment.DX[d],z=i/W+RouteExperiment.DZ[d];
                if(x>=0&&x<W&&z>=0&&z<H&&f.source[z*W+x]!=NONE)targets[z*W+x]=true;
            }
        }
        return targets;
    }
    static boolean[][] grid(boolean[] flat) {
        boolean[][] rows=new boolean[H][W];
        for(int z=0;z<H;z++)System.arraycopy(flat,z*W,rows[z],0,W);
        return rows;
    }

    static final class Trial {
        final RouteExperiment.Model ref,m;
        final String mode;
        final boolean[] selected,lowered=new boolean[N],refillSource=new boolean[N];
        final int[] original=new int[N];
        final Map<String,Number> result;
        final int maxWater;
        Trial(RouteExperiment.Model reference,boolean[] selection,String mode)throws Exception {
            ref=reference;
            selected=selection;
            this.mode=mode;
            // Keep the original reference immutable. Reuse the model's display,
            // settlement and slope measurements with a separate set of arrays.
            m=new RouteExperiment.Model(ref.in,"F");
            result=m.metrics;
            result.clear();
            Arrays.fill(m.flow,NONE);
            Arrays.fill(m.flowLevel,NONE);
            var in=ref.in;
            OrogenyWaterTile t=in.plan();
            ValleyRoute.route(t,in.ground);
            for(int i=0;i<N;i++) {
                int z=i/W,x=i%W;
                check(ref.source[i]==t.waterY[z][x],"Route drift");
                if(ref.source[i]!=NONE)check(t.surfaceY[z][x]==ref.bed[i],"Bed drift");
            }
            int status=0;
            if(mode.equals("F")) ValleyBanks.blend(t,in.ground);
            if(mode.equals("G")||mode.equals("H")) {
                for(int i=0;i<N;i++)if(selected[i]) {
                    int z=i/W,x=i%W;
                    t.waterY[z][x]--;
                    if(mode.equals("H"))t.surfaceY[z][x]--;
                }
            }
            // Optional experimental classes are loaded only in the full comparison.
            if(mode.equals("I")||mode.equals("L")) {
                status=(int)Class.forName("ValleyInset").getMethod("adjust",OrogenyWaterTile.class,
                        short[][].class,boolean[][].class).invoke(null,t,in.ground,grid(selected));
            }
            if(mode.equals("K")||mode.equals("L")) {
                Class.forName("ContourBanks").getMethod("blend",OrogenyWaterTile.class,short[][].class)
                        .invoke(null,t,in.ground);
            }
            result.put("insetFailed",status<0?1:0);
            maxWater=place(t);
            m.settle(maxWater);
            m.edges();
            inspect();
        }
        int place(OrogenyWaterTile t) {
            int selectedCount=0,lowerCount=0,changedEnds=0,moved=0,maxMove=0,above=0,aboveMax=0,aboveBlocks=0;
            int minDepth=Integer.MAX_VALUE,maxDepth=0,bedCut=0,bankCut=0,bedFill=0,bankFill=0;
            int columns=0,sources=0,deepest=0,top=0;
            for(int x=0;x<W;x++) {
                int first=H,last=-1,count=0;
                for(int z=0;z<H;z++)if(t.waterY[z][x]!=NONE){
                    first=Math.min(first,z);
                    last=z;
                    count++;
                }
                check(count==ref.in.radius*2+1&&last-first+1==count,mode+" width at "+x);
                m.center[x]=(first+last)/2;
                int shift=m.center[x]-ref.center[x];
                if(shift!=0)moved++;
                maxMove=Math.max(maxMove,Math.abs(shift));
                for(int z=0;z<H;z++) {
                    int i=z*W+x, raw=ref.in.raw[i];
                    check(ref.in.ground[z][x]==raw,"Input modified");
                    if(selected[i])selectedCount++;
                    int y=m.source[i]=t.waterY[z][x];
                    int b=m.bed[i]=m.floor[i]=t.surfaceY[z][x]==NONE?raw:t.surfaceY[z][x];
                    if(y==NONE){
                        if("UGHI".contains(mode))check(b==raw,"Unexpected dry correction "+mode);
                        bankCut+=Math.max(0,raw-b);
                        bankFill+=Math.max(0,b-raw);
                        continue;
                    }
                    int prior=i-shift*W;
                    original[i]=ref.source[prior];
                    check(original[i]!=NONE && b<y,"Missing water");
                    if(x==0||x==W-1) {
                        if(shift!=0 || y!=original[i] || b!=ref.bed[prior])changedEnds++;
                    }
                    int depth=y-b;
                    if(!mode.equals("G"))check(depth==RouteExperiment.DEPTH,"Depth changed "+mode);
                    lowered[i]=y<original[i];
                    if(lowered[i])lowerCount++;
                    if(mode.equals("G")||mode.equals("H")) {
                        check(shift==0 && y==original[i]-(selected[i]?1:0),"Unplanned source");
                        check(b==ref.bed[i]-(selected[i]&&mode.equals("H")?1:0),"Unplanned cut");
                    }
                    minDepth=Math.min(minDepth,depth);
                    maxDepth=Math.max(maxDepth,depth);
                    deepest=Math.max(deepest,original[i]-y);
                    top=Math.max(top,y);
                    bedCut+=Math.max(0,raw-b);
                    bedFill+=Math.max(0,b-raw);
                    int rise=Math.max(0,y-raw);
                    if(rise>0)above++;
                    aboveMax=Math.max(aboveMax,rise);
                    aboveBlocks+=rise;
                    sources+=depth;
                    columns++;
                }
            }
            if(!mode.equals("G")&&!mode.equals("H"))check(changedEnds==0,mode+" moved an endpoint");
            result.put("endpointChanges",changedEnds);
            result.put("routeShiftSections",moved);
            result.put("routeShiftMax",maxMove);
            result.put("riverColumns",columns);
            result.put("sourceBlocks",sources);
            result.put("aboveGround",above);
            result.put("aboveGroundMax",aboveMax);
            result.put("aboveGroundBlocks",aboveBlocks);
            result.put("fullBedCut",bedCut);
            result.put("extraBedCut",bedCut-ref.metrics.get("fullBedCut").intValue());
            result.put("bankCuts",bankCut);
            result.put("channelFill",bedFill);
            result.put("bankFill",bankFill);
            result.put("dryFillTotal",bankFill);
            result.put("addedWalls",0);
            result.put("pressureWalls",0);
            result.put("fillBlocks",bedFill+bankFill);
            result.put("totalEarthwork",bedCut+bedFill+bankCut+bankFill);
            result.put("minDepth",minDepth);
            result.put("maxDepth",maxDepth);
            result.put("selectedColumns",selectedCount);
            result.put("loweredColumns",lowerCount);
            result.put("sourceDropMax",deepest);
            return top;
        }
        private void record(String key,int step,int value) {
            result.put(key+"At"+step,value);
            if(step==20)result.put(key,value);
        }
        void inspect(){
            var probe=new EdgeFlowBridge(W,H,m.floor,m.source);
            int peak=0,peakTick=0,first=-1;
            boolean[] seen=new boolean[N];
            for(int step=0;step<=80;step++) {
                if(step!=0)probe.step();
                int wet=probe.wet();
                if(wet>peak){peak=wet;peakTick=step*5;}
                if(wet>0){
                    if(first<0)first=step*5;
                    for(int i=0;i<N;i++)if(!seen[i] && m.source[i]==NONE) {
                        for(int y=m.floor[i]+1;y<=maxWater;y++)if(probe.get(i,y)!=0) {seen[i]=true;break;}
                    }
                }
                result.put("sampleWet"+step,wet);
                if(step%20!=0)continue;
                int restored=0,flowing=0,falling=0,refilled=0,extraSources=0,waterBlocks=0;
                int uplifts=0,prev=Integer.MAX_VALUE;
                for(int i=0;i<N;i++){
                    int y0=Math.max(m.source[i],m.floor[i]),surface=m.source[i];
                    if(lowered[i]) {
                        int v=probe.get(i,original[i]);
                        if(v==8){restored++;if(step==20)refillSource[i]=true;}
                        else if(v==-8)falling++;
                        else if(v>0)flowing++;
                        if(v!=0)refilled++;
                    }
                    for(int y=y0+1;y<=maxWater;y++) {
                        int v=probe.get(i,y);
                        if(v==0)continue;
                        if(m.source[i]==NONE) {
                            waterBlocks++;
                            if(v==8)extraSources++;
                        }
                        surface=y;
                    }
                    if(step==20)check(surface==Math.max(m.source[i],m.flow[i]),"Displayed water mismatch");
                }
                for(int x=0;x<W;x++) {
                    int i=m.center[x]*W+x,y=m.source[i];
                    while(y<maxWater && probe.get(i,y+1)!=0)y++;
                    if(y>prev)uplifts++;
                    prev=y;
                }
                record("wetBanks",step,wet);
                record("disconnected",step,probe.disconnected());
                record("outsideWaterBlocks",step,waterBlocks);
                record("outsideSourceBlocks",step,extraSources);
                record("reachedOldLevel",step,refilled);
                record("restoredSources",step,restored);
                record("restoredFlow",step,flowing+falling);
                record("restoredFalling",step,falling);
                record("settledUphillSteps",step,uplifts);
            }
            int ever=0;
            for(boolean b:seen)if(b)ever++;
            result.put("wetBanksEver",ever);
            result.put("wetBanksPeak",peak);
            result.put("wetBanksPeakTick",peakTick);
            result.put("firstLeakTick",first);
        }

        Map<String,Object> view(){
            Map<String,Object> v=new TreeMap<>(m.view());
            v.put("selected",selected);
            v.put("lowered",lowered);
            v.put("refillSource",refillSource);
            return v;
        }
    }
    static Map<String,Object> scene(RouteExperiment.Terrain terrain,String modes)throws Exception {
        var f=new RouteExperiment.Model(terrain,"F");
        boolean[] mask=affected(f);
        var out=new LinkedHashMap<String,Object>();
        Trial inset=null;
        for(char letter:modes.toCharArray()) {
            String mode=String.valueOf(letter);
            var trial=new Trial(f,mask,mode);
            if(letter=='I')inset=trial;
            if(letter=='K')check(Arrays.equals(f.source,trial.m.source),"K changed route");
            if(letter=='L')check(Arrays.equals(inset.m.source,trial.m.source),"L changed route");
            out.put(mode,terrain.version==0?trial.view():trial.result);
        }
        if(terrain.version!=0)return Map.of("id",terrain.site.id(),"version",terrain.version,
                "channelWidth",2*terrain.radius+1,"metrics",out);
        return Map.of("id",terrain.site.id(),"title",terrain.site.title(),"minX",0,"minZ",0,"width",W,
                "depth",H,"ground",terrain.raw,"variants",out,"initial",terrain.initial);
    }
    public static void main(String[] args)throws Exception {
        var scenes=new ArrayList<Object>();
        var variations=new ArrayList<Object>();
        for(var site:RouteExperiment.SITES)for(int v=0;v<3;v++) {
            var result=scene(new RouteExperiment.Terrain(site,v),args[1]);
            (v==0?scenes:variations).add(result);
        }
        var output=Map.of("scenes",scenes,"variations",variations,"schema",1);
        Files.writeString(Path.of(args[0]),new GsonBuilder().serializeNulls().create().toJson(output),StandardCharsets.UTF_8);
    }
}
