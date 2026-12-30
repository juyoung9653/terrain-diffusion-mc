package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.google.gson.Gson;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.ICubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import java.nio.file.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import dev.juyoung.bettercubiclod.SubsurfacePrefetch;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Dedicated fixture only. A completed column ticket does not imply any finished cube. */
public final class CubeCapture {
    private record Window(int x, int z, int min, int max, int groundMin, int groundMax, UUID ticket) {
        int count() { return max-min+1; }
    }
    private static final List<Window> active = new ArrayList<>();
    private static CubicServerLevel cubic(ServerLevel level) {
        return Objects.requireNonNull(((ICubicServerLevel)(Object)level).bcc$cubic(), "No active cubic level");
    }
    private static Window request(ServerLevel level, int cx, int cz, boolean whole) {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        int x0=cx<<4, z0=cz<<4;
        var river=LocalTerrainProvider.getOrogenyWaterTile(x0,z0);
        for(int z=z0;z<z0+16;z++) for(int x=x0;x<x0+16;x++) {
            int g=LocalTerrainProvider.getOrogenyBaseGroundY(x,z);
            int water=level.getSeaLevel()-1;
            if(river!=null && river.contains(x,z)) {
                int bed=river.surfaceY[z-river.minZ][x-river.minX];
                if(bed!=Short.MIN_VALUE) g=bed;
                water=Math.max(water,river.waterY[z-river.minZ][x-river.minX]);
            }
            min=Math.min(min,g>>4);
            max=Math.max(max,Math.max(g,water)>>4);
        }
        int low=whole ? level.getMinSection() : Math.max(level.getMinSection(),min-2);
        int high=whole ? level.getMaxSection()-1 : Math.min(level.getMaxSection()-1,max+3);
        if(high<low) throw new IllegalStateException("Invalid TD surface window");
        int center=(low+high)>>1;
        var view=CubeTrackingView.of(cx,center,cz,0,high-center,low,high);
        if(view.size()!=high-low+1) throw new IllegalStateException("Bad view "+view);
        return new Window(cx,cz,low,high,min,max,cubic(level).addTemporaryViewer(view,36000L));
    }
    private static int[] states(CubicServerLevel cubes, List<Window> windows) {
        int[] counts=new int[CubeStatus.values().length];
        for(var w:windows) for(int y=w.min;y<=w.max;y++) {
            var status=cubes.statusOf(CubePos.asLong(w.x,y,w.z));
            counts[status==null?0:status.ordinal()]++;
        }
        return counts;
    }
    private static void waitFor(MinecraftServer server, ServerLevel level, List<Window> windows, String phase) throws Exception {
        int expected=windows.stream().mapToInt(Window::count).sum();
        long started=System.nanoTime(), next=started+5_000_000_000L;
        while(true) {
            int[] counts=server.submit(()->states(cubic(level),windows)).get(120,TimeUnit.SECONDS);
            if(counts[CubeStatus.FULL.ordinal()]==expected) return;
            long now=System.nanoTime();
            if(now>=next) {
                String detail=server.submit(()->cubic(level).debugSummary()).get(120,TimeUnit.SECONDS);
                System.out.println("[BCC-CUBES] "+phase+" "+Arrays.toString(counts)+" of "+expected+" "+detail);
                next=now+15_000_000_000L;
            }
            if(now-started>120_000_000_000L) throw new IllegalStateException("Unfinished "+phase+" "+Arrays.toString(counts));
            Thread.sleep(15);
        }
    }
    public static void batch(MinecraftServer server,ServerLevel level,String phase,int cx,Map<String,Object> report) throws Exception {
        long start=System.nanoTime();
        List<Window> windows=server.submit(()->{
            List<Window> result=new ArrayList<>();
            for(int z=-76;z<=-69;z++) result.add(request(level,cx,z,false));
            return result;
        }).get(180,TimeUnit.SECONDS);
        active.addAll(windows);
        boolean warm=phase.equals("warm");
        if(warm) {
            waitFor(server,level,windows,phase+"-"+cx);
            if(cx==61) {
                report.put("initialMeasuredFullCubes",server.submit(()->{
                    int n=0;
                    var service=cubic(level);
                    for(int x=62;x<70;x++) for(int z=-76;z<-68;z++)
                        for(int y=level.getMinSection();y<level.getMaxSection();y++)
                            if(service.statusOf(CubePos.asLong(x,y,z))==CubeStatus.FULL) n++;
                    return n;
                }).get(90,TimeUnit.SECONDS));
            }
        } else if(cx==69) {
            List<Window> pending=active.stream().filter(w->w.x>=62).toList();
            if(pending.size()!=64 || pending.stream().mapToInt(Window::count).sum()!=396)
                throw new IllegalStateException("Wrong measured window");
            long tail=System.nanoTime();
            waitFor(server,level,pending,"measure-all");
            report.put("finalWaitNanos",System.nanoTime()-tail);
            report.put("measuredFullCubes",396);
            System.out.println("[BCC-CUBES] 64 columns 396 FULL");
        }
        report.put("surfaceWaitNanos"+cx,System.nanoTime()-start);
        report.put("surfaceRequested"+cx,windows.stream().mapToInt(Window::count).sum());
        System.out.println("[BCC-CUBES] "+phase+" "+cx+" requested "+report.get("surfaceRequested"+cx));
    }
    public static void run(MinecraftServer server,ServerLevel level,Path world,Map<String,Object> report) throws Exception {
        report.put("generationBatchHeight",dev.fallingcloud.bettercubicchunks.config.BccConfig.get().generationBatchHeight());
        var surface=List.copyOf(active);
        try {
            int[] status=server.submit(()->states(cubic(level),surface)).get(120,TimeUnit.SECONDS);
            report.put("observedSurfaceStates",status);
            if(surface.size()!=80 || status[CubeStatus.FULL.ordinal()]!=surface.stream().mapToInt(Window::count).sum())
                throw new IllegalStateException("Surface unloaded");
            Files.writeString(world.resolve("cubic-windows.json"),new Gson().toJson(surface));
            if(!Boolean.getBoolean("td.surface.only")) validate(server,level,report);
        } finally {
            server.submit(()->active.forEach(w->cubic(level).removeTemporaryViewer(w.ticket))).get(120,TimeUnit.SECONDS);
        }
    }

    private static int ready(CubicServerLevel level, long[] keys) {
        int n=0;
        for(long key:keys) if(level.statusOf(key)==CubeStatus.FULL) n++;
        return n;
    }
    private static void await(MinecraftServer server,ServerLevel level,long[] keys,String label,
                              Map<String,Object> report,long start) throws Exception {
        int initial=server.submit(()->ready(cubic(level),keys)).get(90,TimeUnit.SECONDS);
        report.put(label+"Initial",initial);
        int n=initial;
        while(n<keys.length) {
            if(System.nanoTime()-start>120_000_000_000L)
                throw new IllegalStateException(label+" timed out at "+n+"/"+keys.length);
            Thread.sleep(15);
            n=server.submit(()->ready(cubic(level),keys)).get(90,TimeUnit.SECONDS);
        }
        report.put(label+"Full",n);
        report.put(label+"Nanos",System.nanoTime()-start);
        System.out.println("[BCC-BENCH] "+label+" "+initial+" -> "+n+" FULL");
    }

    private static void validate(MinecraftServer server,ServerLevel level,Map<String,Object> report) throws Exception {
        UUID id=UUID.randomUUID();
        BlockPos edit=new BlockPos(1048,82,-1160);
        var original=server.submit(()->level.getBlockState(edit)).get();
        if(original.isAir() || !server.submit(()->level.setBlock(edit,Blocks.GOLD_BLOCK.defaultBlockState(),2)).get())
            throw new IllegalStateException("Missing surface control");
        try {
            for(String phase:List.of("walking","descent")) {
                boolean drop=phase.equals("descent");
                long start=System.nanoTime();
                long[] keys=server.submit(()->SubsurfacePrefetch.sample(level,id,1048.5,84,-1159.5,0,
                        drop ? -3.5 : 0,0,false)).get(90,TimeUnit.SECONDS);
                report.put(phase+"LowestSection",Arrays.stream(keys).mapToInt(CubePos::y).min().orElseThrow());
                await(server,level,keys,phase,report,start);
            }
            long start=System.nanoTime();
            var requested=server.submit(()->{
                var tower=SubsurfacePrefetch.structure(level,56,-74,5,5);
                var refinery=SubsurfacePrefetch.structure(level,60,-64,-1,-1);
                report.put("towerCubes",tower.length);
                report.put("refineryCubes",refinery.length);
                return java.util.stream.LongStream.concat(Arrays.stream(tower),Arrays.stream(refinery)).distinct().toArray();
            }).get(90,TimeUnit.SECONDS);
            await(server,level,requested,"structure",report,start);
            boolean preserved=server.submit(()->level.getBlockState(edit).is(Blocks.GOLD_BLOCK)).get();
            report.put("preserved",preserved);
            report.put("slabs",dev.juyoung.bettercubiclod.UndergroundSlabWindow.counters());
            report.put("prefetch",server.submit(()->SubsurfacePrefetch.stats(level)).get());
            report.put("detailLoaded",server.submit(()->{
                var counts=new ArrayList<Integer>();
                for(int[] a:CubicBench.BOUNDS) {
                    int missing=0;
                    for(int cx=a[0]>>4;cx<=a[3]>>4;cx++)
                        for(int cz=a[2]>>4;cz<=a[5]>>4;cz++)
                            for(int cy=a[1]>>4;cy<=a[4]>>4;cy++)
                                if(cubic(level).statusOf(CubePos.asLong(cx,cy,cz))!=CubeStatus.FULL) missing++;
                    counts.add(missing);
                }
                return counts;
            }).get());
        } finally {
            server.submit(()->{
                if(level.getBlockState(edit).is(Blocks.GOLD_BLOCK)) level.setBlock(edit,original,2);
                SubsurfacePrefetch.release(level,id);
            }).get(90,TimeUnit.SECONDS);
        }
    }
}
