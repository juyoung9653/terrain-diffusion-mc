package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.world.IndependentCaves;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel;
import com.google.gson.Gson;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.FutureTask;

/** Optional server-only survey. Model predictions select chunks but never count as observed biomes. */
final class BiomeSurvey {
    private static final int WINDOW = 1024, BATCH = 3, TICKS = 100;
    private record Plan(Long seed, List<List<Integer>> windows, List<String> want, List<List<Integer>> sites,
                        boolean reefSearch) {}
    private record Previous(boolean success, String phase, long seed, int naturalProfile, int habitatRevision, int surveyHeight,
                            List<List<Integer>> surveyWindows, List<String> surveyWant, List<List<Integer>> surveySites,
                            Map<String,List<Integer>> predictedChunks, List<List<Integer>> surveyChunks,
                            List<ReefWindow> reefWindows) {}
    private record Measurement(int cx, int cz, int tickingTicks, Map<String,Integer> quartBiomes,
                               Map<String,Integer> surfaceBiomes) {}
    private record Candidate(int cx, int cz, int hits, int support) {}
    private record BatchTiming(int first, int count, long readyNanos, long allocatedBytes, long maxSampledHeapBytes) {}

    private final ReefSearch reefs;
    private final Plan plan;
    private final Map<String,Object> report;
    private final FutureTask<Map<String,List<Integer>>> search;
    private final List<List<Integer>> previous;
    private final List<Measurement> measured = new ArrayList<>();
    private final List<ChunkPos> forced = new ArrayList<>();
    private List<ChunkPos> sites, active;
    private int waited, ready;
    private final List<BatchTiming> timings = new ArrayList<>();
    private long startNanos, startBytes, peakHeap;

    private static long allocatedBytes() {
        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled())
            return bean.getTotalThreadAllocatedBytes();
        return -1;
    }

    private BiomeSurvey(Plan plan, Map<String,Object> report, FutureTask<Map<String,List<Integer>>> search,
                        List<List<Integer>> previous, ReefSearch reefs) {
        this.reefs = reefs;
        this.plan = plan;
        this.report = report;
        this.search = search;
        this.previous = previous;
    }

    static BiomeSurvey begin(ServerLevel level, Map<String,Object> report, String path) throws Exception {
        var gson = new Gson();
        var plan = gson.fromJson(Files.readString(Path.of(path)), Plan.class);
        if (plan.seed == null || plan.seed != level.getSeed() || plan.windows.size() > 32 || plan.sites.size() > 64
                || plan.windows.isEmpty() && plan.sites.isEmpty() || new HashSet<>(plan.want).size() != plan.want.size())
            throw new IllegalArgumentException("Invalid biome survey plan");
        for (var point : plan.sites) validate(point, false);
        for (var point : plan.windows) validate(point, true);
        var source = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
        if (source == null || !source.independentBiomes() || !(report.get("independentPalette") instanceof List<?> palette)
                || !palette.containsAll(plan.want)) throw new IllegalArgumentException("Wrong independent biome palette");
        var reefs = plan.reefSearch ? new ReefSearch(plan,source) : null;
        report.put("surveyWindows",plan.windows);
        report.put("surveyWant",plan.want);
        report.put("surveySites",plan.sites);
        report.put("surveyHeight",level.getHeight());
        report.put("surfaceHeightmap","MOTION_BLOCKING_NO_LEAVES");
        int top = (level.getMaxBuildHeight()-1) >> 2;
        if ("restart".equals(report.get("phase"))) {
            // Exactly the same sample on restart, even when a ranking tie could have changed.
            Path old = level.getServer().getWorldPath(LevelResource.ROOT).resolve("surface-fresh.json");
            var prior = gson.fromJson(Files.readString(old),Previous.class);
            if (!prior.success || !"fresh".equals(prior.phase) || prior.seed != level.getSeed()
                    || prior.habitatRevision != source.habitatRevision()
                    || prior.naturalProfile != source.naturalTerrainProfile() || prior.surveyHeight != level.getHeight()
                    || !plan.windows.equals(prior.surveyWindows) || !plan.sites.equals(prior.surveySites)
                    || !plan.want.equals(prior.surveyWant) || prior.surveyChunks == null || prior.predictedChunks == null)
                throw new IllegalStateException("Missing or incompatible initial survey");
            if (plan.reefSearch != (prior.reefWindows != null))
                throw new IllegalStateException("Changed reef survey mode");
            if (reefs != null) reefs.windows.addAll(prior.reefWindows);
            var cached = new FutureTask<>(() -> prior.predictedChunks);
            cached.run();
            return new BiomeSurvey(plan,report,cached,prior.surveyChunks,reefs);
        }
        int floor = level.getMinBuildHeight();
        int scale = WorldScaleManager.getCurrentScale();
        var caves = new IndependentCaves(level.registryAccess().lookupOrThrow(Registries.BIOME),
                source.naturalTerrainProfile());
        var search = new FutureTask<>(() -> reefs == null
                ? predict(source, caves, scale, floor, top, plan) : reefs.scan(source,plan));
        Thread.ofPlatform().daemon().name("td-biome-survey").start(search);
        return new BiomeSurvey(plan, report, search, null, reefs);
    }

    // Opt-in diagnostic. Do not call predict() or re-query the biome source for these tiles.
    private record ReefPoint(int x, int bedY, int z, float temperature, float exposure) {}
    private record ReefWindow(int x0, int z0, int sampled, int marine, int warm, int depth10to12,
                              int calm, int candidateChunks, int calmChunks,
                              int hits, int calmHits, List<ReefPoint> selected,
                              int byCountHits, int byCountCalmHits, List<ReefPoint> byCount,
                              boolean selectionChanged, boolean otherCandidateChunk) {}
    private record ReefSample(String stage, int x, int z, int floorY, String biome, int waterMask,
                              int waterDepthCapped13, List<String> floorToPlusFour) {}

    private static final class ReefSearch {
        private static final float CALM = 0.40F;
        private static final int MAX_WINDOWS = 8, MAX_TILES = 512;
        private final List<ReefWindow> windows = new ArrayList<>();
        private final List<ReefSample> samples = new ArrayList<>();

        private static final class Group {
            int hits, calmHits;
            ReefPoint best;
            void add(ReefPoint p) {
                hits++;
                if (p.exposure < CALM) calmHits++;
                if (best == null || ORDER_POINT.compare(p,best) < 0) best = p;
            }
        }
        private static final Comparator<ReefPoint> ORDER_POINT = Comparator.comparingDouble(ReefPoint::exposure)
                .thenComparingInt(ReefPoint::z).thenComparingInt(ReefPoint::x);
        private static final Comparator<Group> ORDER_GROUP = Comparator.comparingInt((Group g) -> g.hits)
                .reversed().thenComparing(g -> g.best,ORDER_POINT);
        // A single sheltered column beats any number of exposed ones. With no calm columns
        // this order is identical to the original count, exposure and coordinate ranking.
        private static final Comparator<Group> CALM_FIRST = Comparator.comparingInt((Group g) -> g.calmHits)
                .reversed().thenComparing(ORDER_GROUP);

        private static final class Window {
            final int x0, z0;
            int sampled, marine, warm, depth;
            final Map<ChunkPos,Group> groups = new HashMap<>();
            Window(int x0, int z0) { this.x0 = x0; this.z0 = z0; }

            ReefWindow finish() {
                if (sampled != (WINDOW/4)*(WINDOW/4)) throw new IllegalStateException("Partial reef window");
                var all = groups.values();
                var byCount = all.stream().min(ORDER_GROUP).orElse(null);
                var chosen = all.stream().min(CALM_FIRST).orElse(null);
                int calm = all.stream().mapToInt(g -> g.calmHits).sum();
                int calmChunks = (int)all.stream().filter(g -> g.calmHits > 0).count();
                return new ReefWindow(x0,z0,sampled,marine,warm,depth,calm,all.size(),calmChunks,
                        chosen == null ? 0 : chosen.hits, chosen == null ? 0 : chosen.calmHits,
                        chosen == null ? List.of() : List.of(chosen.best),
                        byCount == null ? 0 : byCount.hits, byCount == null ? 0 : byCount.calmHits,
                        byCount == null ? List.of() : List.of(byCount.best),
                        chosen != byCount, all.size() > 1);
            }
        }

        ReefSearch(Plan plan, TerrainDiffusionBiomeSource source) {
            if (source.naturalTerrainProfile() != 6 || WorldScaleManager.getCurrentScale() != 1
                    || !source.ecologyShowcase().isEmpty() || !plan.want.equals(List.of("minecraft:warm_ocean"))
                    || plan.windows.isEmpty() || plan.windows.size() > MAX_WINDOWS || plan.sites.isEmpty())
                throw new IllegalArgumentException("Expected profile 6, scale 1, a control and 1..8 reef windows");
            for (int i = 0; i < plan.windows.size(); i++) {
                var w = plan.windows.get(i);
                int x = w.getFirst(), z = w.getLast();
                if (x+WINDOW-1 > 29_990_000 || z+WINDOW-1 > 29_990_000)
                    throw new IllegalArgumentException("Reef window outside world");
                for (var earlier : plan.windows.subList(0,i))
                    if (Math.abs(x-earlier.getFirst()) < WINDOW && Math.abs(z-earlier.getLast()) < WINDOW)
                        throw new IllegalArgumentException("Overlapping reef windows");
            }
        }

        Map<String,List<Integer>> scan(TerrainDiffusionBiomeSource source, Plan plan) {
            int size = TerrainDiffusionConfig.tileSize();
            if (size < 128 || size > 1024 || size % 4 != 0)
                throw new IllegalArgumentException("Unsupported reef tile size");
            var areas = new ArrayList<Window>();
            record Tile(int x, int z) {}
            var tiles = new LinkedHashMap<Tile,List<Window>>();
            for (var w : plan.windows) {
                var area = new Window(w.getFirst(),w.getLast());
                areas.add(area);
                for (int tz = Math.floorDiv(area.z0,size)*size; tz < area.z0+WINDOW; tz += size)
                    for (int tx = Math.floorDiv(area.x0,size)*size; tx < area.x0+WINDOW; tx += size)
                        tiles.computeIfAbsent(new Tile(tx,tz), k -> new ArrayList<>()).add(area);
            }
            if (tiles.size() > MAX_TILES) throw new IllegalArgumentException("Too many reef tiles");
            for (var entry : tiles.entrySet()) {
                if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Survey cancelled");
                int tx = entry.getKey().x(), tz = entry.getKey().z();
                var tile = LocalTerrainProvider.getInstance().fetchHeightmap(tz,tx,tz+size,tx+size);
                for (var w : entry.getValue()) {
                    for (int z = Math.max(tz,w.z0); z < Math.min(tz+size,w.z0+WINDOW); z+=4)
                        for (int x = Math.max(tx,w.x0); x < Math.min(tx+size,w.x0+WINDOW); x+=4) {
                            w.sampled++;
                            int dx = x-tx, dz = z-tz;
                            short metres = tile.heightmap[dz][dx];
                            if (metres >= 0 || tile.ecology.biomeId(dx,dz) != 0) continue;
                            w.marine++;
                            if (tile.ecology.terrainBiomeId(dx,dz) != ShoreClassifier.WARM) continue;
                            w.warm++;
                            int bedY = source.terrainBoundaryY(metres)-1;
                            int depth = GeologyModel.SEA_LEVEL-1-bedY;
                            if (depth < 10 || depth > 12) continue;
                            w.depth++;
                            var point = new ReefPoint(x,bedY,z,tile.ecology.sample(dx,dz).temperature(),
                                    tile.ecology.openWaterFraction(dx,dz));
                            w.groups.computeIfAbsent(new ChunkPos(x>>4,z>>4), k -> new Group()).add(point);
                        }
                }
            }
            for (var w : areas) windows.add(w.finish());
            return Map.of(); // Standard survey predictions stay separate from the reef candidates.
        }

        void select(Plan plan, Set<ChunkPos> unique, Map<String,Object> report) {
            if (windows.size() != plan.windows.size()) throw new IllegalStateException("Missing reef windows");
            for (int i = 0; i < windows.size(); i++) {
                var w = windows.get(i);
                if (!plan.windows.get(i).equals(List.of(w.x0,w.z0))
                        || w.selected.size() != (w.depth10to12 == 0 ? 0 : 1))
                    throw new IllegalStateException("Changed reef window");
                for (var p : w.selected) {
                    if (p.x < w.x0 || p.x >= w.x0+WINDOW || p.z < w.z0 || p.z >= w.z0+WINDOW
                            || (p.x & 3) != 0 || (p.z & 3) != 0)
                        throw new IllegalStateException("Reef point outside window");
                    unique.add(new ChunkPos(p.x>>4,p.z>>4));
                }
            }
            report.put("reefWindows",windows);
            report.put("reefSamples",samples);
        }

        void sample(ServerLevel level, List<ChunkPos> active, String stage) {
            for (var w : windows) for (var p : w.selected) {
                if (!active.contains(new ChunkPos(p.x>>4,p.z>>4))) continue;
                var chunk = level.getChunkSource().getChunkNow(p.x>>4,p.z>>4);
                if (chunk == null) throw new IllegalStateException("Missing reef chunk");
                int floor = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR,p.x,p.z);
                if (floor < level.getMinBuildHeight() || floor+4 >= level.getMaxBuildHeight())
                    throw new IllegalStateException("Invalid reef floor");
                var bed = new BlockPos(p.x,floor,p.z);
                var cells = new ArrayList<String>();
                int mask = 0, water = 0;
                for (int dy = 0; dy <= 4; dy++) {
                    var state = chunk.getBlockState(bed.above(dy));
                    cells.add(state.toString());
                    if (dy > 0 && state.getFluidState().is(FluidTags.WATER)) {
                        mask |= 1 << (dy-1);
                        if (water == dy-1) water++;
                    }
                }
                while (water >= 4 && water < 13 && floor+water+1 < level.getMaxBuildHeight()
                        && chunk.getFluidState(bed.above(water+1)).is(FluidTags.WATER)) water++;
                samples.add(new ReefSample(stage,p.x,p.z,floor,id(level.getBiome(bed.above())),mask,water,cells));
            }
        }
    }

    private static void validate(List<Integer> pair, boolean window) {
        if (pair.size() != 2 || pair.stream().anyMatch(v -> v < -29_990_000 || v > 29_990_000
                || window && (v & 3) != 0)) throw new IllegalArgumentException("Invalid survey coordinates " + pair);
    }

    private static String id(Holder<Biome> biome) {
        return biome.unwrapKey().orElseThrow().location().toString();
    }

    private static Map<String,List<Integer>> predict(TerrainDiffusionBiomeSource source, IndependentCaves caves,
                                                     int scale, int floor, int top, Plan plan) {
        Map<String,Candidate> best = new HashMap<>();
        Set<String> wanted = Set.copyOf(plan.want);
        var underground = new HashSet<String>();
        caves.possible().map(BiomeSurvey::id).filter(wanted::contains).forEach(underground::add);
        boolean surface = wanted.size() > underground.size();
        boolean darkOnly = underground.size()==1 && underground.contains("minecraft:deep_dark");
        long seed = LocalTerrainProvider.getSeed();
        int size = TerrainDiffusionConfig.tileSize();
        var ids = new IdentityHashMap<Holder<Biome>,String>();
        var hitsInColumn = new HashSet<String>();
        for (var window : plan.windows) {
            if (wanted.isEmpty()) break;
            int x0 = window.getFirst(), z0 = window.getLast();
            var counts = new HashMap<ChunkPos,Map<String,Integer>>();
            var verified = new HashSet<String>();
            // Populate a whole reference tile once. Otherwise 4096 small requests
            // per window would independently rebuild their surrounding habitat.
            for (int tz = Math.floorDiv(z0,size)*size; tz < z0+WINDOW; tz += size) {
                for (int tx = Math.floorDiv(x0,size)*size; tx < x0+WINDOW; tx += size) {
                    if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Survey cancelled");
                    var tile = LocalTerrainProvider.getInstance().fetchHeightmap(tz,tx,tz+size,tx+size);
                    for (int z = Math.max(z0,tz); z < Math.min(tz+size,z0+WINDOW); z+=4)
                        for (int x = Math.max(x0,tx); x < Math.min(tx+size,x0+WINDOW); x+=4) {
                            if (surface) {
                                String name = ids.computeIfAbsent(source.getNoiseBiome(x>>2,top,z>>2,null),BiomeSurvey::id);
                                if (wanted.contains(name) && !underground.contains(name))
                                    count(counts,x,z,name);
                            }
                            if (underground.isEmpty()) continue;
                            // Use exactly the biome source's column, boundary and cave selector.
                            // Fetching a terrain tile through getNoiseBiome at every Y would
                            // repeat the same lookup up to hundreds of times per column.
                            short metres = tile.heightmap[z-tz][x-tx];
                            int ground = source.terrainBoundaryY(metres) - 1;
                            int high = Math.min(top<<2,ground-GeologyModel.MIN_ROOF-1);
                            if (darkOnly) {
                                // CaveEcology requires depth > 27 m, capped by elevation, and
                                // negative normalized Y. Leave exact floor scaling and head to it.
                                if (metres<=27) continue;
                                high = Math.min(high,GeologyModel.SEA_LEVEL-1);
                            }
                            var climate = tile.ecology.sample(x-tx,z-tz);
                            hitsInColumn.clear();
                            for (int y=floor; y<=high; y+=4) {
                                var biome = caves.select(seed,x,y,z,scale,floor,ground,
                                        climate.temperature(),climate.moisture(),climate.slope(),metres);
                                if (biome==null) continue;
                                String name = ids.computeIfAbsent(biome,BiomeSurvey::id);
                                if (!underground.contains(name) || !hitsInColumn.add(name)) continue;
                                if (verified.add(name) && !name.equals(id(source.getNoiseBiome(x>>2,y>>2,z>>2,null))))
                                    throw new IllegalStateException("Cave survey disagrees with source for " + name);
                                count(counts,x,z,name);
                                if (hitsInColumn.size()==underground.size()) break;
                            }
                        }
                }
            }
            // Prefer a whole chunk of the requested habitat, breaking ties by the
            // surrounding 3x3 patch and then by coordinates, independent of hash order.
            counts.forEach((pos,labels) -> labels.forEach((key,hits) -> {
                int support = 0;
                for (int dz=-1;dz<=1;dz++) for (int dx=-1;dx<=1;dx++) {
                    var nearby = counts.get(new ChunkPos(pos.x+dx,pos.z+dz));
                    if (nearby != null) support += nearby.getOrDefault(key,0);
                }
                var choice = new Candidate(pos.x,pos.z,hits,support);
                var old = best.get(key);
                if (old == null || ORDER.compare(choice,old)>0) best.put(key,choice);
            }));
            System.out.println("[TD-SURVEY] window=" + window + " candidates=" + best.size());
        }
        var result = new TreeMap<String,List<Integer>>();
        best.forEach((k,v) -> result.put(k,List.of(v.cx,v.cz,v.hits)));
        return result;
    }

    private static void count(Map<ChunkPos,Map<String,Integer>> counts, int x, int z, String name) {
        counts.computeIfAbsent(new ChunkPos(x>>4,z>>4), k -> new HashMap<>()).merge(name,1,Integer::sum);
    }

    private static final Comparator<Candidate> ORDER = Comparator.comparingInt(Candidate::hits)
            .thenComparingInt(Candidate::support).thenComparingInt(Candidate::cz).thenComparingInt(Candidate::cx);

    private void select(Map<String,List<Integer>> predictions) {
        Set<ChunkPos> unique = new HashSet<>();
        for (var site : plan.sites) unique.add(new ChunkPos(site.getFirst()>>4,site.getLast()>>4));
        for (var key : predictions.keySet()) {
            var p = predictions.get(key);
            if (!plan.want.contains(key) || p.size()!=3 || p.get(2)<1 || p.get(2)>16
                    || plan.windows.stream().noneMatch(w -> p.get(0)>=w.get(0)>>4 && p.get(0)<=(w.get(0)+WINDOW-1)>>4
                    && p.get(1)>=w.get(1)>>4 && p.get(1)<=(w.get(1)+WINDOW-1)>>4))
                throw new IllegalArgumentException("Invalid survey prediction " + key);
            unique.add(new ChunkPos(p.get(0),p.get(1)));
        }
        if (reefs != null) reefs.select(plan,unique,report);
        if (unique.isEmpty()) throw new IllegalStateException("No survey targets");
        sites = unique.stream().sorted(Comparator.comparingInt((ChunkPos p) -> p.z>>5)
                .thenComparingInt(p -> p.x>>5).thenComparingInt(p -> p.z).thenComparingInt(p -> p.x)).toList();
        if (Boolean.getBoolean("td.surfaceReverse")) sites = sites.reversed();
        var positions = sites.stream().map(p -> List.of(p.x,p.z)).toList();
        if (previous!=null && !previous.equals(positions)) throw new IllegalStateException("Survey targets changed");
        if (reefs != null) HabitatAudit.watchReefOrigins(reefs.windows.stream()
                .flatMap(w -> w.selected.stream()).map(p -> new ChunkPos(p.x>>4,p.z>>4)).toList());
        report.put("predictedChunks",predictions);
        report.put("surveyChunks",positions);
        report.put("surveyMeasurements",measured);
        report.put("surveyTimings",timings);
    }

    boolean tick(ServerLevel level) throws Exception {
        if (sites == null) {
            if (!search.isDone()) return false;
            select(search.get());
        }
        if (active == null) {
            active = sites.subList(measured.size(),Math.min(sites.size(),measured.size()+BATCH));
            waited = ready = 0;
            peakHeap = 0;
            startBytes = allocatedBytes();
            startNanos = System.nanoTime();
            for (var pos : active) if (level.setChunkForced(pos.x,pos.z,true)) forced.add(pos);
            return false;
        }
        if (++waited > 2400) throw new IllegalStateException("Survey chunk tick timeout " + active);
        if (ready == 0) {
            var rt = Runtime.getRuntime();
            peakHeap = Math.max(peakHeap, rt.totalMemory() - rt.freeMemory());
        }
        for (var pos : active) {
            if (!level.getChunkSource().isPositionTicking(pos.toLong())
                    || !level.isPositionEntityTicking(new BlockPos(pos.getMiddleBlockX(),64,pos.getMiddleBlockZ()))) {
                if (ready > 0) throw new IllegalStateException("Survey chunk stopped ticking after initial sample " + pos);
                return false;
            }
        }
        if (ready == 0 && timings.size() * BATCH == measured.size()) {
            // Time to the first entity-ticking observation. Exclude the 100 validation ticks.
            long elapsed = System.nanoTime() - startNanos;
            long endBytes = allocatedBytes();
            timings.add(new BatchTiming(measured.size(), active.size(), elapsed,
                    startBytes < 0 || endBytes < startBytes ? -1 : endBytes - startBytes, peakHeap));
            HabitatAudit.sample(level, active, "initial");
            if (reefs != null) reefs.sample(level,active,"initial");
        }
        if (++ready <= TICKS) return false;
        HabitatAudit.sample(level, active, "tick100");
        if (reefs != null) reefs.sample(level,active,"tick100");
        for (var pos : active) measured.add(measure(level, pos, ready-1));
        release(level);
        active = null;
        System.out.println("[TD-SURVEY] measured=" + measured.size() + "/" + sites.size());
        if (measured.size()<sites.size()) return false;
        var missing = new TreeSet<>(plan.want);
        for (var row : measured) {
            missing.removeAll(row.quartBiomes.keySet());
            missing.removeAll(row.surfaceBiomes.keySet());
        }
        report.put("surveyMissing",List.copyOf(missing));
        report.put("terrainPerformance",LocalTerrainProvider.getInstance().performanceSnapshot());
        report.put("tickingTicks",measured.stream().mapToInt(Measurement::tickingTicks).min().orElseThrow());
        return true;
    }

    private static Measurement measure(ServerLevel level, ChunkPos pos, int ticks) {
        var chunk = level.getChunkSource().getChunkNow(pos.x,pos.z);
        if (chunk==null || !chunk.getPos().equals(pos)) throw new IllegalStateException("Missing full chunk " + pos);
        var quart = new TreeMap<String,Integer>();
        var surface = new TreeMap<String,Integer>();
        for (int z=pos.getMinBlockZ();z<=pos.getMaxBlockZ();z++)
            for (int x=pos.getMinBlockX();x<=pos.getMaxBlockX();x++) {
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
                if (y<level.getMinBuildHeight() || y>=level.getMaxBuildHeight())
                    throw new IllegalStateException("Invalid surface at " + x + "," + z);
                surface.merge(id(chunk.getNoiseBiome(x>>2,y>>2,z>>2)),1,Integer::sum);
                if ((x&3)==0 && (z&3)==0)
                    for (int h=level.getMinBuildHeight();h<level.getMaxBuildHeight();h+=4)
                        quart.merge(id(chunk.getNoiseBiome(x>>2,h>>2,z>>2)),1,Integer::sum);
            }
        return new Measurement(pos.x,pos.z,ticks,quart,surface);
    }

    private void release(ServerLevel level) {
        for (var pos : forced) level.setChunkForced(pos.x,pos.z,false);
        forced.clear();
    }

    void close(ServerLevel level) {
        search.cancel(true);
        release(level);
    }
}
