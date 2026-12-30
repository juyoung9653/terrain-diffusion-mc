package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenySpillPolicy;
import com.github.xandergos.terraindiffusionmc.world.river.OrogenyRiverWaterPlacer;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

/** Field trial on new, isolated worlds. The scout plan is never counted as observed blocks. */
@EventBusSubscriber(modid="terrain_diffusion_mc", bus=EventBusSubscriber.Bus.GAME)
public final class OrogenyAudit {
    private static final Gson JSON = new Gson();
    private static final int NONE = OrogenyWaterTile.NONE;
    private static final int[][] SIDES = {{1,0},{-1,0},{0,1},{0,-1}};
    private static final int[][] TARGETS = {
        {126772,-146430},{126902,-146173},{95279,-110365},{115484,-98301},
        {0,0},{849,-985},{840,-1449},{7904,-3564}
    };
    record Site(String kind,int x,int z) {}
    record Point(int x,int z) {
        Point offset(int dx,int dz) { return new Point(x+dx,z+dz); }
        BlockPos at(int y) { return new BlockPos(x,y,z); }
    }
    record Plan(int base,int meters,int bed,int water,int original,boolean lower,boolean mouth,
                boolean link,boolean lake,int dx,int dz,int originalBed,boolean plainsAdjusted,
                boolean contours,int contourTarget) {
        boolean river() { return water!=NONE && !lake; }
        boolean ocean() { return water==NONE && !lake && meters<0 && base<62 && (bed==NONE || bed<62); }
        int floor() { return bed==NONE?base:bed; }
    }
    record Bank(int x,int z,int base,int meters,int target,int y,String block,boolean solid,
                boolean wet,boolean source,boolean raised,boolean open,int observedTop,int contourTarget) {}
    record Column(int x,int z,Plan plan,int actualWater,int actualBed,String surface,String floor,
                  boolean source,boolean solid,boolean through,boolean connected,
                  SurfaceRiverCurrents.Entry current,double flowX,double flowZ,List<Bank> banks) {}
    private final Map<String,Object> report=new LinkedHashMap<>();
    private final Set<ChunkPos> chunks=new LinkedHashSet<>();
    private final Set<Point> area=new LinkedHashSet<>();
    private final Map<Point,Plan> plans=new HashMap<>();
    private final Set<ChunkPos> forced=new LinkedHashSet<>();
    private ChunkPos control;
    private OrogenyWaterTile synthetic;
    private ChunkPos flatControl;
    private OrogenyWaterTile flatTile;
    private int testY;
    private static void require(boolean valid,String why) {
        if (!valid) throw new IllegalStateException(why);
    }
    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if (Boolean.getBoolean("td.orogeny.probe") && event.getLevel() instanceof ServerLevel level)
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0,level.getServer());
    }
    @SubscribeEvent public static void start(ServerStartedEvent event) {
        if (!Boolean.getBoolean("td.orogeny.probe")) return;
        Thread worker=new Thread(()->new OrogenyAudit().run(event.getServer()),"orogeny-audit");
        worker.setDaemon(true);
        worker.start();
    }
    private static Plan plan(Point p) {
        var t=LocalTerrainProvider.getOrogenyWaterTile(p.x,p.z);
        if (t==null) return new Plan(LocalTerrainProvider.getOrogenyBaseGroundY(p.x,p.z),
            LocalTerrainProvider.getOrogenyBaseMeters(p.x,p.z),NONE,NONE,NONE,false,false,false,false,0,0,NONE,false,false,NONE);
        int x=p.x-t.minX,z=p.z-t.minZ;
        return new Plan(LocalTerrainProvider.getOrogenyBaseGroundY(p.x,p.z),
            LocalTerrainProvider.getOrogenyBaseMeters(p.x,p.z),t.surfaceY[z][x],t.waterY[z][x],
            t.originalWaterY(p.x,p.z),t.bankDrop(z,x)>0,t.nearMouth[z][x],t.coastalLink[z][x],
            t.isLake[z][x],t.downstreamX[z][x],t.downstreamZ[z][x],
            t.waterY[z][x]==NONE?NONE:t.surfaceY[z][x]+t.bankDrop(z,x),t.plainsAdjusted(z,x),
            t.fitsContours(),t.fitsContours()?t.contourBank(z,x):NONE);
    }
    // Repeat the known natural reach and mouth in the new world, then look for one
    // additional lowland reach. Only the subsequently loaded blocks count as observations.
    private List<Site> plainsSites() {
        List<Site> sites=new ArrayList<>(List.of(new Site("channel",126937,-145682),new Site("mouth",95111,-110414)));
        Set<String> searched=new LinkedHashSet<>();
        Site best=null;
        int highScore=-1, candidates=0;
        outer: for (int[] anchor:TARGETS) for (int n=0;n<5;n++) {
            int ax=anchor[0]+(n==0?0:256*SIDES[n-1][0]),az=anchor[1]+(n==0?0:256*SIDES[n-1][1]);
            if (!searched.add(Math.floorDiv(ax,256)+","+Math.floorDiv(az,256))) continue;
            OrogenyWaterTile t=LocalTerrainProvider.getOrogenyWaterTile(ax,az);
            if (t==null) continue;
            int halo=OrogenySpillPolicy.FITTED_BANK_HALO;
            for(int z=halo;z<t.height-halo;z++) for(int x=halo;x<t.width-halo;x++) {
                int water=t.waterY[z][x];
                if (water<=62 || water>115 || t.isLake[z][x] || t.nearMouth[z][x]
                     || (t.downstreamX[z][x]|t.downstreamZ[z][x])==0) continue;
                int wx=t.minX+x,wz=t.minZ+z;
                if (sites.stream().anyMatch(s->Math.max(Math.abs(s.x-wx),Math.abs(s.z-wz))<44)) continue;
                boolean edge=false;
                for(int[] d:SIDES) if(t.waterY[z+d[1]][x+d[0]]==NONE && !t.isLake[z+d[1]][x+d[0]]) edge=true;
                if (!edge) continue;
                // Use uncarved terrain at 25 locations, including both banks.
                int min=Integer.MAX_VALUE,max=Integer.MIN_VALUE;
                for(int dz=-4;dz<=4;dz+=2) for(int dx=-4;dx<=4;dx+=2) {
                    int h=LocalTerrainProvider.getOrogenyBaseGroundY(wx+dx,wz+dz);
                    min=Math.min(min,h);max=Math.max(max,h);
                }
                if (max-min>2 || min<62) continue;
                candidates++;
                int gap=LocalTerrainProvider.getOrogenyBaseGroundY(wx,wz)-t.originalWaterY(wx,wz);
                int score=(t.plainsAdjusted(z,x)?100:0)+(t.bankDrop(z,x)<0?60:0)
                    +(2-(max-min))*5+Math.clamp(gap,0,5)*3+Math.max(0,10-(water-62)/3);
                if (score>highScore) {
                    highScore=score;
                    best=new Site("flat",wx,wz);
                    report.put("scoutGroundRange",List.of(min,max));
                }
            }
            if(highScore>=160) break outer;
        }
        report.put("scoutedTiles",searched);
        report.put("scoutCandidates",candidates);
        if (best!=null) sites.add(best);
        return sites;
    }
    private List<Site> choose() throws Exception {
        String reference=System.getProperty("td.orogeny.plan");
        if (reference!=null) {
            var saved=JsonParser.parseString(Files.readString(Path.of(reference))).getAsJsonObject();
            var anchors=JSON.fromJson(saved.get("scoutOrder"),Point[].class);
            for(Point p:anchors) LocalTerrainProvider.getOrogenyWaterTile(p.x,p.z);
            report.put("scoutOrder",anchors);
            return List.of(JSON.fromJson(saved.get("sites"), Site[].class));
        }
        Site risk=null,river=null,mouth=null,link=null;
        int bestRisk=-1,bestDepth=0;
        Set<String> searched=new LinkedHashSet<>();
        List<Point> order=new ArrayList<>();
        report.put("scoutOrder",order);
        for (int[] anchor:TARGETS) {
            for (int n=0;n<5;n++) {
                int x0=anchor[0]+(n==0?0:256*SIDES[n-1][0]),z0=anchor[1]+(n==0?0:256*SIDES[n-1][1]);
                if (!searched.add(Math.floorDiv(x0,256)+","+Math.floorDiv(z0,256))) continue;
                order.add(new Point(x0,z0));
                OrogenyWaterTile t=LocalTerrainProvider.getOrogenyWaterTile(x0,z0);
                if (t==null) continue;
                int wet=0;
                for(int z=32;z<t.height-32;z++) for(int x=32;x<t.width-32;x++) {
                    int water=t.waterY[z][x];
                    if (water==NONE || t.isLake[z][x] || (t.downstreamX[z][x]|t.downstreamZ[z][x])==0) continue;
                    int wx=t.minX+x,wz=t.minZ+z;
                    wet++;
                    if (t.coastalLink[z][x] && link==null) link=new Site("outlet",wx,wz);
                    if (t.nearMouth[z][x] && water==62 && mouth==null) mouth=new Site("mouth",wx,wz);
                    if (water<=62 || t.nearMouth[z][x]) continue;
                    int depth=water-t.surfaceY[z][x];
                    if (depth>bestDepth) {
                        bestDepth=depth;
                        river=new Site("channel",wx,wz);
                    }
                    for(int[] d:SIDES) {
                        int a=z+d[1],b=x+d[0];
                        if (t.waterY[a][b]!=NONE || t.isLake[a][b]) continue;
                        int base=LocalTerrainProvider.getOrogenyBaseGroundY(wx+d[0],wz+d[1]);
                        int bank=t.surfaceY[a][b]==NONE?base:t.surfaceY[a][b];
                        if (bank<62 || bank>=water) continue;
                        int score=(bank==water-1?100:60)
                            +(base==water-1?10:0)+(depth==1?5:0);
                        if (score>bestRisk) {
                            bestRisk=score;
                            risk=new Site("low_bank",wx,wz);
                        }
                    }
                }
                System.out.println("[OG] scout "+t.minX+","+t.minZ+" wet="+wet+" bank="+risk+" river="+river+" outlet="+link);
                if (bestRisk>=60 && river!=null && link!=null) break;
            }
            if (bestRisk>=60 && river!=null && (link!=null || searched.size()>=12)) break;
        }
        report.put("scoutedTiles",searched);
        List<Site> sites=new ArrayList<>();
        if (risk!=null) sites.add(risk);
        if (river!=null) sites.add(river);
        if (link!=null || mouth!=null) sites.add(link!=null?link:mouth);
        require(!sites.isEmpty(),"No routed water in bounded search");
        return sites;
    }
    private void select(List<Site> sites) {
        for (Site s:sites) {
            if (s.kind.equals("shore") || s.kind.equals("sand")) {
                for (int dx=-1; dx<=1; dx++) chunks.add(new ChunkPos((s.x+dx)>>4,s.z>>4));
                continue;
            }
            int radius=s.kind.equals("bedControl")?3:s.kind.equals("outlet") || s.kind.equals("mouth")?15:10;
            for(int z=s.z-radius;z<=s.z+radius;z++) for(int x=s.x-radius;x<=s.x+radius;x++) {
                Point p=new Point(x,z);
                plans.computeIfAbsent(p,OrogenyAudit::plan);
                chunks.add(new ChunkPos(x>>4,z>>4));
                if (Math.abs(z-s.z)<radius && Math.abs(x-s.x)<radius) area.add(p);
            }
        }
        ChunkPos first=chunks.iterator().next();
        control=new ChunkPos(first.x-1,first.z);
        while (chunks.contains(control)) control=new ChunkPos(control.x-1,control.z);
        chunks.add(control);
        report.put("controlChunk",List.of(control.x,control.z));
        if(WorldOrogenyRiverState.settings().fitsPlains()) {
            flatControl=new ChunkPos(first.x,first.z-1);
            while(chunks.contains(flatControl)) flatControl=new ChunkPos(flatControl.x,flatControl.z-1);
            chunks.add(flatControl);
            report.put("flatControlChunk",List.of(flatControl.x,flatControl.z));
        }
        report.put("sites",sites);
        report.put("chunks",chunks.stream().map(c->List.of(c.x,c.z)).toList());
        System.out.println("[OG] visit "+sites+", "+chunks.size()+" chunks");
    }
    private int ticking(ServerLevel level) {
        int n=0;
        for (var c:chunks) if (level.isPositionEntityTicking(new BlockPos(c.getMinBlockX()+8,level.getMinBuildHeight(),c.getMinBlockZ()+8))
            && level.getChunkSource().isPositionTicking(c.toLong())) n++;
        return n;
    }
    private int waitFor(MinecraftServer server, ServerLevel level, int target, int timeout) throws Exception {
        long stop=System.nanoTime()+TimeUnit.SECONDS.toNanos(timeout);
        while (System.nanoTime()<stop) {
            int tick=server.submit(()->ticking(level)==chunks.size()?server.getTickCount():-1).get(timeout,TimeUnit.SECONDS);
            if (tick>=target) return tick;
            Thread.sleep(40);
        }
        throw new IllegalStateException("Chunks never ticked through "+target);
    }
    private static boolean water(ServerLevel level,Point p,int y) {
        return level.getFluidState(p.at(y)).is(FluidTags.WATER);
    }
    private static String block(ServerLevel level,Point p,int y) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(p.at(y)).getBlock()).toString();
    }
    private boolean connected(ServerLevel level,Point p,Plan h) {
        if ((h.dx|h.dz)==0) return false;
        Point next=p.offset(h.dx,h.dz);
        Plan d=plans.get(next);
        int y=d.ocean()?62:d.water;
        if (y==NONE) return false;
        for(int k=Math.min(y,h.water);k>Math.max(h.bed,d.floor());k--) {
            if (water(level,p,k) && water(level,next,k) && (h.dx==0 || h.dz==0
                || water(level,p.offset(h.dx,0),k) || water(level,p.offset(0,h.dz),k))) return true;
        }
        return false;
    }
    private List<Column> measure(ServerLevel level) {
        List<Column> rows=new ArrayList<>();
        for (Point p:area) {
            Plan h=plans.get(p);
            if (!h.river()) continue;
            int y=h.water;
            int top=NONE,bottom=NONE;
            for(int j=Math.max(y,h.original)+3;j>h.bed-3;j--) if(water(level,p,j)) {top=j; break;}
            if (top!=NONE) {
                bottom=top-1;
                while(bottom>=level.getMinBuildHeight() && water(level,p,bottom)) bottom--;
            }
            var chunk=level.getChunkSource().getChunkNow(p.x>>4,p.z>>4);
            require(chunk!=null,"Unloaded selected chunk");
            var entry=SurfaceRiverCurrents.get(chunk,p.x&15,p.z&15);
            var fluid=level.getFluidState(p.at(y));
            var v=fluid.getFlow(level,p.at(y));
            boolean full=y>h.bed;
            for (int k=h.bed+1;k<=y;k++) full&=water(level,p,k);
            List<Bank> banks=new ArrayList<>();
            for(int[] d:SIDES) {
                Point q=p.offset(d[0],d[1]);
                Plan b=plans.get(q);
                if (b.water!=NONE || b.ocean() || b.lake) continue;
                int upper=Math.max(h.original,h.water)+1;
                int ground=NONE;
                for(int k=Math.max(b.base,upper)+3;k>=Math.min(b.floor(),h.bed)-3;k--)
                    if(level.getBlockState(q.at(k)).isSolid()) {ground=k;break;}
                for(int k=upper;k>=Math.min(h.bed+1,b.floor()+1);k--) {
                    var state=level.getBlockState(q.at(k));
                    boolean wet=water(level,q,k);
                    banks.add(new Bank(q.x,q.z,b.base,b.meters,b.floor(),k,block(level,q,k),state.isSolid(),
                        wet,wet && state.getFluidState().isSource(),state.isSolid() && k>b.base,state.isAir(),ground,
                        b.contourTarget));
                }
            }
            rows.add(new Column(p.x,p.z,h,top,bottom,block(level,p,y),block(level,p,h.bed),
                fluid.is(FluidTags.WATER) && fluid.isSource(),level.getBlockState(p.at(h.bed)).isSolid(),
                full,connected(level,p,h),entry,v.x,v.z,banks));
        }
        return rows;
    }
    // Three enclosed flumes in a separate loaded chunk. Only the dry edge height changes.
    // The production classifier and placement code run on real blocks before the tick window.
    private void setupControl(ServerLevel level) {
        int x0=control.getMinBlockX(),z0=control.getMinBlockZ();
        var chunk=level.getChunkSource().getChunkNow(control.x,control.z);
        testY=level.getMaxBuildHeight()-24;
        synthetic=new OrogenyWaterTile(x0-32,z0-32,80,80);
        short[][] heights=new short[80][80];
        for(var row:heights) Arrays.fill(row,(short)testY);
        for (int drop=0;drop<=2;drop++) {
            int z=3+5*drop;
            for(int x=3;x<=12;x++) {
                int r=32+z,c=32+x;
                synthetic.surfaceY[r][c]=(short)(testY-1);
                synthetic.waterY[r][c]=(short)testY;
                synthetic.downstreamX[r][c]=1;
                synthetic.channelWidth[r][c]=1;
                if (x>=6 && x<=9) heights[r+1][c]=(short)(testY-drop);
            }
        }
        if (WorldOrogenyRiverState.settings().fitsContours())
            OrogenySpillPolicy.fitContours(synthetic,heights,i->i);
        else if (WorldOrogenyRiverState.settings().fitsPlains())
            OrogenySpillPolicy.fitPlains(synthetic,heights,i->i);
        else if (WorldOrogenyRiverState.settings().lowerSources())
            OrogenySpillPolicy.lowerSources(synthetic,heights,i->i);
        for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            int bed=synthetic.surfaceY[z+32][x+32];
            int top=bed==NONE?heights[z+32][x+32]:bed;
            if (z%5==0 || z==15 || x==0 || x==15) top=testY+2;
            for(int y=testY-4;y<=testY+2;y++) {
                var p=new BlockPos(x0+x,y,z0+z);
                require(chunk.getBlockState(p).isAir(),"Control volume occupied");
                if (y<=top) chunk.setBlockState(p,Blocks.STONE.defaultBlockState(),false);
            }
        }
        OrogenyRiverWaterPlacer.place(chunk,synthetic,WorldScaleManager.getCurrentScale());
        for(int z=0;z<16;z++) for(int x=0;x<16;x++) for(int y=testY-2;y<=testY;y++) {
            var p=new BlockPos(x0+x,y,z0+z);
            var f=level.getFluidState(p);
            if(f.is(FluidTags.WATER)) level.scheduleTick(p,f.getType(),1);
        }
        report.put("controlBeforeTicks",readControl(level));
        if(flatControl!=null) setupFlatControl(level);
    }
    // A flat plain whose pre-adjustment channel lies two blocks below the ground.
    // Separate chunk so the real current layer cannot overlap the three narrow flumes.
    private void setupFlatControl(ServerLevel level) {
        int x0=flatControl.getMinBlockX(),z0=flatControl.getMinBlockZ();
        var chunk=level.getChunkSource().getChunkNow(flatControl.x,flatControl.z);
        flatTile=new OrogenyWaterTile(x0-32,z0-32,80,80);
        short[][] heights=new short[80][80];
        for(var row:heights) Arrays.fill(row,(short)testY);
        for(int z=6;z<=8;z++) for(int x=2;x<=13;x++) {
            int r=z+32,c=x+32;
            flatTile.surfaceY[r][c]=(short)(testY-4);
            flatTile.waterY[r][c]=(short)(testY-2);
            flatTile.downstreamX[r][c]=1;
            flatTile.channelWidth[r][c]=3;
            flatTile.channelOffset[r][c]=Math.abs(z-7)/1.5f;
        }
        if(WorldOrogenyRiverState.settings().fitsContours())
            OrogenySpillPolicy.fitContours(flatTile,heights,i->i);
        else OrogenySpillPolicy.fitPlains(flatTile,heights,i->i);
        for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
            int bed=flatTile.surfaceY[z+32][x+32];
            int top=bed==NONE?testY:bed;
            if(z==0 || z==15 || x==0 || x==15) top=testY+2;
            for(int y=testY-6;y<=testY+2;y++) {
                var p=new BlockPos(x0+x,y,z0+z);
                require(chunk.getBlockState(p).isAir(),"Flat control volume occupied");
                if(y<=top) chunk.setBlockState(p,Blocks.STONE.defaultBlockState(),false);
            }
        }
        OrogenyRiverWaterPlacer.place(chunk,flatTile,WorldScaleManager.getCurrentScale());
        for(int z=6;z<=8;z++) for(int x=2;x<=13;x++) for(int y=testY-4;y<=testY;y++) {
            var p=new BlockPos(x0+x,y,z0+z);
            var f=level.getFluidState(p);
            if(f.is(FluidTags.WATER)) level.scheduleTick(p,f.getType(),1);
        }
        report.put("flatBeforeTicks",readFlatControl(level));
    }
    private Map<String,Object> readFlatControl(ServerLevel level) {
        Map<String,Object> c=new LinkedHashMap<>();
        c.put("ground",testY); c.put("originalWater",testY-2); c.put("originalBed",testY-4);
        c.put("contours",flatTile.fitsContours());
        int currents=0,wetBanks=0,missing=0;
        List<List<Integer>> samples=new ArrayList<>();
        for(int z=1;z<=14;z++) for(int x=1;x<=14;x++) {
            Point p=new Point(flatControl.getMinBlockX()+x,flatControl.getMinBlockZ()+z);
            int r=z+32,k=x+32;
            int y=flatTile.waterY[r][k],bed=flatTile.surfaceY[r][k];
            int high=NONE;
            for(int j=testY+2;j>=testY-5;j--) if(water(level,p,j)) {high=j;break;}
            if(y==NONE) {
                if(high!=NONE) wetBanks++;
                continue;
            }
            int low=high;
            while(low>testY-6 && water(level,p,low)) low--;
            samples.add(List.of(x,z,y,bed,high,low));
            if(low!=bed || high!=y || !level.getBlockState(p.at(bed)).isSolid()) missing++;
            if(level.getFluidState(p.at(y)).getFlow(level,p.at(y)).x>0) currents++;
        }
        c.put("currents",currents); c.put("wetBanks",wetBanks); c.put("missing",missing);
        c.put("columns",samples);
        return c;
    }
    private List<Map<String,Object>> readControl(ServerLevel level) {
        List<Map<String,Object>> cases=new ArrayList<>();
        for(int drop=0;drop<=2;drop++) {
            int z=3+drop*5;
            Map<String,Object> c=new LinkedHashMap<>();
            c.put("drop",drop);
            c.put("originalWater",testY);
            c.put("originalBed",testY-1);
            c.put("water",synthetic.waterY[z+32][39]);
            c.put("bed",synthetic.surfaceY[z+32][39]);
            c.put("plainsAdjusted",synthetic.plainsAdjusted(z+32,39));
            c.put("contours",synthetic.fitsContours());
            List<List<Integer>> samples=new ArrayList<>();
            int wall=0,leak=0,missing=0,refill=0,currents=0;
            for(int x=6;x<=9;x++) {
                Point p=new Point(control.getMinBlockX()+x,control.getMinBlockZ()+z);
                Point bank=p.offset(0,1);
                int water=synthetic.waterY[z+32][x+32];
                int high=NONE,low=NONE,dry=NONE;
                for(int y=testY+2;y>=testY-4;y--) {
                    if(high==NONE && water(level,p,y))high=y;
                    if(low==NONE && level.getBlockState(p.at(y)).isSolid())low=y;
                    if(dry==NONE && level.getBlockState(bank.at(y)).isSolid())dry=y;
                }
                int target=synthetic.fitsContours()?synthetic.contourBank(z+33,x+32):NONE;
                samples.add(List.of(x,z,water,(int)synthetic.surfaceY[z+32][x+32],high,low,testY-drop,target,dry));
                if(!water(level,p,water) || !level.getBlockState(p.at(water-1)).isSolid()) missing++;
                if(water<testY && water(level,p,testY)) refill++;
                if(drop>0 && level.getBlockState(bank.at(testY)).isSolid()) wall++;
                if(water(level,bank,testY) || water(level,bank,testY-1)) leak++;
                if(level.getFluidState(p.at(water)).getFlow(level,p.at(water)).x>0) currents++;
            }
            c.put("addedWalls",wall); c.put("wetBanks",leak); c.put("rechargedAbove",refill);
            c.put("missing",missing); c.put("currents",currents);
            c.put("columns",samples);
            int outside=0;
            for(int r=1+drop*5;r<=4+drop*5;r++)for(int x=1;x<=14;x++) {
                if(synthetic.waterY[r+32][x+32]!=NONE)continue;
                var q=new Point(control.getMinBlockX()+x,control.getMinBlockZ()+r);
                for(int y=testY+2;y>=testY-4;y--)if(water(level,q,y)) {outside++;break;}
            }
            c.put("allWetBanks",outside);
            cases.add(c);
        }
        return cases;
    }
    record Material(int x,int y,int z,String block,String below,boolean wet,boolean source,
                    boolean generated,boolean bottom) {}
    private static Material sampleBlock(ServerLevel level, Point p, int y) {
        var state=level.getBlockState(p.at(y));
        var fluid=state.getFluidState();
        var generated=state.getBlock().getStateDefinition().getProperty("generated");
        return new Material(p.x,y,p.z,block(level,p,y),block(level,p,y-1),
                fluid.is(FluidTags.WATER),fluid.isSource(),
                generated!=null && Boolean.TRUE.equals(state.getValues().get(generated)),
                state.getOptionalValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SLAB_TYPE)
                        .orElse(null)==net.minecraft.world.level.block.state.properties.SlabType.BOTTOM);
    }
    private void materials(ServerLevel level,String phase,List<Column> rows) {
        if(!WorldOrogenyRiverState.settings().regional()) return;
        // Record actual slabs on both sides of the x=672 chunk edge and the unaffected sandy control.
        report.put("shore"+phase,List.of(sampleBlock(level,new Point(671,-972),59),
                sampleBlock(level,new Point(672,-972),60),sampleBlock(level,new Point(673,-972),60),
                sampleBlock(level,new Point(662,-960),58)));
        var samples=new ArrayList<Material>();
        for (Column row:rows) if(row.current!=null)
            samples.add(sampleBlock(level,new Point(row.x,row.z),row.current.bedY()+1));
        report.put("bed"+phase,samples);
    }
    private void settle(MinecraftServer server,ServerLevel level) throws Exception {
        server.submit(()->{
            for (var c:chunks) if(level.setChunkForced(c.x,c.z,true)) forced.add(c);
        }).get(900,TimeUnit.SECONDS);
        waitFor(server,level,0,900);
        int start=server.submit(()->{
            setupControl(level);
            var rows=measure(level);
            report.put("beforeTicks",rows);
            materials(level,"BeforeTicks",rows);
            for (var e:plans.entrySet()) {
                var h=e.getValue();
                if (!h.river()) continue;
                for(int k=h.bed+1;k<=h.water;k++) {
                    var pos=e.getKey().at(k);
                    var fluid=level.getFluidState(pos);
                    if (fluid.is(FluidTags.WATER)) level.scheduleTick(pos,fluid.getType(),1);
                }
            }
            return server.getTickCount();
        }).get(120,TimeUnit.SECONDS);
        waitFor(server,level,start+100,180);
        server.submit(()->{
            report.put("phase","post_native_water_settlement");
            report.put("startTick",start);
            report.put("endTick",server.getTickCount());
            report.put("tickable",ticking(level));
            report.put("controlAfterTicks",readControl(level));
            if(flatControl!=null) report.put("flatAfterTicks",readFlatControl(level));
            List<Column> rows=measure(level);
            report.put("columns",rows);
            materials(level,"AfterTicks",rows);
            int currents=0,wrong=0;
            for (var row:rows) {
                var entry=row.current;
                if (entry==null || !row.solid || !row.surface.equals("minecraft:water")) continue;
                currents++;
                if(entry.bedY()!=row.plan.bed || entry.waterY()!=row.plan.water
                    || Math.abs(entry.flowX()-row.flowX)>1e-6 || Math.abs(entry.flowZ()-row.flowZ)>1e-6
                    || entry.flowX()*row.plan.dx+entry.flowZ()*row.plan.dz<=0) wrong++;
            }
            report.put("currents",currents);
            report.put("wrongFlow",wrong);
            report.put("lowered",rows.stream().filter(r->r.plan.lower).count());
            report.put("missingWater",rows.stream().filter(r->!r.through).count());
            report.put("missingBeds",rows.stream().filter(r->!r.solid).count());
            report.put("coastalLinks",rows.stream().filter(r->r.plan.link).count());
            require(!rows.isEmpty() && currents>0 && wrong==0,"Flow mismatch or no live current samples");
        }).get(120,TimeUnit.SECONDS);
    }
    private void run(MinecraftServer server) {
        var level=server.overworld();
        Path out=server.getWorldPath(LevelResource.ROOT).resolve("orogeny-audit.json");
        try {
            report.put("seed",level.getSeed());
            report.put("scale",WorldScaleManager.getCurrentScale());
            report.put("streams",ModList.get().isLoaded("streamsreflowing"));
            require(WorldOrogenyRiverState.enabled(level),"Orogeny not active");
            var settings=WorldOrogenyRiverState.settings();
            report.put("lower",settings.lowerSources());
            report.put("profile",settings);
            report.put("plains",settings.fitsPlains());
            report.put("contours",settings.fitsContours());
            if (Boolean.getBoolean("td.orogeny.regionalProbe")) {
                require(settings.regional() && settings.version()==5 && !settings.lowerSources(),
                        "Expected a new v5 regional river world");
                select(List.of(new Site("channel",992,-1139),new Site("upstream",1007,-1152),
                        new Site("downstream",980,-1125),new Site("bedControl",1171,-1237),
                        new Site("shore",672,-972),new Site("sand",662,-960)));
            } else if (Boolean.getBoolean("td.orogeny.contoursProbe")) {
                require(settings.fitsContours() && settings.version()==4 && !settings.lowerSources(),
                    "Expected a new v4 river world");
                select(List.of(new Site("channel",126937,-145682),new Site("mouth",95111,-110414),
                        new Site("flat",127182,-146328)));
            } else if (Boolean.getBoolean("td.orogeny.plainsProbe")) {
                require(settings.fitsPlains() && settings.version()==3 && !settings.lowerSources(),"Expected new v3 river world");
                select(plainsSites());
            } else {
                require(settings.version()==1,"Legacy A/B plan requires original profile");
                select(choose());
            }
            settle(server,level);
            report.put("status","success");
        } catch (Throwable failure) {
            failure.printStackTrace();
            report.put("status","failed");
            report.put("failure",failure.toString());
        } finally {
            try {
                server.submit(()->{for(var c:forced) level.setChunkForced(c.x,c.z,false);}).get(120,TimeUnit.SECONDS);
                Files.writeString(out,JSON.toJson(report));
                System.out.println("[OG] "+report.get("status")+" currents="+report.get("currents")+" lowered="+report.get("lowered"));
            } catch (Throwable failure) {
                failure.printStackTrace();
            } finally {
                server.submit(()->server.halt(false));
            }
        }
    }
}
