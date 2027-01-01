import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Snapshot;
import com.github.xandergos.terraindiffusionmc.world.structure.PlacementGeometry;
import com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry;
import com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry.Group;
import static com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry.SET_ID;
import java.util.*;
import java.util.concurrent.*;
import static java.lang.Math.*;

/** Offline 451p only. Windows, source points and cache keys are in chunks; Site is in blocks. */
public final class AbsoluteStructurePlanner {
    private static final int CELL=9, KERNEL=9, PUSH_REACH=22, PUSH=8, HOP=12;
    private static final int ALT_BLOCKS=192, ALT=ALT_BLOCKS/16, BIN=StructureRouteComparison.REACH;
    private static final int SCORE=ceilDiv(max(BIN,2*StructureRouteComparison.VIEW),16);
    private final long seed;
    private final Snapshot cfg;
    private final Rates rates;
    private final int conflict, originalHalo;

    /** Independent thinning probabilities, not counts or percentiles of a query window. */
    public record Rates(double pyramid,double igloo,double hut,double village) {
        public Rates {
            for(double p:new double[]{pyramid,igloo,hut,village})
                if(!(p>=0 && p<=1)) throw new IllegalArgumentException("probability: "+p);
        }
        public Rates(double fixed,double village) { this(fixed,fixed,fixed,village); }
        double forSource(StructureRouteComparison.Fixed f) {
            if(f==null) return village;
            return switch(f.id()) {
                case "minecraft:desert_pyramid" -> pyramid;
                case "minecraft:igloo" -> igloo;
                case "minecraft:swamp_hut" -> hut;
                default -> throw new IllegalArgumentException(f.id());
            };
        }
    }

    /** Half-open. Keep block-space subtraction in the proxy safe even on distant queries. */
    public record Window(int x0,int z0,int x1,int z1) {
        public Window {
            if(x0>=x1 || z0>=z1 || min(x0,z0)<-60_000_000 || max(x1,z1)>60_000_000)
                throw new IllegalArgumentException("invalid chunk window (including margins)");
        }
        Window pad(int n) { return new Window(x0-n,z0-n,x1+n,z1+n); }
        boolean has(int x,int z) { return x>=x0 && x<x1 && z>=z0 && z<z1; }
        public boolean contains(StructureRouteComparison.Site s) {
            return has(floorDiv(s.x(),16),floorDiv(s.z(),16));
        }
    }

    static String villageId(Group g,String biome) {
        return (g==Group.BASIC?"terrain-diffusion-mc:basic_village_":"minecraft:village_")+biome;
    }
    static List<String> ids() {
        var ids=new ArrayList<String>();
        for(var f:StructureRouteComparison.FIXED) ids.add(f.id());
        for(String b:StructureRouteComparison.BIOMES) if(!b.equals("swamp"))
            for(Group g:Group.values()) ids.add(villageId(g,b));
        return List.copyOf(ids);
    }

    public AbsoluteStructurePlanner(long seed,Snapshot cfg,Rates rates) {
        this.seed=seed;
        this.cfg=Objects.requireNonNull(cfg);
        this.rates=Objects.requireNonNull(rates);
        // S.site: largest footprint half-width is 34+23 (fixed <=11). Include
        // both blend margins, the actual pair gap and one block for inclusive edges.
        var ids=ids();
        int radius=0,gap=0;
        for(String a:ids) {
            radius=max(radius,57+cfg.resolve(a).blendRadiusBlocks());
            for(String b:ids) gap=max(gap,cfg.gap(a).against(cfg.gap(b)));
        }
        conflict=ceilDiv(2*radius+gap+1,16);
        /* Chebyshev radii in chunks, backwards from the requested final centers:
         * C: all defeating placements, even defeated ones (no recursion).
         * C+A: their originals. A proposal can be another A away; any other
         * proposer for that location started within C+3A. All collisions revert
         * simultaneously and nobody can propose an occupied original.
         * C+4A: all alternatives to score / check for occupancy for these draws.
         * +SCORE: same-id triples (fourth also in near), and every possible
         * predecessor/successor or blocker on a shared line: along <= REACH,
         * across <= 2*VIEW. A farther neighbor always costs zero, even after
         * skipping old. Thus every original here must win its exact-coordinate
         * dedup against ALL sources. First hop <= HOP from pushed point, push
         * <= PUSH from peak; repulsion reads unpushed peaks within PUSH_REACH.
         * Peaks need one more sample ring and all kernels touching those samples.
         */
        originalHalo=conflict+4*ALT+SCORE;
    }
    public int peakHaloChunks() { return originalHalo+HOP+PUSH+PUSH_REACH; }

    private record P(int x,int z) {}
    private static P key(StructureRouteComparison.Site s) { return new P(s.x(),s.z()); }
    private record Draw(P origin,List<StructureRouteComparison.Site> options,long priority) {
        StructureRouteComparison.Site first() { return options.getFirst(); }
    }
    private static int compare(Draw a,Draw b) {
        int c=Long.compare(a.priority,b.priority);
        if(c==0) c=a.first().id().compareTo(b.first().id());
        if(c==0) c=Integer.compare(a.origin.x,b.origin.x);
        if(c==0) c=Integer.compare(a.origin.z,b.origin.z);
        return c;
    }
    public record Counts(int peaks,int accepted) {}
    public record Sample(List<StructureRouteComparison.Site> sites,Map<String,Counts> sources) {}

    /** One independent Poisson(1) stream per absolute 9x9 cell. In particular,
     * never subtract floating point world coordinates. Accumulate in absolute
     * cell z,x,shot order, including cells whose centers lie outside the query. */
    private void noise(Window w,double[] h,long salt) {
        Arrays.fill(h,0);
        int stride=w.x1-w.x0;
        for(int cz=floorDiv(w.z0-KERNEL,CELL);cz<=floorDiv(w.z1-1+KERNEL,CELL);cz++)
            for(int cx=floorDiv(w.x0-KERNEL,CELL);cx<=floorDiv(w.x1-1+KERNEL,CELL);cx++) {
                var r=new SplittableRandom(PlacementGeometry.priority(salt,"kernel",cx,cz));
                int count=0;
                for(double p=r.nextDouble();p>0.36787944117144233;p*=r.nextDouble()) count++;
                for(int k=0;k<count;k++) {
                    int x=cx*CELL+r.nextInt(CELL),z=cz*CELL+r.nextInt(CELL);
                    double fx=r.nextDouble(),fz=r.nextDouble(),amp=.2+r.nextDouble();
                    int left=max(w.x0,x-KERNEL+1),right=min(w.x1-1,x+KERNEL);
                    for(int j=max(w.z0,z-KERNEL+1);j<=min(w.z1-1,z+KERNEL);j++) {
                        double dz=(z-j)+fz,zz=dz*dz;
                        int p=(j-w.z0)*stride+left-w.x0;
                        for(int i=left;i<=right;i++,p++) {
                            double dx=(x-i)+fx,u=1-(dx*dx+zz)/(KERNEL*KERNEL);
                            if(u>0) h[p]+=amp*u*u;
                        }
                    }
                }
            }
    }

    /** Spatial buckets are always traversed in absolute row order, never hash order. */
    private static final class Bins<T> {
        final int width;
        final Map<P,List<T>> map=new HashMap<>();
        Bins(int width) { this.width=width; }
        void add(int x,int z,T value) {
            map.computeIfAbsent(new P(floorDiv(x,width),floorDiv(z,width)),k->new ArrayList<>()).add(value);
        }
        List<T> at(int x,int z) { return map.getOrDefault(new P(x,z),List.of()); }
    }
    private static P push(P p,Bins<P> bins) {
        double dx=0,dz=0;
        int bx=floorDiv(p.x,PUSH_REACH),bz=floorDiv(p.z,PUSH_REACH);
        for(int j=bz-1;j<=bz+1;j++) for(int i=bx-1;i<=bx+1;i++) for(P q:bins.at(i,j)) {
            int x=p.x-q.x,z=p.z-q.z,d=x*x+z*z;
            if(d==0 || d>=PUSH_REACH*PUSH_REACH) continue;
            double f=.38*(PUSH_REACH/sqrt(d)-1);
            dx+=x*f; dz+=z*f;
        }
        double f=PUSH/max(PUSH,StrictMath.hypot(dx,dz));
        int x=(int)round(f*dx),z=(int)round(f*dz);
        // Project rounding overshoot back inside the eight-chunk disk.
        if(x*x+z*z>PUSH*PUSH) {
            if(abs(x)>=abs(z)) x-=Integer.signum(x); else z-=Integer.signum(z);
        }
        return new P(p.x+x,p.z+z);
    }

    private Counts source(Window output,Window samples,double[] h,StructureRouteComparison.Fixed fixed,
                          Map<P,Draw> originals) {
        String set=fixed==null?SET_ID:fixed.set();
        long salt=PlacementGeometry.priority(seed,set+"/451p",0,0);
        noise(samples,h,salt);
        double probability=rates.forSource(fixed);
        var bins=new Bins<P>(PUSH_REACH);
        var active=new ArrayList<P>();
        var originalWindow=output.pad(originalHalo);
        var activeWindow=originalWindow.pad(HOP+PUSH);
        int stride=samples.x1-samples.x0,peaks=0,accepted=0;
        for(int z=samples.z0+1;z<samples.z1-1;z++) {
            int p=(z-samples.z0)*stride+1;
            for(int x=samples.x0+1;x<samples.x1-1;x++,p++) {
                double v=h[p];
                if(v<=0 || v<=h[p-1] || v<=h[p+1] || v<=h[p-stride] || v<=h[p+stride]
                        || v<=h[p-stride-1] || v<=h[p-stride+1] || v<=h[p+stride-1] || v<=h[p+stride+1]) continue;
                boolean inside=output.has(x,z);
                if(inside) peaks++;
                if(PlacementGeometry.densityFraction(salt,"thin",x,z)>=probability) continue;
                if(inside) accepted++;
                P point=new P(x,z);
                bins.add(x,z,point);
                if(activeWindow.has(x,z)) active.add(point);
            }
        }
        for(P point:active) {
            Draw d=draw(push(point,bins),fixed,set);
            if(d!=null && originalWindow.contains(d.first()))
                originals.merge(key(d.first()),d,(a,b)->compare(a,b)<=0?a:b);
        }
        return new Counts(peaks,accepted);
    }

    private Draw draw(P origin,StructureRouteComparison.Fixed fixed,String set) {
        Random r=new Random(PlacementGeometry.priority(seed,set+"/local",origin.x,origin.z));
        var basic=new ArrayList<StructureRouteComparison.Site>();
        var other=new ArrayList<StructureRouteComparison.Site>();
        for(int i=0;i<9;i++) {
            int x=0,z=0;
            if(i!=0) do {
                x=r.nextInt(2*HOP+1)-HOP; z=r.nextInt(2*HOP+1)-HOP;
            } while(x*x+z*z>HOP*HOP);
            var p=new StructureRouteComparison.Pos(origin.x+x,origin.z+z);
            String b=StructureRouteComparison.biome(seed,p);
            if(fixed!=null) {
                var s=b.equals(fixed.biome())?StructureRouteComparison.site(cfg,seed,p,set,fixed.id(),b,null,fixed.radius()):null;
                if(s==null && i==0) return null;
                if(s!=null && !basic.contains(s)) basic.add(s);
            } else if(!b.equals("swamp")) for(Group g:Group.values()) {
                var list=g==Group.BASIC?basic:other;
                String id=villageId(g,b);
                if(!list.isEmpty() && !list.getFirst().id().equals(id)) continue;
                int radius=34+(int)(PlacementGeometry.densityFraction(seed,id+"/size",p.x(),p.z())*24);
                var s=StructureRouteComparison.site(cfg,seed,p,set,id,b,g,radius);
                if(s!=null && !list.contains(s)) list.add(s);
            }
        }
        if(fixed==null) {
            Group g=VillageDistributionGeometry.choose(seed,origin.x,origin.z,StructureRouteComparison.BASIC,
                    !basic.isEmpty(),!other.isEmpty());
            if(g==null) return null;
            if(g!=Group.BASIC) basic=other;
        }
        return new Draw(origin,basic,PlacementGeometry.priority(seed,basic.getFirst().id(),origin.x,origin.z));
    }

    private static double visibility(StructureRouteComparison.Routes routes,StructureRouteComparison.Site a,
                                     StructureRouteComparison.Site old) {
        int hits=0;
        for(int k=routes.first(a);k<=routes.last(a);k++) {
            var line=routes.lines.get(k);
            if(line==null) continue;
            var l=line.lower(a); var r=line.higher(a);
            if(l==old) l=line.lower(old);
            if(r==old) r=line.higher(old);
            if(routes.penalty(a,l)==1) hits++;
            if(routes.penalty(a,r)==1) hits++;
        }
        return hits/8.0;
    }
    private static double dist(P a,P b) {
        int x=a.x-b.x,z=a.z-b.z;
        return sqrt(x*x+z*z);
    }
    private static int corner(P a,P b,P c,List<P> near) {
        int x=b.x-a.x,z=b.z-a.z,u=c.x-a.x,v=c.z-a.z;
        if(abs(x*u+z*v)>64*min(dist(a,b),dist(a,c))) return 0;
        P fourth=new P(b.x+u,b.z+v);
        for(P d:near) if(!d.equals(a)&&!d.equals(b)&&!d.equals(c)&&dist(d,fourth)<=64) return 18;
        return 3;
    }
    private static int triple(P a,P b,P c,List<P> near) {
        double ab=dist(a,b),bc=dist(b,c),ca=dist(c,a);
        double lo=min(ab,min(bc,ca)),hi=max(ab,max(bc,ca)),mid=ab+bc+ca-lo-hi;
        if(lo<=64) return 0;
        int x=b.x-a.x,z=b.z-a.z,u=c.x-a.x,v=c.z-a.z;
        if(abs(x*v-z*u)<=64*hi) {
            boolean axis=max(max(abs(x),abs(u)),abs(x-u))<=64 || max(max(abs(z),abs(v)),abs(z-v))<=64;
            boolean diagonal=abs(abs(x)-abs(z))<=90 && abs(abs(u)-abs(v))<=90 && abs(abs(x-u)-abs(z-v))<=90;
            return (axis?6:diagonal?5:2)+(mid<=1.2*lo?8:0);
        }
        return corner(a,b,c,near)+corner(b,c,a,near)+corner(c,a,b,near);
    }
    private static double score(StructureRouteComparison.Site a,StructureRouteComparison.Site old,
                                StructureRouteComparison.Neighborhood n) {
        double cost=visibility(n.east,a,old)+visibility(n.north,a,old);
        P p=key(a);
        var near=new ArrayList<P>();
        int x=floorDiv(p.x,BIN),z=floorDiv(p.z,BIN);
        for(int j=z-1;j<=z+1;j++) for(int i=x-1;i<=x+1;i++) {
            for(var s:n.bins.getOrDefault(new StructureRouteComparison.Pos(i,j),List.of())) {
                if(s==old || !s.id().equals(a.id())) continue;
                P q=key(s);
                if(dist(p,q)<=BIN) near.add(q);
            }
        }
        for(int i=0;i<near.size();i++) for(int j=0;j<i;j++) cost+=triple(p,near.get(i),near.get(j),near);
        return cost;
    }
    private static StructureRouteComparison.Site propose(Draw d,Map<P,Draw> originals,
                                                         StructureRouteComparison.Neighborhood n) {
        var old=d.first(); var best=old;
        if(d.options.size()==1) return old;
        double low=score(old,old,n);
        for(var s:d.options) {
            if(low==0) break;
            if(!s.id().equals(old.id()) || originals.containsKey(key(s)) || dist(key(old),key(s))>ALT_BLOCKS) continue;
            double cost=score(s,old,n);
            if(cost<low) { best=s; low=cost; } // ties keep earlier absolute-origin hop
        }
        return best;
    }

    /** No cache or subdivision: every call synthesizes this entire window afresh. */
    public Sample recompute(Window output) {
        var samples=output.pad(peakHaloChunks()+1);
        var h=new double[multiplyExact(samples.x1-samples.x0,samples.z1-samples.z0)];
        var originals=new HashMap<P,Draw>();
        var counts=new TreeMap<String,Counts>();
        for(var f:StructureRouteComparison.FIXED) counts.put(f.set(),source(output,samples,h,f,originals));
        counts.put(SET_ID,source(output,samples,h,null,originals));
        var draws=new ArrayList<>(originals.values());
        draws.sort(AbsoluteStructurePlanner::compare);
        var n=new StructureRouteComparison.Neighborhood();
        for(Draw d:draws) n.add(d.first());
        var movers=output.pad(conflict+3*ALT);
        draws.removeIf(d->!movers.contains(d.first()));
        var proposals=new ArrayList<StructureRouteComparison.Site>(draws.size());
        var uses=new HashMap<P,Integer>();
        for(Draw d:draws) {
            var s=propose(d,originals,n);
            proposals.add(s);
            uses.merge(key(s),1,Integer::sum);
        }
        var relevant=output.pad(conflict);
        int width=conflict*16;
        var bins=new Bins<StructureRouteComparison.Site>(width);
        var candidates=new ArrayList<StructureRouteComparison.Site>();
        for(int i=0;i<draws.size();i++) {
            var s=proposals.get(i);
            if(uses.get(key(s))>1) s=draws.get(i).first();
            if(relevant.contains(s)) bins.add(s.x(),s.z(),s);
            if(output.contains(s)) candidates.add(s);
        }
        candidates.removeIf(a->{
            int x=floorDiv(a.x(),width),z=floorDiv(a.z(),width);
            for(int j=z-1;j<=z+1;j++) for(int i=x-1;i<=x+1;i++)
                for(var b:bins.at(i,j)) if(b.viable().defeats(a.viable())) return true;
            return false;
        });
        sortSites(candidates);
        return new Sample(List.copyOf(candidates),Map.copyOf(counts));
    }
    private static void sortSites(List<StructureRouteComparison.Site> sites) {
        sites.sort(Comparator.comparingInt(StructureRouteComparison.Site::z)
                .thenComparingInt(StructureRouteComparison.Site::x).thenComparing(StructureRouteComparison.Site::id));
    }

    public RegionCache cache(int fixedCapacity) { return new RegionCache(fixedCapacity); }
    public final class RegionCache {
        public static final int SIDE=128;
        private record Region(List<StructureRouteComparison.Site> sites,Map<P,StructureRouteComparison.Site> chunks) {}
        private final LinkedHashMap<P,CompletableFuture<Region>> entries=new LinkedHashMap<>(16,.75f,true);
        private final int capacity;
        private long loads,evictions;
        private RegionCache(int capacity) {
            if(capacity<1) throw new IllegalArgumentException("capacity");
            this.capacity=capacity;
        }
        public synchronized int size() { return entries.size(); }
        public synchronized long loads() { return loads; }
        public synchronized long evictions() { return evictions; }

        // The executing caller owns a miss. Never reserve a slot for a queued
        // executor job: even synchronous queries on a single worker can progress.
        private Region region(int rx,int rz) {
            P key=new P(rx,rz);
            CompletableFuture<Region> future;
            boolean owner=false;
            synchronized(this) {
                while((future=entries.get(key))==null) {
                    if(entries.size()==capacity) {
                        var it=entries.values().iterator();
                        while(it.hasNext()) if(it.next().isDone()) { it.remove(); evictions++; break; }
                    }
                    if(entries.size()<capacity) {
                        future=new CompletableFuture<>();
                        entries.put(key,future);
                        loads++;
                        owner=true;
                        break;
                    }
                    try { wait(); }
                    catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new CompletionException(e); }
                }
            }
            if(!owner) return future.join();
            try {
                int x=rx*SIDE,z=rz*SIDE;
                var sites=recompute(new Window(x,z,x+SIDE,z+SIDE)).sites();
                var chunks=new HashMap<P,StructureRouteComparison.Site>();
                for(var s:sites) chunks.put(new P(floorDiv(s.x(),16),floorDiv(s.z(),16)),s);
                var result=new Region(sites,Map.copyOf(chunks));
                future.complete(result);
                return result;
            } catch(RuntimeException | Error e) {
                future.completeExceptionally(e);
                synchronized(this) { entries.remove(key,future); }
                throw e;
            } finally { synchronized(this) { notifyAll(); } }
        }
        public Optional<StructureRouteComparison.Site> chunk(int x,int z) {
            return Optional.ofNullable(region(floorDiv(x,SIDE),floorDiv(z,SIDE)).chunks.get(new P(x,z)));
        }
        public List<StructureRouteComparison.Site> range(Window w) {
            var result=new ArrayList<StructureRouteComparison.Site>();
            for(int rz=floorDiv(w.z0,SIDE);rz<=floorDiv(w.z1-1,SIDE);rz++)
                for(int rx=floorDiv(w.x0,SIDE);rx<=floorDiv(w.x1-1,SIDE);rx++)
                    for(var s:region(rx,rz).sites) if(w.contains(s)) result.add(s);
            sortSites(result);
            return List.copyOf(result);
        }
        public CompletableFuture<Void> prefetch(Window w,Executor executor) {
            return CompletableFuture.runAsync(()->{
                for(int rz=floorDiv(w.z0,SIDE);rz<=floorDiv(w.z1-1,SIDE);rz++)
                    for(int rx=floorDiv(w.x0,SIDE);rx<=floorDiv(w.x1-1,SIDE);rx++) region(rx,rz);
            },executor);
        }
    }
}
