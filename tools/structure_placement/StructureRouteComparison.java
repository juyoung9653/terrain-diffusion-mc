import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Snapshot;
import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import com.github.xandergos.terraindiffusionmc.world.structure.PlacementGeometry;
import com.github.xandergos.terraindiffusionmc.world.structure.PlacementGeometry.*;
import com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry;
import com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry.Group;
import com.google.gson.GsonBuilder;
import java.nio.file.*;
import java.util.*;
import static com.github.xandergos.terraindiffusionmc.world.structure.VillageDistributionGeometry.SET_ID;

/** Offline proxy only: native spread anchors and arbitration, synthetic biomes, starts and footprints. */
public final class StructureRouteComparison {
    static final int HALF=4096, STEP=64, VIEW=256, REACH=1536, BASIC=70;
    static final int SPACING=VillageDistributionGeometry.microSpacing(500,2), CELL=3*SPACING;
    static final String[] BIOMES={"desert","plains","savanna","snowy","taiga","swamp"};
    record Fixed(String set,String id,String biome,int salt,int radius) {}
    static final List<Fixed> FIXED=List.of(
            new Fixed("minecraft:desert_pyramids","minecraft:desert_pyramid","desert",14357617,11),
            new Fixed("minecraft:igloos","minecraft:igloo","snowy",14357618,5),
            new Fixed("minecraft:swamp_huts","minecraft:swamp_hut","swamp",14357620,6));
    record Pos(int x,int z) {} // chunk coordinates
    record Site(String id,String biome,Group group,int x,int z,Viable viable) {}
    record Slot(int rank,boolean fixed,List<Site> options) {}

    static Random grid(long seed,int rx,int rz,int salt) {
        return new Random(rx*341873128712L+rz*132897987541L+seed+salt);
    }
    static Pos draw(Random random,int rx,int rz,int spacing,int separation) {
        return new Pos(rx*spacing+random.nextInt(spacing-separation),rz*spacing+random.nextInt(spacing-separation));
    }
    // Nearest jittered 640-block climate patch. No world, terrain models or live biome queries.
    static String biome(long seed,Pos p) {
        int bx=Math.floorDiv(p.x,40),bz=Math.floorDiv(p.z,40),best=Integer.MAX_VALUE,index=0;
        for(int i=bx-1;i<=bx+1;i++) for(int j=bz-1;j<=bz+1;j++) {
            long h=PlacementGeometry.priority(seed,"climate",i,j);
            int dx=i*40+8+(int)((h>>>16)%24)-p.x,dz=j*40+8+(int)((h>>>40)%24)-p.z;
            int d=dx*dx+dz*dz;
            if(d<best) { best=d; index=(int)((h&65535)%BIOMES.length); }
        }
        return BIOMES[index];
    }
    static Site site(Snapshot cfg,long seed,Pos p,String set,String id,String biome,Group group,int radius) {
        var policy=cfg.resolve(id);
        double m=policy.spacingMultiplier();
        boolean eligible=group==null ? PlacementGeometry.densityFraction(seed,set,p.x,p.z)<1/(m*m)
                : VillageDistributionGeometry.densityEligible(seed,id,p.x,p.z,m);
        if(!eligible || PlacementGeometry.densityFraction(seed,"synthetic-fit",p.x,p.z)>(group==null?.88:.58)) return null;
        int x=p.x*16+8,z=p.z*16+8;
        var box=new Rect(x-radius,z-radius,x+radius,z+radius);
        var candidate=new Candidate(set,p.x,p.z,policy.reservationRadiusBlocks(),policy.minGapBlocks(),
                PlacementGeometry.priority(seed,set,p.x,p.z),0);
        return new Site(id,biome,group,x,z,new Viable(candidate,box,box.inflate(policy.blendRadiusBlocks()),cfg.gap(id)));
    }
    static int rank(long seed,String set,int x,int z) {
        return Math.floorMod(PlacementGeometry.priority(seed,set+"/rank",x,z),9);
    }
    static List<Slot> slots(Snapshot cfg,long seed,int halo) {
        var slots=new ArrayList<Slot>();
        int regions=(HALF+halo+511)/512;
        for(Fixed f:FIXED) for(int i=-regions;i<regions;i++) for(int j=-regions;j<regions;j++) {
            Random rng=grid(seed,i,j,f.salt);
            var options=new ArrayList<Site>();
            // Only a viable native first draw earns a slot. Extra legal in-region draws
            // are synthetic relocation options, never extra spawns or retries for failed slots.
            for(int n=0;n<9;n++) {
                Pos p=draw(rng,i,j,32,8);
                Site s=f.biome.equals(biome(seed,p)) ? site(cfg,seed,p,f.set,f.id,f.biome,null,f.radius) : null;
                if(s!=null && !options.contains(s)) options.add(s);
                if(options.isEmpty()) break;
            }
            if(!options.isEmpty()) slots.add(new Slot(rank(seed,f.set,i,j),true,options));
        }
        int cells=(HALF+halo+CELL*16-1)/(CELL*16);
        for(int i=-cells;i<cells;i++) for(int j=-cells;j<cells;j++) {
            var hops=new ArrayList<Pos>();
            for(var micro:VillageDistributionGeometry.microcells(i*CELL,j*CELL,SPACING,2)) {
                int rx=Math.floorDiv(micro.x(),SPACING),rz=Math.floorDiv(micro.z(),SPACING);
                hops.add(draw(grid(seed,rx,rz,0x54445631),rx,rz,SPACING,0));
            }
            hops.sort(Comparator.comparingLong(p->PlacementGeometry.priority(seed,SET_ID+"/hop",p.x,p.z)));
            var groups=new EnumMap<Group,List<Site>>(Group.class);
            for(Group g:Group.values()) groups.put(g,new ArrayList<>());
            for(Pos p:hops) {
                String b=biome(seed,p);
                if(b.equals("swamp")) continue;
                for(Group g:Group.values()) {
                    String id=(g==Group.BASIC ? "terrain-diffusion-mc:basic_village_" : "minecraft:village_")+b;
                    int radius=34+(int)(PlacementGeometry.densityFraction(seed,id+"/size",p.x,p.z)*24);
                    Site s=site(cfg,seed,p,SET_ID,id,b,g,radius);
                    if(s!=null) groups.get(g).add(s);
                }
            }
            // Freeze the production 70:30 draw (including availability fallback) for both arms.
            Group selected=VillageDistributionGeometry.choose(seed,i,j,BASIC,!groups.get(Group.BASIC).isEmpty(),
                    !groups.get(Group.DISTINCTIVE).isEmpty());
            if(selected!=null) slots.add(new Slot(rank(seed,SET_ID,i,j),false,groups.get(selected)));
        }
        slots.sort(Comparator.comparingInt(Slot::rank).reversed());
        return slots;
    }

    static boolean similar(Site a,Site b) {
        return a.group!=null && b.group!=null && a.biome.equals(b.biome) && !a.id.equals(b.id);
    }
    // Each phase-zero route is ordered along travel. Only the two immediate neighbors
    // of an insertion can become consecutive discoveries, regardless of shared visibility.
    static final class Routes {
        final boolean east;
        final Comparator<Site> order;
        final Map<Integer,NavigableSet<Site>> lines=new HashMap<>();
        Routes(boolean east) {
            this.east=east;
            order=Comparator.comparingInt(this::along).thenComparingInt(this::across).thenComparing(Site::id);
        }
        int along(Site s) { return east?s.x:s.z; }
        int across(Site s) { return east?s.z:s.x; }
        int first(Site s) { return Math.floorDiv(across(s)-VIEW-1,STEP)+1; }
        int last(Site s) { return Math.floorDiv(across(s)+VIEW,STEP); }
        void add(Site s) {
            for(int k=first(s);k<=last(s);k++) lines.computeIfAbsent(k,ignored->new TreeSet<>(order)).add(s);
        }
        double penalty(Site a,Site b) {
            if(b==null || Math.abs(along(a)-along(b))>REACH) return 0;
            return a.id.equals(b.id)?1.0:similar(a,b)?.3:0;
        }
        double cost(Site s) {
            double score=0;
            for(int k=first(s);k<=last(s);k++) {
                var line=lines.get(k);
                if(line!=null) score+=penalty(s,line.lower(s))+penalty(s,line.higher(s));
            }
            return score/8.0;
        }
    }
    static final class Neighborhood {
        final Routes east=new Routes(true),north=new Routes(false);
        final Map<Pos,List<Site>> bins=new HashMap<>();
        void add(Site s) {
            east.add(s); north.add(s);
            var key=new Pos(Math.floorDiv(s.x,REACH),Math.floorDiv(s.z,REACH));
            bins.computeIfAbsent(key,ignored->new ArrayList<>()).add(s);
        }
        double cost(Site a) {
            double score=east.cost(a)+north.cost(a);
            int x=Math.floorDiv(a.x,REACH),z=Math.floorDiv(a.z,REACH);
            for(int i=x-1;i<=x+1;i++) for(int j=z-1;j<=z+1;j++) {
                for(Site b:bins.getOrDefault(new Pos(i,j),List.of())) {
                    int dx=Math.abs(a.x-b.x),dz=Math.abs(a.z-b.z);
                    if(dx>REACH || dz>REACH) continue;
                    boolean same=a.id.equals(b.id),like=similar(a,b);
                    double near=Math.max(0,1-Math.sqrt(dx*dx+dz*dz)/(same?960:like?720:480));
                    score+=near*near*(same?4:like?2:1);
                    if(a.viable.bounds().conflicts(b.viable.bounds(),a.viable.gap().against(b.viable.gap()))) score+=6;
                }
            }
            return score;
        }
    }
    static List<Site> select(List<Slot> pool,boolean hybrid) {
        var placed=new ArrayList<Site>();
        var neighbors=new Neighborhood();
        // Publish a whole rank at a time. All fixed ranks remain visible throughout the village pass.
        for(boolean fixed:new boolean[]{true,false}) for(int rank=8;rank>=0;rank--) {
            int start=placed.size();
            for(Slot slot:pool) if(slot.fixed==fixed && slot.rank==rank) {
                Site chosen=slot.options.getFirst();
                if(hybrid && slot.options.size()>1) {
                    double best=Double.POSITIVE_INFINITY;
                    for(Site s:slot.options) {
                        double penalty=neighbors.cost(s);
                        if(penalty<best) { chosen=s; best=penalty; }
                    }
                }
                placed.add(chosen);
            }
            if(hybrid) for(int i=start;i<placed.size();i++) neighbors.add(placed.get(i));
        }
        // Just like preflight, even a defeated rival can defeat a lower-priority start.
        var winners=new ArrayList<Site>();
        outer: for(Site a:placed) {
            if(a.x< -HALF || a.x>=HALF || a.z< -HALF || a.z>=HALF) continue;
            for(Site b:placed) if(b.viable.defeats(a.viable)) continue outer;
            winners.add(a);
        }
        return winners;
    }

    static final class Stats {
        int count,basic,distinctive,desertVillages,desertViolations,gapViolations;
        long transitions,repeats,villageRepeats,fixedRepeats,similarOnly;
        Double minDesertEdgeGap;
        Map<String,Integer> types=new TreeMap<>();
        double repeatRate,similarOnlyRate,repeatOrSimilarRate;
        void add(List<Site> sites) {
            add(sites,HALF);
        }
        void add(List<Site> sites,int half) {
            count+=sites.size();
            for(int i=0;i<sites.size();i++) {
                Site a=sites.get(i);
                types.merge(a.id,1,Integer::sum);
                if(a.group==Group.BASIC) basic++;
                if(a.group==Group.DISTINCTIVE) distinctive++;
                boolean desert=VillageDistributionGeometry.isDesertVillage(a.id);
                if(desert) desertVillages++;
                for(int j=0;j<i;j++) {
                    Site b=sites.get(j);
                    Rect u=a.viable.bounds(),v=b.viable.bounds();
                    boolean conflict=u.conflicts(v,a.viable.gap().against(b.viable.gap()));
                    if(conflict) gapViolations++;
                    if(!desert || !VillageDistributionGeometry.isDesertVillage(b.id)) continue;
                    if(conflict) desertViolations++;
                    int dx=Math.max(0,Math.max(u.minX()-v.maxX(),v.minX()-u.maxX())-1);
                    int dz=Math.max(0,Math.max(u.minZ()-v.maxZ(),v.minZ()-u.maxZ())-1);
                    double gap=Math.hypot(dx,dz);
                    if(minDesertEdgeGap==null || gap<minDesertEdgeGap) minDesertEdgeGap=gap;
                }
            }
            routes(sites,half);
        }
        void routes(List<Site> sites) {
            routes(sites,HALF);
        }
        void routes(List<Site> sites,int half) {
            // Held-out phase 32. Reverse travel reverses every adjacency, so count it twice.
            for(boolean east:new boolean[]{true,false}) {
                var ordered=new ArrayList<>(sites);
                ordered.sort(Comparator.comparingInt((Site s)->east?s.x:s.z).thenComparingInt(s->east?s.z:s.x));
                for(int line=-half+STEP/2;line<half;line+=STEP) {
                    Site prev=null;
                    for(Site s:ordered) if(Math.abs((east?s.z:s.x)-line)<=VIEW) {
                        if(prev!=null && (east?s.x-prev.x:s.z-prev.z)<=REACH) {
                            transitions+=2;
                            if(prev.id.equals(s.id)) {
                                repeats+=2;
                                if(s.group==null) fixedRepeats+=2;
                                else villageRepeats+=2;
                            }
                            else if(similar(prev,s)) similarOnly+=2;
                        }
                        prev=s;
                    }
                }
            }
            if(transitions>0) {
                repeatRate=(double)repeats/transitions;
                similarOnlyRate=(double)similarOnly/transitions;
                repeatOrSimilarRate=(double)(repeats+similarOnly)/transitions;
            }
        }
    }
    record Pair(long seed,int slotsIncludingHalo,int optionsIncludingHalo,Stats baseline,Stats hybrid) {}

    // Post-hoc sensitivity analysis only. No new arbitration, relocation or regeneration.
    static final int DRAWS=8;
    record Draw(int trial,int sites,long transitions,long repeats,long similarOnly) {
        Draw plus(Draw other) {
            return new Draw(trial,sites+other.sites,transitions+other.transitions,
                    repeats+other.repeats,similarOnly+other.similarOnly);
        }
    }
    static Draw thin(long seed,int trial,List<Site> sites,Map<String,Integer> quotas) {
        // Identical random keys for the same seed, trial, ID and center in either arm.
        var order=new ArrayList<>(sites);
        order.sort(Comparator.comparingLong(s->PlacementGeometry.priority(seed,s.id+"/thin/"+trial,s.x,s.z)));
        var left=new HashMap<>(quotas);
        var kept=new ArrayList<Site>();
        for(Site s:order) if(left.getOrDefault(s.id,0)>0) {
            kept.add(s);
            left.put(s.id,left.get(s.id)-1);
        }
        if(left.values().stream().anyMatch(n->n!=0)) throw new AssertionError("Unmatched ID quota");
        var stats=new Stats();
        stats.routes(kept);
        return new Draw(trial,kept.size(),stats.transitions,stats.repeats,stats.similarOnly);
    }
    static final class MatchedArm {
        final List<Draw> draws=new ArrayList<>();
        long totalSiteObservations,totalTransitions,totalRepeats,totalSimilarOnly;
        int drawsWithTransitions;
        Double meanRepeatRate,meanRepeatOrSimilarRate;
        MatchedArm() {
            for(int trial=0;trial<DRAWS;trial++) draws.add(new Draw(trial,0,0,0,0));
        }
        void add(Draw d) { draws.set(d.trial,draws.get(d.trial).plus(d)); }
        void finish() {
            double same=0,either=0;
            for(Draw d:draws) {
                totalSiteObservations+=d.sites;
                totalTransitions+=d.transitions;
                totalRepeats+=d.repeats;
                totalSimilarOnly+=d.similarOnly;
                if(d.transitions==0) continue;
                drawsWithTransitions++;
                same+=(double)d.repeats/d.transitions;
                either+=(double)(d.repeats+d.similarOnly)/d.transitions;
            }
            if(drawsWithTransitions>0) {
                meanRepeatRate=same/drawsWithTransitions;
                meanRepeatOrSimilarRate=either/drawsWithTransitions;
            }
        }
    }
    record MatchedSeed(long seed,Map<String,Integer> retainedPerIdPerDraw,MatchedArm baseline,MatchedArm hybrid) {}
    static final class ThinningDiagnostic {
        final String scope="Post-hoc random thinning of accepted starts only, NOT a generation method. "
                +"Per seed and ID retain the smaller count in both arms, then recompute consecutive visibility. "
                +"Rates are arithmetic means of nonempty draws; overall pools seeds within each draw first. "
                +"Sample totals count repeated observations across draws, not independent worlds.";
        final int drawsPerSeed=DRAWS;
        final MatchedArm baseline=new MatchedArm(),hybrid=new MatchedArm();
        final List<MatchedSeed> perSeed=new ArrayList<>();
        void add(long seed,List<Site> a,List<Site> b,Stats sa,Stats sb) {
            var quotas=new TreeMap<>(sa.types);
            sb.types.keySet().forEach(id->quotas.putIfAbsent(id,0));
            quotas.replaceAll((id,n)->Math.min(n,sb.types.getOrDefault(id,0)));
            var first=new MatchedArm(); var second=new MatchedArm();
            for(int trial=0;trial<DRAWS;trial++) {
                Draw x=thin(seed,trial,a,quotas),y=thin(seed,trial,b,quotas);
                first.add(x); second.add(y); baseline.add(x); hybrid.add(y);
            }
            first.finish(); second.finish();
            perSeed.add(new MatchedSeed(seed,quotas,first,second));
        }
    }
    static void show(String label,Stats s) {
        System.out.printf(Locale.ROOT,"%s count=%d transitions=%d repeat=%.3f%% similarOnly=%.3f%% desertMin=%s violations=%d%n",
                label,s.count,s.transitions,100*s.repeatRate,100*s.similarOnlyRate,s.minDesertEdgeGap,s.gapViolations);
    }
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]);
        PlatformPaths.configure(dir,dir.getParent());
        var cfg=StructurePlacementConfig.snapshot();
        var results=new ArrayList<Pair>();
        Stats baseline=new Stats(),hybrid=new Stats();
        var thinning=new ThinningDiagnostic();
        int maxGap=Math.max(1024,cfg.distances().desertVillageGapBlocks());
        for(int gap:cfg.distances().sameIdGapBlocks().values()) maxGap=Math.max(maxGap,gap);
        int halo=Math.max(2*REACH,maxGap+256);
        for(long seed=1;seed<=12;seed++) {
            var pool=slots(cfg,seed,halo);
            var a=select(pool,false); var b=select(pool,true);
            Stats sa=new Stats(),sb=new Stats(); sa.add(a); sb.add(b);
            baseline.add(a); hybrid.add(b);
            thinning.add(seed,a,b,sa,sb);
            results.add(new Pair(seed,pool.size(),pool.stream().mapToInt(s->s.options.size()).sum(),sa,sb));
        }
        var report=new LinkedHashMap<String,Object>();
        report.put("scope","Synthetic climate, suitability, starts, sizes and fixed-type relocation; not Minecraft generation. TD v2 forced on; distances and density from snapshot.");
        report.put("geometry",Map.of("side",2*HALF,"halo",halo,"cell",CELL*16,"hops",9,"basicPercent",BASIC,
                "pathSpacing",STEP,"evaluationOffset",STEP/2,"lateral",VIEW,"maxLongitudinal",REACH));
        report.put("metrics","Four directions, consecutive visible centers; repeat = same ID, similarOnly = distinct village IDs in same biome. Pooled rates by transitions; desert gap = empty edge distance.");
        report.put("policy",cfg.document()); report.put("structureDistances",cfg.distances());
        report.put("baseline",baseline); report.put("hybrid",hybrid); report.put("perSeed",results);
        thinning.baseline.finish(); thinning.hybrid.finish();
        report.put("postHocMatchedThinning",thinning);
        Files.writeString(Path.of(args[1]),new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(report));
        show("baseline",baseline); show("hybrid",hybrid);
        if(baseline.gapViolations+hybrid.gapViolations!=0) throw new AssertionError("Pair distance violation");
    }
}
