import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Snapshot;
import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import com.google.gson.GsonBuilder;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Offline measurement and fail-fast coordinate checks. All Java windows are half-open chunks. */
public final class AbsoluteStructureExperiment {
    private record Result(long seed,String arm,StructureRouteComparison.Stats stats,List<List<Object>> sites,
                          double[] ms,Map<String,AbsoluteStructurePlanner.Counts> sources,
                          int centralMatches,int peakHaloChunks) {}
    private record Parameters(long start,int seeds,int sideBlocks,int centralBlocks,
                              AbsoluteStructurePlanner.Rates rates,boolean checks,
                              StructurePlacementConfig.Document config,StructurePlacementConfig.Distances distances) {}
    private record Check(long seed,String name,int matches,int visitedChunks,long loads,long evictions) {}
    private record Report(Parameters parameters,List<Result> results,List<Check> checks,
                          long centralMatches,int emptyCentralWindows,int verifiedSeeds) {}

    private static AbsoluteStructurePlanner.Window centered(int sideBlocks) {
        int h=sideBlocks/32;
        return new AbsoluteStructurePlanner.Window(-h,-h,h,h);
    }
    private static List<StructureRouteComparison.Site> crop(List<StructureRouteComparison.Site> sites,
                                                           AbsoluteStructurePlanner.Window window) {
        return sites.stream().filter(window::contains).toList();
    }
    private static void require(boolean ok,String message) {
        if(!ok) throw new AssertionError(message);
    }
    private static int match(long seed,String test,List<StructureRouteComparison.Site> expected,
                             List<StructureRouteComparison.Site> actual) {
        String label="seed="+seed+" "+test;
        var unique=new HashSet<>(expected);
        require(unique.size()==expected.size(),label+": duplicate reference");
        if(expected.size()!=actual.size() || !unique.equals(new HashSet<>(actual))) {
            var extra=new HashSet<>(actual);
            extra.removeAll(unique);
            unique.removeAll(actual);
            throw new AssertionError(label+" expected="+expected.size()+" actual="+actual.size()+
                    " missing="+unique.stream().limit(2).toList()+" extra="+extra.stream().limit(2).toList());
        }
        return actual.size();
    }

    private static Result measure(long seed,Snapshot cfg,AbsoluteStructurePlanner.Rates rates,int side) {
        var planner=new AbsoluteStructurePlanner(seed,cfg,rates);
        var full=centered(side);
        long start=System.nanoTime();
        var sample=planner.recompute(full);
        double ms=(System.nanoTime()-start)/1e6;
        var sites=sample.sites();
        var center=centered(1024);
        int central=match(seed,"central",crop(sites,center),planner.recompute(center).sites());
        var stats=new StructureRouteComparison.Stats();
        for(String id:AbsoluteStructurePlanner.ids()) stats.types.put(id,0);
        stats.add(sites,side/2);
        require(stats.gapViolations==0,"gap violation seed="+seed);
        var coordinates=sites.stream().map(s->List.<Object>of(s.id(),s.x(),s.z())).toList();
        return new Result(seed,"451p",stats,coordinates,new double[]{ms},sample.sources(),central,planner.peakHaloChunks());
    }

    private static void windowChecks(long seed,String name,AbsoluteStructurePlanner planner,
                                     int x,int z,List<Check> checks) {
        var w=new AbsoluteStructurePlanner.Window(x,z,x+317,z+273);
        var ref=planner.recompute(w);
        require(!ref.sites().isEmpty(),name+" empty reference seed="+seed);
        require(ref.equals(planner.recompute(w)),name+" repeat seed="+seed);
        int n=match(seed,name+" larger",ref.sites(),crop(planner.recompute(
                new AbsoluteStructurePlanner.Window(x-61,z-45,x+397,z+301)).sites(),w));
        checks.add(new Check(seed,name+" repeat/larger",n,0,0,0));
        // Different-sized adjacent rectangles, including a T-junction. No shared cache.
        var parts=List.of(new AbsoluteStructurePlanner.Window(x+103,z+165,w.x1(),w.z1()),
                new AbsoluteStructurePlanner.Window(x,z,x+103,w.z1()),
                new AbsoluteStructurePlanner.Window(x+103,z,w.x1(),z+165));
        var stitched=new ArrayList<StructureRouteComparison.Site>();
        for(var part:parts) {
            var result=planner.recompute(part).sites();
            match(seed,name+" "+part,crop(ref.sites(),part),result);
            stitched.addAll(result);
        }
        checks.add(new Check(seed,name+" stitched",match(seed,name,ref.sites(),stitched),0,0,0));
    }

    private static void traversal(long seed,AbsoluteStructurePlanner planner,List<Check> checks) {
        // Visit every chunk, not just the occupied ones. Fresh cold cache per order.
        var w=centered(16384);
        int side=w.x1()-w.x0(),count=side*side;
        var ref=planner.recompute(w).sites();
        require(!ref.isEmpty(),"empty traversal reference seed="+seed);
        int[] order=new int[count];
        for(int i=0;i<count;i++) order[i]=i;
        var random=new SplittableRandom(seed);
        int regions=side/AbsoluteStructurePlanner.RegionCache.SIDE;
        for(String mode:List.of("forward","reverse","shuffle")) {
            if(mode.equals("shuffle")) for(int i=count-1;i>0;i--) {
                int j=random.nextInt(i+1),tmp=order[j]; order[j]=order[i]; order[i]=tmp;
            }
            var cache=planner.cache(regions*regions);
            var actual=new ArrayList<StructureRouteComparison.Site>();
            for(int i=0;i<count;i++) {
                int k=mode.equals("reverse")?count-1-i:order[i];
                int x=w.x0()+k%side,z=w.z0()+k/side;
                var s=cache.chunk(x,z).orElse(null);
                if(s!=null) {
                    require(s.x()==x*16+8 && s.z()==z*16+8,"chunk key");
                    actual.add(s);
                }
            }
            int n=match(seed,mode,ref,actual);
            require(cache.loads()==regions*regions && cache.evictions()==0,"unexpected reload");
            checks.add(new Check(seed,mode,n,count,cache.loads(),cache.evictions()));
            System.out.printf("check seed=%d %s chunks=%d matches=%d%n",seed,mode,count,n);
        }
    }

    private static void cacheChecks(long seed,AbsoluteStructurePlanner planner,List<Check> checks) throws Exception {
        var cache=planner.cache(2);
        var a=new AbsoluteStructurePlanner.Window(-127,-125,-3,-1);
        var b=new AbsoluteStructurePlanner.Window(-23,-187,135,77);
        var expected=planner.recompute(a).sites();
        require(!expected.isEmpty(),"empty race reference seed="+seed);
        try(var pool=Executors.newFixedThreadPool(8)) {
            // All requests enter the same cold region together, half through prefetch.
            var gate=new CyclicBarrier(8);
            Executor together=task->pool.execute(()->{
                try { gate.await(30,TimeUnit.SECONDS); }
                catch(Exception e) { throw new CompletionException(e); }
                task.run();
            });
            var work=new ArrayList<CompletableFuture<?>>();
            for(int i=0;i<4;i++) {
                work.add(cache.prefetch(a,together));
                work.add(CompletableFuture.runAsync(()->match(seed,"race",expected,cache.range(a)),together));
            }
            CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).get(120,TimeUnit.SECONDS);
            require(cache.loads()==1 && cache.size()==1,"cold miss was not shared");
            checks.add(new Check(seed,"single flight",expected.size(),0,cache.loads(),cache.evictions()));
            var ref=planner.recompute(b).sites();
            require(!ref.isEmpty(),"empty eviction reference seed="+seed);
            var warming=cache.prefetch(b,pool);
            int n=match(seed,"eviction",ref,cache.range(b));
            warming.get(120,TimeUnit.SECONDS);
            long before=cache.loads();
            match(seed,"reload",expected,cache.range(a));
            require(cache.loads()>before && cache.size()==2 && cache.evictions()==cache.loads()-2,"LRU capacity");
            checks.add(new Check(seed,"eviction/reload",n,0,cache.loads(),cache.evictions()));
        }
    }

    private static void verify(long seed,Snapshot cfg,AbsoluteStructurePlanner.Rates rates,List<Check> checks)
            throws Exception {
        var planner=new AbsoluteStructurePlanner(seed,cfg,rates);
        windowChecks(seed,"zero/unaligned",planner,-163,-109,checks);
        windowChecks(seed,"negative",planner,-1291,-603,checks);
        windowChecks(seed,"far",planner,1_799_943,-1_800_073,checks);
        var gaps=Map.of("minecraft:desert_pyramid",4096);
        var max=StructurePlacementConfig.validate(cfg.document(),new StructurePlacementConfig.Distances(1,4096,gaps));
        windowChecks(seed,"4096 gap",new AbsoluteStructurePlanner(seed,max,rates),-117,-167,checks);
        cacheChecks(seed,planner,checks);
        traversal(seed,planner,checks);
    }

    public static void main(String[] args) throws Exception {
        Path config=Path.of(args[0]).toAbsolutePath();
        PlatformPaths.configure(config,config.getParent());
        Snapshot cfg=StructurePlacementConfig.snapshot();
        long start=Long.parseLong(args[2]);
        int seeds=Integer.parseInt(args[3]),side=Integer.parseInt(args[4]);
        boolean stress=Boolean.parseBoolean(args[5]);
        var rates=new AbsoluteStructurePlanner.Rates(Double.parseDouble(args[6]),Double.parseDouble(args[7]),
                Double.parseDouble(args[8]),Double.parseDouble(args[9]));
        var parameters=new Parameters(start,seeds,side,1024,rates,stress,cfg.document(),cfg.distances());
        System.out.printf("451p side=%d blocks seeds=%d from=%d %s checks=%s%n",side,seeds,start,rates,stress);
        var checks=new ArrayList<Check>();
        if(stress) for(int i=0;i<Math.min(2,seeds);i++) verify(start+i,cfg,rates,checks);
        System.out.println("Warmup (excluded from timings)");
        for(long s=105;s<=106;s++) new AbsoluteStructurePlanner(s,cfg,rates).recompute(centered(side));
        var results=new ArrayList<Result>();
        long central=0;
        int emptyCentralWindows=0;
        for(int i=0;i<seeds;i++) {
            var r=measure(start+i,cfg,rates,side);
            results.add(r);
            central+=r.centralMatches;
            if(r.centralMatches==0) emptyCentralWindows++;
            System.out.printf(Locale.ROOT,"[%d/%d] seed=%d sites=%d central=%d matched %.3f ms%n",
                    i+1,seeds,r.seed,r.stats.count,r.centralMatches,r.ms[0]);
        }
        require(!stress || central>0,"all central windows empty");
        var report=new Report(parameters,results,checks,central,emptyCentralWindows,results.size());
        try(var writer=Files.newBufferedWriter(Path.of(args[1]))) {
            new GsonBuilder().serializeNulls().create().toJson(report,writer);
        }
        System.out.printf("Verified %d seeds, %d central sites, %d extra checks%n",results.size(),central,checks.size());
    }
}
