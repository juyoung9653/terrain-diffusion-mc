package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.google.gson.Gson;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

@EventBusSubscriber(modid="terrain_diffusion_mc", bus=EventBusSubscriber.Bus.GAME)
public final class CubicBench {
    static final TicketType<ChunkPos> TICKET=TicketType.create("td-cubic-bench",Comparator.comparingLong(ChunkPos::toLong));
    static final int DISTANCE=33-ChunkLevel.byStatus(ChunkStatus.FULL);
    final List<ChunkPos> held=new ArrayList<>();
    final List<ChunkAccess> measured=new ArrayList<>();
    final List<Map<String,Object>> batches=new ArrayList<>();
    final Map<String,Object> report=new LinkedHashMap<>();
    final Map<BlockState,Integer> palette=new IdentityHashMap<>();
    final List<String> names=new ArrayList<>();

    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if(Boolean.getBoolean("td.cubic.bench") && event.getLevel() instanceof ServerLevel level)
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0,level.getServer());
    }
    @SubscribeEvent public static void start(ServerStartedEvent event) {
        if(!Boolean.getBoolean("td.cubic.bench")) return;
        Thread worker=new Thread(()->new CubicBench().run(event.getServer()),"td-cubic-bench");
        worker.setDaemon(true);
        worker.start();
    }
    static void check(boolean ok,String msg){
        if(!ok) throw new IllegalStateException(msg);
    }
    static List<ChunkPos> area(int startX,int stopX){
        List<ChunkPos> cells=new ArrayList<>();
        for(int x=startX;x<stopX;x++) for(int z=-76;z<-68;z++) cells.add(new ChunkPos(x,z));
        return cells;
    }
    void measure(MinecraftServer server,ServerLevel level,String phase,List<ChunkPos> cells) throws Exception {
        var source=level.getChunkSource();
        int loaded=server.submit(()->(int)cells.stream().filter(p->source.getChunkNow(p.x,p.z)!=null).count())
                .get(180,TimeUnit.SECONDS);
        report.put(phase+"InitiallyFull",loaded);
        check(loaded==0 || ModList.get().isLoaded("bettercubicchunks"),phase+" began with FULL chunks");
        long began=System.nanoTime();
        for(int i=0;i<cells.size();i+=8){
            var batch=cells.subList(i,i+8);
            long from=System.nanoTime();
            server.submit(()->{
                for(var pos:batch){
                    source.addRegionTicket(TICKET,pos,DISTANCE,pos);
                    held.add(pos);
                }
            }).get(180,TimeUnit.SECONDS);
            var futures=batch.stream().map(p->source.getChunkFuture(p.x,p.z,ChunkStatus.FULL,true)).toList();
            for(int j=0;j<8;j++){
                var chunk=futures.get(j).get(600,TimeUnit.SECONDS).orElseThrow(()->new AssertionError("FULL unavailable"));
                check(chunk.getPos().equals(batch.get(j)) && chunk.getPersistedStatus().isOrAfter(ChunkStatus.FULL),"Unexpected status");
                if(phase.equals("measure")) measured.add(chunk);
            }
            long vanilla=System.nanoTime()-from;
            if(ModList.get().isLoaded("bettercubicchunks"))
                Class.forName("com.github.xandergos.terraindiffusionmc.diagnostic.CubeCapture")
                        .getMethod("batch",MinecraftServer.class,ServerLevel.class,String.class,int.class,Map.class)
                        .invoke(null,server,level,phase,batch.get(0).x,report);
            batches.add(Map.of("phase",phase,"x",batch.get(0).x,"fullNanos",vanilla,"nanos",System.nanoTime()-from));
        }
        long duration=System.nanoTime()-began;
        report.put(phase+"Nanos",duration);
        report.put(phase+"Full",cells.size());
        System.out.println("[BCC-BENCH] "+phase+" "+cells.size()+" FULL in "+duration/1e9+" s");
    }
    int id(BlockState state) {
        Integer i=palette.get(state);
        if(i!=null) return i;
        int next=names.size();
        names.add(state.toString());
        palette.put(state,next);
        return next;
    }
    record Surface(int x,int z,int y,String block,String biome,int sky,int light,int skyAbove,int lightAbove,
                   int oceanY,String oceanBlock){}
    void captureLight(ServerLevel level,Path root) throws Exception {
        var engine=level.getChunkSource().getLightEngine();
        var biomes=new LinkedHashMap<String,Integer>();
        var absent=new byte[2048];
        int implicit=0;
        try(var data=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                Files.newOutputStream(root.resolve("cubic-light.bin.gz")),65536),65536))){
            data.writeInt(measured.size());
            for(var chunk:measured){
                var cp=chunk.getPos();
                data.writeInt(cp.x); data.writeInt(cp.z);
                data.writeInt(chunk.getMinSection());
                var sections=chunk.getSections();
                data.writeInt(sections.length);
                for(int i=0;i<sections.length;i++){
                    var section=SectionPos.of(cp.x,chunk.getMinSection()+i,cp.z);
                    for(int y=0;y<4;y++)for(int z=0;z<4;z++)for(int x=0;x<4;x++){
                        var biome=chunk.getNoiseBiome(cp.x*4+x,section.y()*4+y,cp.z*4+z)
                            .unwrapKey().orElseThrow().location().toString();
                        data.writeInt(biomes.computeIfAbsent(biome,k->biomes.size()));
                    }
                    for(var light:List.of(LightLayer.SKY,LightLayer.BLOCK)){
                        var listener=engine.getLayerListener(light);
                        var layer=listener.getDataLayerData(section);
                        if(layer!=null) data.write(layer.copy().getData());
                        else {
                            implicit++;
                            data.write(absent);
                        }
                    }
                }
            }
        }
        report.put("biomePalette",biomes.keySet());
        report.put("implicitLightLayers",implicit);
    }
    void capture(ServerLevel level,Path root) throws Exception {
        var rows=new ArrayList<Surface>();
        int lit=0,nonempty=0,total=0;
        try(var data=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                Files.newOutputStream(root.resolve("cubic-sections.bin.gz")),65536),65536))){
            data.writeInt(measured.size());
            for(var chunk:measured){
                var cp=chunk.getPos();
                if(chunk.isLightCorrect()) lit++;
                data.writeInt(cp.x); data.writeInt(cp.z);
                data.writeInt(chunk.getMinSection());
                var sections=chunk.getSections();
                data.writeInt(sections.length);
                for(var sec:sections) {
                    total++;
                    if(sec==null){data.writeInt(-1);continue;}
                    if(!sec.hasOnlyAir()) nonempty++;
                    int prev=-1,count=0;
                    for(int y=0;y<16;y++)for(int z=0;z<16;z++)for(int x=0;x<16;x++){
                        int cur=id(sec.getBlockState(x,y,z));
                        if(cur!=prev && count>0){data.writeInt(prev);data.writeInt(count);count=0;}
                        prev=cur; count++;
                    }
                    data.writeInt(prev);data.writeInt(count);
                }
                for(int dz=0;dz<16;dz++)for(int dx=0;dx<16;dx++){
                    int x=cp.getBlockX(dx),z=cp.getBlockZ(dz);
                    int y=chunk.getHeight(Heightmap.Types.WORLD_SURFACE,dx,dz);
                    int bed=chunk.getHeight(Heightmap.Types.OCEAN_FLOOR,dx,dz);
                    BlockPos p=new BlockPos(x,y,z);
                    String biome=chunk.getNoiseBiome(x>>2,y>>2,z>>2).unwrapKey().orElseThrow().location().toString();
                    rows.add(new Surface(x,z,y,chunk.getBlockState(p).toString(),biome,
                            level.getBrightness(LightLayer.SKY,p),level.getBrightness(LightLayer.BLOCK,p),
                            level.getBrightness(LightLayer.SKY,p.above()),level.getBrightness(LightLayer.BLOCK,p.above()),
                            bed,chunk.getBlockState(p.atY(bed)).toString()));
                }
            }
        }
        Files.writeString(root.resolve("cubic-surface.json"),new Gson().toJson(rows));
        report.put("palette",names);report.put("surfaceCount",rows.size());
        report.put("lit",lit);report.put("sections",total);report.put("nonemptySections",nonempty);
    }
    static final int[][] BOUNDS = {
        {888,76,-1184,896,106,-1176}, {960,-17,-1024,982,-2,-1014},
        {1040,-48,-1168,1055,44,-1153}
    };

    void loadStructures(MinecraftServer server,ServerLevel level) throws Exception {
        var source=level.getChunkSource();
        var sites=List.of(new ChunkPos(56,-74),new ChunkPos(55,-74),new ChunkPos(60,-64),new ChunkPos(61,-64));
        server.submit(()->{
            for(var p:sites) {
                source.addRegionTicket(TICKET,p,DISTANCE,p);
                held.add(p);
            }
        }).get(180,TimeUnit.SECONDS);
        for(var p:sites) source.getChunkFuture(p.x,p.z,ChunkStatus.FULL,true)
                .get(600,TimeUnit.SECONDS).orElseThrow(()->new AssertionError("Missing structure column"));
    }

    void details(ServerLevel level, Path root) {
        var starts=new TreeMap<String,String>();
        for(var p:List.of(new ChunkPos(56,-74),new ChunkPos(60,-64))) {
            var chunk=level.getChunkSource().getChunkNow(p.x,p.z);
            check(chunk!=null,"Missing column "+p);
            chunk.getAllStarts().forEach((structure,start)->{
                if(start.isValid()) starts.put(level.registryAccess().registryOrThrow(
                    net.minecraft.core.registries.Registries.STRUCTURE).getKey(structure).toString(),start.getBoundingBox().toString());
            });
        }
        report.put("structureStarts",starts);
        var ids=new LinkedHashMap<String,Integer>();
        try(var out=new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(root.resolve("cubic-details.bin.gz"))))){
            for(int[] a:BOUNDS) for(int y=a[1];y<=a[4];y++) for(int z=a[2];z<=a[5];z++) for(int x=a[0];x<=a[3];x++) {
                var pos=new BlockPos(x,y,z);
                var chunk=level.getChunkSource().getChunkNow(x>>4,z>>4);
                check(chunk!=null,"Unloaded detail "+pos);
                out.writeInt(ids.computeIfAbsent(chunk.getBlockState(pos).toString(),k->ids.size()));
                out.writeByte(level.getBrightness(LightLayer.SKY,pos));
                out.writeByte(level.getBrightness(LightLayer.BLOCK,pos));
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
        report.put("detailBounds",BOUNDS);
        report.put("detailPalette",ids.keySet());
    }

    void run(MinecraftServer server){
        var level=server.overworld();
        Path world=server.getWorldPath(LevelResource.ROOT);
        report.put("batches",batches);
        try{
            report.put("seed",level.getSeed());report.put("scale",WorldScaleManager.getCurrentScale());
            report.put("profile",WorldOrogenyRiverState.settings());
            report.put("minY",level.getMinBuildHeight());report.put("maxYExclusive",level.getMaxBuildHeight());
            report.put("structures",server.getWorldData().worldGenOptions().generateStructures());
            report.put("generator",level.getChunkSource().getGenerator().getClass().getName());
            report.put("bcc",ModList.get().isLoaded("bettercubicchunks"));
            report.put("streams",ModList.get().isLoaded("streamsreflowing"));
            check(level.getSeed()==6625205117135903454L && WorldScaleManager.getCurrentScale()==2 &&
                WorldOrogenyRiverState.enabled(level) && WorldOrogenyRiverState.settings().version()==5,"Wrong TD profile");
            System.out.println("[BCC-BENCH] world "+report);
            measure(server,level,"warm",area(60,62));
            measure(server,level,"measure",area(62,70));
            long start=System.nanoTime();
            server.submit(()->{
                try{capture(level,world);captureLight(level,world);}catch(Exception e){throw new IllegalStateException(e);}
            }).get(240,TimeUnit.SECONDS);
            report.put("captureNanos",System.nanoTime()-start);
            if (!Boolean.getBoolean("td.surface.only")) loadStructures(server,level);
            if (ModList.get().isLoaded("bettercubicchunks")) {
                Class.forName("com.github.xandergos.terraindiffusionmc.diagnostic.CubeCapture")
                        .getMethod("run", MinecraftServer.class, ServerLevel.class, Path.class, Map.class)
                        .invoke(null, server, level, world, report);
            }
            if (!Boolean.getBoolean("td.surface.only")) server.submit(()->details(level,world)).get(120,TimeUnit.SECONDS);
            if (ModList.get().isLoaded("bettercubicchunks")) ColumnReopen.verify(server,world,report);
            report.put("status","success");
        }catch(Throwable t){
            t.printStackTrace();
            report.put("status","failed");report.put("failure",t.toString());
        }finally{
            try{
                server.submit(()->held.forEach(p->level.getChunkSource().removeRegionTicket(TICKET,p,DISTANCE,p))).get(120,TimeUnit.SECONDS);
                Files.writeString(world.resolve("cubic-bench.json"),new Gson().toJson(report));
                System.out.println("[BCC-BENCH] "+report.get("status"));
            }catch(Throwable t){t.printStackTrace();}
            server.execute(()->server.halt(false));
        }
    }
}
