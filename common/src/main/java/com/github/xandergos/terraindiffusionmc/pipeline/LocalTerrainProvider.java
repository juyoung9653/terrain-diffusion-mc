package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyContourBanks;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.github.xandergos.terraindiffusionmc.hydrology.RiverCarver;
import com.github.xandergos.terraindiffusionmc.hydrology.RiverMap;
import com.github.xandergos.terraindiffusionmc.hydrology.RiverService;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;

import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Comparator;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Supplier;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Provides terrain heightmap and biome data from the local WorldPipeline.
 *
 * <p>When scale=1 the pipeline is sampled at native model resolution directly.
 * When scale>1 the pipeline is sampled at native resolution and the result is
 * bilinearly upsampled, giving 1 block = nativeResolution/scale.
 */
public final class LocalTerrainProvider {
    private static final Logger LOG = LoggerFactory.getLogger(LocalTerrainProvider.class);

    private static final float NATIVE_RESOLUTION = WorldPipelineModelConfig.nativeResolution();
    private static final int OROGENY_HALO = 64 + 96 + 32; // Carving, route search and dry shoulders.
    private RiverService orogenyRivers;
    private final ElevationDetail.NoiseTiles detailTiles = new ElevationDetail.NoiseTiles();

    // One center and at most one river margin per raster. The next tile's native read may overlap the previous finish.
    // Every continuation joins both jobs before publication or cancellation drains.
    private static final class PostProcessing {
        static final boolean PARALLEL_RIVERS = Boolean.parseBoolean(
                System.getProperty("td.river.concurrent", "true")) && Runtime.getRuntime().availableProcessors() >= 4;
        static final ThreadPoolExecutor DRAINAGE = new ThreadPoolExecutor(2, 2, 30,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(3),
                Thread.ofPlatform().daemon().name("terrain-diffusion-drainage-", 0).factory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
        static { DRAINAGE.allowCoreThreadTimeOut(true); }

        static final ThreadPoolExecutor WORKER = worker("terrain-diffusion-post");
        static final ThreadPoolExecutor MARGIN = worker("terrain-diffusion-margin");

        private static ThreadPoolExecutor worker(String name) {
            return new ThreadPoolExecutor(0, 1, 30,
                    java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(2),
                    Thread.ofPlatform().daemon().name(name).factory());
        }
    }

    public static final class HeightmapData {
        public final short[][] heightmap;
        public final short[][] biomeIds;
        public final short[][] terralithBiomeIds;
        public final EcologyData ecology;
        /** Exclusive fluid surface Y for a shaped wetland column; zero means no local water. */
        public final short[][] wetlandWaterLevels;
        public final OrogenyWaterTile orogenyWater;
        public final int width;
        public final int height;

        public HeightmapData(short[][] heightmap, short[][] biomeIds, int width, int height) {
            this(heightmap, biomeIds, null, width, height);
        }

        public HeightmapData(short[][] heightmap, short[][] biomeIds, short[][] terralithBiomeIds, int width, int height) {
            this(heightmap, biomeIds, terralithBiomeIds, null, width, height);
        }

        public HeightmapData(short[][] heightmap, short[][] biomeIds, short[][] terralithBiomeIds,
                             EcologyData ecology, int width, int height) {
            this(heightmap, biomeIds, terralithBiomeIds, ecology, null, width, height);
        }

        public HeightmapData(short[][] heightmap, short[][] biomeIds, short[][] terralithBiomeIds,
                             EcologyData ecology, short[][] wetlandWaterLevels, int width, int height) {
            this(heightmap, biomeIds, terralithBiomeIds, ecology, wetlandWaterLevels, width, height, null);
        }

        private HeightmapData(short[][] heightmap, short[][] biomeIds, short[][] terralithBiomeIds,
                             EcologyData ecology, short[][] wetlandWaterLevels, int width, int height,
                             OrogenyWaterTile orogenyWater) {
            this.heightmap = heightmap;
            this.biomeIds  = biomeIds;
            this.terralithBiomeIds = terralithBiomeIds;
            this.ecology = ecology;
            this.wetlandWaterLevels = wetlandWaterLevels;
            this.orogenyWater = orogenyWater;
            this.width     = width;
            this.height    = height;
        }

        /** Copy one exact column without retaining the rest of its terrain tile. */
        public HeightmapData column(int x, int z) {
            return cropData(this, z, x, 1, 1);
        }
    }

    private static record CacheKey(int i1, int j1, int i2, int j2, int scale) {}
    private static final class CacheEntry {
        final HeightmapData data;
        final AtomicLong lastAccessed;
        volatile boolean valid = true;

        CacheEntry(HeightmapData data, AtomicLong lastAccessed) {
            this.data = data;
            this.lastAccessed = lastAccessed;
        }
    }

    /**
     * The density function normally resolves the complete Orogeny tile for the channel
     * before sampling the ground. Reuse that same live tile for both decisions. A miss
     * follows the original lookup path, including its inference and admission order.
     */
    public static int recentDensityHeight(int x, int z, int profile) {
        if (!RECENT_TILE_CACHE_ENABLED || REQUEST_TELEMETRY_ENABLED) return Integer.MIN_VALUE;
        var settings = WorldOrogenyRiverState.settings();
        if (settings == null || settings.terrainProfile() != profile) return Integer.MIN_VALUE;
        RecentTile recent = RECENT_TILE.get();
        if (recent == null) return Integer.MIN_VALUE;
        int side = TerrainDiffusionConfig.tileSize();
        CacheKey key = recent.key;
        if (key.i1 != (z & -side) || key.j1 != (x & -side)
                || key.i2 - key.i1 != side || key.j2 - key.j1 != side) return Integer.MIN_VALUE;
        LocalTerrainProvider provider = INSTANCE, bound = BOUND_PROVIDER.get();
        if (provider == null || (bound != null && bound != provider) || PREVIEW.get() != null
                || !recent.provider.refersTo(provider) || settings.seed() != provider.seed
                || settings.scale() != key.scale || WorldScaleManager.getCurrentScale() != key.scale
                || provider.cacheGeneration != recent.generation || !legacySampling()) return Integer.MIN_VALUE;
        provider.scope.requireOpen();
        CacheEntry entry = recent.entry.get();
        if (entry == null || !entry.valid) return Integer.MIN_VALUE;
        if ((++recent.hits & 63) == 0) entry.lastAccessed.set(provider.CACHE_CLOCK.incrementAndGet());
        // Y scans may test one column hundreds of times. Keep only its final boundary.
        // Replacing the worker's weak tile reference also drops the scalar sample.
        if (recent.densityProfile == profile && recent.densityX == x && recent.densityZ == z)
            return recent.densityTop;

        HeightmapData data = entry.data;
        if (data.width != side || data.height != side || data.heightmap == null) return Integer.MIN_VALUE;
        OrogenyWaterTile river = data.orogenyWater;
        if (river != null && !river.contains(x, z)) return Integer.MIN_VALUE;
        int bed = river == null ? OrogenyWaterTile.NONE : river.surfaceY[z - river.minZ][x - river.minX];
        int boundary = bed != OrogenyWaterTile.NONE ? bed + 1 : HeightConverter.convertToMinecraftHeight(
                data.heightmap[z - key.i1][x - key.j1], key.scale, profile);
        provider.hits.increment();
        recent.densityX = x;
        recent.densityZ = z;
        recent.densityProfile = profile;
        recent.densityTop = boundary;
        return boundary;
    }

    // One weak entry per worker: idle threads retain neither old worlds nor evicted tiles.
    private static final ThreadLocal<RecentTile> RECENT_TILE = new ThreadLocal<>();
    private static final ThreadLocal<RecentTile> RECENT_GROUND_TILE = new ThreadLocal<>();
    private static final boolean RECENT_TILE_CACHE_ENABLED =
            Boolean.parseBoolean(System.getProperty("td.inference.recentTileCache", "true"));
    private static final class RecentTile {
        final WeakReference<LocalTerrainProvider> provider;
        final WeakReference<CacheEntry> entry;
        final CacheKey key;
        final long generation;
        int hits;
        int densityX, densityZ, densityProfile = Integer.MIN_VALUE, densityTop;

        RecentTile(LocalTerrainProvider provider, CacheEntry entry, CacheKey key, long generation) {
            this.provider = new WeakReference<>(provider);
            this.entry = new WeakReference<>(entry);
            this.key = key;
            this.generation = generation;
        }
    }

    private static final int MAX_CACHE_SIZE = 64;
    private static volatile int activeCacheSize = MAX_CACHE_SIZE;
    private static final int MAX_CACHE_SIZE_HEADROOM = 8;
    private static final boolean REQUEST_TELEMETRY_ENABLED =
            Boolean.getBoolean("td.inference.requestTelemetry");
    private static final int REQUEST_TELEMETRY_HISTORY_MAX = 4096;
    private static final int REQUEST_TELEMETRY_EXAMPLES_MAX = 16;
    private static final boolean COLD_ECOLOGY_CACHE_ENABLED =
            Boolean.parseBoolean(System.getProperty("td.inference.coldEcologyCache", "true"));
    private static final int COLD_ECOLOGY_HOT_TILES = Math.max(0,
            Integer.getInteger("td.inference.coldEcologyHotTiles", 16));
    private final Map<CacheKey, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private final AtomicLong CACHE_CLOCK = new AtomicLong();
    private final Map<CacheKey, FutureTask<HeightmapData>> PENDING = new LinkedHashMap<>();
    // Ground-only entries have no biome/ecology payload and never enter CACHE.
    private final Map<CacheKey, CacheEntry> GROUND_CACHE = new ConcurrentHashMap<>();
    private final Map<CacheKey, FutureTask<HeightmapData>> GROUND_PENDING = new LinkedHashMap<>();
    private final Object cacheLock = new Object();
    private final EcologyDataCache coldEcologyCache = new EcologyDataCache(COLD_ECOLOGY_HOT_TILES);

    private final Map<PartialKey, HeightmapData> partialCache = new LinkedHashMap<>(16, .75f, true);
    private final Map<PartialKey, FutureTask<HeightmapData>> partialPending = new LinkedHashMap<>();
    private record PartialKey(CacheKey bounds, boolean biomes, int referenceTileSize) { }
    // Native postprocessing is request-shape dependent. Preserve the original full-tile
    // bounds while sharing a small, byte-bounded set of reference planes across sparse reads.
    private final Map<CacheKey, float[][]> referenceCache = new LinkedHashMap<>(8, .75f, true);
    private static final long MAX_REFERENCE_BYTES = 32L * 1024 * 1024;
    private static final int MAX_REFERENCE_ENTRIES = 8;
    private long referenceBytes;
    private final DirectionalTileFocus focus = new DirectionalTileFocus();
    private CacheKey offeredFocus, warmedReference;
    private long prefetchOffered, prefetchUsed;
    private final AtomicLong referenceHits = new AtomicLong(), referenceMisses = new AtomicLong(), referenceEvictions = new AtomicLong();
    private volatile long cacheGeneration;
    private final LongAdder hits = new LongAdder();
    private final AtomicLong misses = new AtomicLong(), joined = new AtomicLong(), evictions = new AtomicLong();
    private final AtomicLong computedWindows = new AtomicLong(), executionNanos = new AtomicLong();
    private final RequestTelemetryLedger requestTelemetry = REQUEST_TELEMETRY_ENABLED
            ? new RequestTelemetryLedger() : null;
    private static final ThreadLocal<InferenceExecutor.Priority> REQUEST_PRIORITY =
            ThreadLocal.withInitial(() -> InferenceExecutor.Priority.FOREGROUND);
    private static final ThreadLocal<RequestOrigin> REQUEST_ORIGIN = new ThreadLocal<>();
    public static final int SAMPLE_TILE_SIZE = 16;
    public static int sampleTileSize() { return legacySampling() ? TerrainDiffusionConfig.tileSize() : Math.min(SAMPLE_TILE_SIZE, TerrainDiffusionConfig.tileSize()); }

    public enum RequestOrigin { UNSCOPED, STREAMS_DEMAND, STREAMS_PREFETCH, STRUCTURE }
    public record WorkTotals(long count, long computedWindows, long executionNanos) { }
    public record OriginTotals(RequestOrigin origin, WorkTotals full, WorkTotals ground) { }
    /** Completion categories overlap; upgrades are reported separately. */
    public record RequestTelemetry(int schemaVersion, boolean enabled, WorkTotals fullCompleted, WorkTotals groundCompleted,
                                   WorkTotals groundToFullUpgrade, WorkTotals bothCompletedOverlap,
                                   long queuedGroundReusedFull, WorkTotals sameKindRepeat, java.util.List<OriginTotals> origins,
                                   int historyTrackedKeys, long historyDrops, boolean historyComplete,
                                   java.util.List<String> repeatExamples, java.util.List<String> overlapExamples) { }
    /** Elapsed stage times, not CPU usage. Center and ring may overlap each other and model reads. */
    public record StageTimes(long terrainInputNanos, long terrainPostNanos, long centerPostNanos,
                             long ringPostNanos, long centerWaitNanos, long riverInputNanos,
                             long riverMapNanos, long riverPlanNanos, long riverCarveNanos,
                             long ecologyPackNanos, long riverRegions, long ringTiles, long drainageWaitNanos) { }

    private final LongAdder terrainInputNanos = new LongAdder(), centerPostNanos = new LongAdder(),
            ringPostNanos = new LongAdder(), centerWaitNanos = new LongAdder(),
            riverInputNanos = new LongAdder(), riverMapNanos = new LongAdder(),
            riverPlanNanos = new LongAdder(), riverCarveNanos = new LongAdder(),
            ecologyPackNanos = new LongAdder(), riverRegions = new LongAdder(), ringTiles = new LongAdder(),
            drainageWaitNanos = new LongAdder();

    private StageTimes stageTimes() {
        long center = centerPostNanos.sum(), ring = ringPostNanos.sum();
        return new StageTimes(terrainInputNanos.sum(), center + ring, center, ring, centerWaitNanos.sum(),
                riverInputNanos.sum(), riverMapNanos.sum(), riverPlanNanos.sum(), riverCarveNanos.sum(),
                ecologyPackNanos.sum(), riverRegions.sum(), ringTiles.sum(), drainageWaitNanos.sum());
    }

    public record PerformanceSnapshot(long hits, long misses, long pendingJoins, long evictions,
                                      long computedWindows, long executionNanos, int fullTiles, int partialTiles,
                                      long referenceHits, long referenceMisses, long referenceEvictions, long referenceBytes, int referenceTiles,
                                      InferenceExecutor.Snapshot inference, int groundTiles,
                                      RequestTelemetry requestTelemetry,
                                      Map<String, Map<String, Long>> windowTelemetry, StageTimes stageTimes) { }

    /** Hit totals are exact after callers drain; a live LongAdder snapshot may lag concurrent hits. */
    public PerformanceSnapshot performanceSnapshot() {
        Map<String, Map<String, Long>> windowTelemetry = requestTelemetry == null ? Map.of() : pipeline.windowTelemetry();
        synchronized (cacheLock) {
            return new PerformanceSnapshot(hits.sum(), misses.get(), joined.get(), evictions.get(),
                    computedWindows.get(), executionNanos.get(), CACHE.size(), partialCache.size(),
                    referenceHits.get(), referenceMisses.get(), referenceEvictions.get(), referenceBytes, referenceCache.size(), INFERENCE_EXECUTOR.snapshot(), GROUND_CACHE.size(),
                    requestTelemetry == null ? disabledRequestTelemetry() : requestTelemetry.snapshot(), windowTelemetry, stageTimes());
        }
    }

    /** Reset while callers are idle when an exact measurement boundary is required. */
    public void resetPerformanceMetrics() {
        hits.reset(); misses.set(0); joined.set(0); evictions.set(0); computedWindows.set(0); executionNanos.set(0);
        referenceHits.set(0); referenceMisses.set(0); referenceEvictions.set(0);
        if (requestTelemetry != null) synchronized (cacheLock) { requestTelemetry.resetCounters(); }
        terrainInputNanos.reset(); centerPostNanos.reset(); ringPostNanos.reset(); centerWaitNanos.reset();
        riverInputNanos.reset(); riverMapNanos.reset(); riverPlanNanos.reset(); riverCarveNanos.reset();
        ecologyPackNanos.reset(); riverRegions.reset(); ringTiles.reset(); drainageWaitNanos.reset();
        INFERENCE_EXECUTOR.resetMetrics();
    }

    private static RequestTelemetry disabledRequestTelemetry() {
        WorkTotals none = new WorkTotals(0, 0, 0);
        return new RequestTelemetry(2, false, none, none, none, none, 0, none,
                java.util.List.of(), 0, 0, true, java.util.List.of(), java.util.List.of());
    }

    private InferenceExecutor.Priority requestPriority() {
        return previewOwner == null ? REQUEST_PRIORITY.get() : InferenceExecutor.Priority.BACKGROUND;
    }

    public static boolean legacySampling() { return Boolean.parseBoolean(System.getProperty("td.inference.legacySampling", "true")); }

    public <T> T withPriority(InferenceExecutor.Priority priority, Callable<T> action) throws Exception {
        InferenceExecutor.Priority previous = REQUEST_PRIORITY.get();
        REQUEST_PRIORITY.set(priority);
        try { return action.call(); } finally { REQUEST_PRIORITY.set(previous); }
    }

    /** Tags task admission only; cached density reads retain their normal fast path. */
    public <T> T withRequestOrigin(RequestOrigin origin, Callable<T> action) throws Exception {
        if (!REQUEST_TELEMETRY_ENABLED) return action.call();
        RequestOrigin previous = REQUEST_ORIGIN.get();
        REQUEST_ORIGIN.set(origin);
        try { return action.call(); }
        finally {
            if (previous == null) REQUEST_ORIGIN.remove();
            else REQUEST_ORIGIN.set(previous);
        }
    }

    private static RequestOrigin requestOrigin() {
        RequestOrigin origin = REQUEST_ORIGIN.get();
        return origin == null ? RequestOrigin.UNSCOPED : origin;
    }

    private enum WorkKind { FULL, GROUND }
    private static final class RequestAdmission {
        final CacheKey key; final long generation, telemetryEpoch; final WorkKind kind; final RequestOrigin origin;
        final boolean groundToFullUpgrade, sameKindRepeat;
        OverlapPair overlap;
        boolean published;
        long publishedWindows, publishedNanos;
        RequestAdmission(CacheKey key, long generation, long telemetryEpoch, WorkKind kind, RequestOrigin origin,
                         boolean groundToFullUpgrade, boolean sameKindRepeat) {
            this.key = key; this.generation = generation; this.telemetryEpoch = telemetryEpoch; this.kind = kind;
            this.origin = origin; this.groundToFullUpgrade = groundToFullUpgrade;
            this.sameKindRepeat = sameKindRepeat;
        }
    }
    private static final class OverlapPair {
        final RequestAdmission ground, full; final long telemetryEpoch;
        boolean groundPublished, fullPublished, disarmed, counted;
        long groundWindows, groundNanos, fullWindows, fullNanos;
        OverlapPair(RequestAdmission ground, RequestAdmission full, long telemetryEpoch) {
            this.ground = ground; this.full = full; this.telemetryEpoch = telemetryEpoch;
        }
    }

    /** Bounded, cache-lock-confined task history. It never runs on per-density cached reads. */
    private final class RequestTelemetryLedger {
        private final LinkedHashMap<CacheKey, History> history = new LinkedHashMap<>(16, .75f, true);
        private final java.util.EnumMap<RequestOrigin, MutableTotals> fullByOrigin = new java.util.EnumMap<>(RequestOrigin.class);
        private final java.util.EnumMap<RequestOrigin, MutableTotals> groundByOrigin = new java.util.EnumMap<>(RequestOrigin.class);
        private final MutableTotals fullCompleted = new MutableTotals(), groundCompleted = new MutableTotals();
        private final MutableTotals groundToFullUpgrade = new MutableTotals(), bothCompletedOverlap = new MutableTotals();
        private final MutableTotals sameKindRepeat = new MutableTotals();
        private final java.util.LinkedHashSet<String> repeatExamples = new java.util.LinkedHashSet<>();
        private final java.util.LinkedHashSet<String> overlapExamples = new java.util.LinkedHashSet<>();
        private long queuedGroundReusedFull, historyDrops, counterEpoch;

        RequestAdmission admit(CacheKey key, long generation, WorkKind kind, boolean groundToFull, boolean overlap) {
            History prior = history.get(key);
            boolean same = prior != null && prior.generation == generation && prior.completed(kind);
            History current = history(key, generation);
            RequestAdmission admission = new RequestAdmission(key, generation, counterEpoch, kind, requestOrigin(),
                    groundToFull, same);
            if (kind == WorkKind.GROUND) current.activeGround = admission;
            else if (overlap && current.activeGround != null && current.activeGround.telemetryEpoch == counterEpoch) {
                OverlapPair pair = new OverlapPair(current.activeGround, admission, counterEpoch);
                if (current.activeGround.published) {
                    pair.groundPublished = true;
                    pair.groundWindows = current.activeGround.publishedWindows;
                    pair.groundNanos = current.activeGround.publishedNanos;
                }
                current.activeGround.overlap = pair; admission.overlap = pair; current.activeGround = null;
            } else if (overlap) current.activeGround = null;
            return admission;
        }

        void queuedGroundReusedFull(RequestAdmission admission) {
            if (admission.telemetryEpoch == counterEpoch) queuedGroundReusedFull++;
        }

        void completed(RequestAdmission admission, long windows, long nanos) {
            History current = history(admission.key, admission.generation);
            current.complete(admission.kind);
            admission.published = true; admission.publishedWindows = windows; admission.publishedNanos = nanos;
            if (admission.telemetryEpoch != counterEpoch) return;
            MutableTotals total = admission.kind == WorkKind.FULL ? fullCompleted : groundCompleted;
            total.add(windows, nanos);
            (admission.kind == WorkKind.FULL ? fullByOrigin : groundByOrigin)
                    .computeIfAbsent(admission.origin, ignored -> new MutableTotals()).add(windows, nanos);
            if (admission.groundToFullUpgrade) groundToFullUpgrade.add(windows, nanos);
            if (admission.sameKindRepeat) { sameKindRepeat.add(windows, nanos); example(repeatExamples, admission); }
            OverlapPair pair = admission.overlap;
            if (pair != null && !pair.disarmed && pair.telemetryEpoch == counterEpoch) {
                if (admission == pair.full) {
                    pair.fullPublished = true; pair.fullWindows = windows; pair.fullNanos = nanos;
                } else {
                    pair.groundPublished = true; pair.groundWindows = windows; pair.groundNanos = nanos;
                }
                if (!pair.counted && pair.fullPublished && pair.groundPublished) {
                    pair.counted = true;
                    bothCompletedOverlap.add(pair.fullWindows + pair.groundWindows, pair.fullNanos + pair.groundNanos);
                    example(overlapExamples, admission);
                }
            }
        }

        void abandon(RequestAdmission admission) {
            History current = history.get(admission.key);
            if (current != null && current.generation == admission.generation && current.activeGround == admission)
                current.activeGround = null;
            if (admission.overlap != null) admission.overlap.disarmed = true;
        }

        void clearGeneration() { history.clear(); }
        void resetCounters() {
            fullCompleted.clear(); groundCompleted.clear(); groundToFullUpgrade.clear(); bothCompletedOverlap.clear();
            sameKindRepeat.clear(); queuedGroundReusedFull = 0;
            fullByOrigin.clear(); groundByOrigin.clear();
            repeatExamples.clear(); overlapExamples.clear();
            counterEpoch++;
        }
        RequestTelemetry snapshot() {
            java.util.ArrayList<OriginTotals> origins = new java.util.ArrayList<>();
            for (RequestOrigin origin : RequestOrigin.values()) origins.add(new OriginTotals(origin,
                    totals(fullByOrigin.get(origin)), totals(groundByOrigin.get(origin))));
            return new RequestTelemetry(2, true, totals(fullCompleted), totals(groundCompleted), totals(groundToFullUpgrade),
                    totals(bothCompletedOverlap), queuedGroundReusedFull, totals(sameKindRepeat),
                    java.util.List.copyOf(origins), history.size(), historyDrops, historyDrops == 0,
                    java.util.List.copyOf(repeatExamples), java.util.List.copyOf(overlapExamples));
        }
        private History history(CacheKey key, long generation) {
            History value = history.get(key);
            if (value != null && value.generation == generation) return value;
            if (value != null) history.remove(key);
            if (history.size() >= REQUEST_TELEMETRY_HISTORY_MAX) { history.remove(history.keySet().iterator().next()); historyDrops++; }
            value = new History(generation); history.put(key, value); return value;
        }
        private void example(java.util.LinkedHashSet<String> examples, RequestAdmission admission) {
            if (examples.size() < REQUEST_TELEMETRY_EXAMPLES_MAX) examples.add(admission.kind + "@" + admission.key);
        }
        private WorkTotals totals(MutableTotals totals) { return totals == null ? new WorkTotals(0, 0, 0) : totals.snapshot(); }
    }
    private static final class History {
        final long generation; boolean fullCompleted, groundCompleted;
        RequestAdmission activeGround;
        History(long generation) { this.generation = generation; }
        boolean completed(WorkKind kind) { return kind == WorkKind.FULL ? fullCompleted : groundCompleted; }
        void complete(WorkKind kind) { if (kind == WorkKind.FULL) fullCompleted = true; else groundCompleted = true; }
    }
    private static final class MutableTotals {
        long count, windows, nanos;
        void add(long windows, long nanos) { count++; this.windows += windows; this.nanos += nanos; }
        void clear() { count = windows = nanos = 0; }
        WorkTotals snapshot() { return new WorkTotals(count, windows, nanos); }
    }

    /** Larger native river plates revisit a bounded working set across sampler threads. */
    public static void setLargeRiverPlanningCache(boolean enabled) {
        activeCacheSize = enabled ? 512 : MAX_CACHE_SIZE;
        LOG.info("Terrain heightmap cache target: {} tiles", activeCacheSize);
        LocalTerrainProvider current = INSTANCE;
        if (current != null) current.evictLruTo(activeCacheSize);
    }

    private static boolean useColdEcologyCache() {
        return COLD_ECOLOGY_CACHE_ENABLED && activeCacheSize > MAX_CACHE_SIZE;
    }

    private void prepareEcology(HeightmapData data) {
        if (useColdEcologyCache() && data.ecology != null) data.ecology.prepareCold();
    }

    private void retainEcology(HeightmapData data) {
        if (useColdEcologyCache() && data.ecology != null && data.ecology.packed() != null)
            coldEcologyCache.retainPrepared(data.ecology);
    }
    /** Single thread for pipeline.get() so MemoryTileStore is not accessed concurrently. */
    private static final InferenceExecutor INFERENCE_EXECUTOR =
            new InferenceExecutor("terrain-diffusion-inference");
    private static final Object INIT_LOCK = new Object();
    private static InferenceExecutor.Scope gameplayScope = INFERENCE_EXECUTOR.openScope();
    private static volatile LocalTerrainProvider INSTANCE;
    private final InferenceExecutor.Scope scope;
    private volatile long seed;
    private final WorldPipeline pipeline;
    private volatile boolean fastGroundSampling;
    private volatile int naturalTerrainProfile;
    private PreviewSession previewOwner;
    private static final ThreadLocal<PreviewSession> PREVIEW = new ThreadLocal<>();
    private static final ThreadLocal<LocalTerrainProvider> BOUND_PROVIDER = new ThreadLocal<>();
    private static final ThreadLocal<GroundCursor> GROUND_CURSOR = new ThreadLocal<>();

    private LocalTerrainProvider(long seed, PipelineModels models, InferenceExecutor.Scope scope, int naturalTerrainProfile) {
        this.seed = seed;
        this.scope = scope;
        this.pipeline = new WorldPipeline(seed, models);
        this.fastGroundSampling = WorldScaleManager.isFastGroundSampling();
        this.naturalTerrainProfile = naturalTerrainProfile;
    }

    /** Every real server receives an isolated provider/cache lifetime, including same-seed reopen. */
    public static void beginGameplay() {
        InferenceExecutor.Scope old;
        LocalTerrainProvider previous;
        synchronized (INIT_LOCK) {
            old = gameplayScope;
            previous = INSTANCE;
            old.close();
            gameplayScope = INFERENCE_EXECUTOR.openScope();
            INSTANCE = null;
        }
        old.awaitDrained();
        if (previous != null) previous.pipeline.close();
    }

    /** Saving may still need terrain; call only after the server has saved/stopped. */
    public static void shutdownGameplay() {
        InferenceExecutor.Scope old;
        LocalTerrainProvider stoppedProvider;
        synchronized (INIT_LOCK) {
            stoppedProvider = INSTANCE;
            old = gameplayScope;
            old.close();
            INSTANCE = null;
        }
        LOG.info("Draining gameplay terrain inference: {}", INFERENCE_EXECUTOR.snapshot());
        old.awaitDrained();
        LOG.info("Gameplay terrain inference drained: {}", INFERENCE_EXECUTOR.snapshot());
        if (stoppedProvider != null) LOG.info("Terrain request metrics: {}", stoppedProvider.performanceSnapshot());
        if (stoppedProvider != null) {
            if (stoppedProvider.prefetchOffered > 0) LOG.info("Directional prefetch admitted {}, reused {}",
                    stoppedProvider.prefetchOffered, stoppedProvider.prefetchUsed);
            stoppedProvider.pipeline.close();
        }
    }

    /** Client teardown, before the JVM starts ONNX Runtime's independent environment shutdown hook. */
    public static void shutdownAll() {
        LOG.info("Draining all terrain inference: {}", INFERENCE_EXECUTOR.snapshot());
        INFERENCE_EXECUTOR.shutdownAndDrain();
        synchronized (INIT_LOCK) {
            if (INSTANCE != null) INSTANCE.pipeline.close();
            INSTANCE = null;
        }
        PipelineModels.stopLoadingAndAwait();
        LOG.info("All terrain inference drained: {}", INFERENCE_EXECUTOR.snapshot());
    }

    public static InferenceExecutor.Snapshot inferenceSnapshot() { return INFERENCE_EXECUTOR.snapshot(); }

    /** Mutations of a pipeline's seed and tile store share the native inference lane. */
    public static void init(long seed) {
        LocalTerrainProvider provider = getInstance();
        try {
            provider.scope.submit(() -> {
                provider.pipeline.setSeed(seed);
                provider.pipeline.enableDecoderDiskCache();
                // The region service owns drainage data for exactly one seed and scale.
                if (provider.seed != seed) provider.orogenyRivers = null;
                provider.seed = seed;
                provider.fastGroundSampling = WorldScaleManager.isFastGroundSampling();
                provider.naturalTerrainProfile = WorldScaleManager.naturalTerrainProfile();
                provider.clearLocalCache();
                return null;
            }).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted initializing terrain seed", interrupted);
        } catch (java.util.concurrent.ExecutionException failed) {
            throw new IllegalStateException("Could not initialize terrain seed", failed.getCause());
        }
    }

    public static LocalTerrainProvider peekInstance() {
        if (PREVIEW.get() != null) return null;
        LocalTerrainProvider bound = BOUND_PROVIDER.get();
        return bound != null ? bound : INSTANCE;
    }

    public boolean isFastGroundSampling() {
        return fastGroundSampling;
    }

    /** Monotonic identity of the currently valid terrain-cache contents. */
    public long terrainGeneration() {
        scope.requireOpen();
        return cacheGeneration;
    }

    public static LocalTerrainProvider getInstance() {
        PreviewSession preview = PREVIEW.get();
        if (preview != null) return preview.provider();
        LocalTerrainProvider bound = BOUND_PROVIDER.get();
        if (bound != null) { bound.scope.requireOpen(); return bound; }
        LocalTerrainProvider current = INSTANCE;
        if (current != null) { current.scope.requireOpen(); return current; }
        synchronized (INIT_LOCK) {
            gameplayScope.requireOpen();
            if (INSTANCE == null) {
                PipelineModels.awaitLoad();
                PipelineModels models = PipelineModels.getInstance();
                if (models == null) throw new IllegalStateException("PipelineModels failed to load");
                INSTANCE = new LocalTerrainProvider(0L, models, gameplayScope, WorldScaleManager.naturalTerrainProfile());
            }
            return INSTANCE;
        }
    }

    /** Bind a long-lived external producer to the world in which it was created. */
    public <T> T withBinding(Callable<T> action) throws Exception {
        scope.requireOpen();
        LocalTerrainProvider previous = BOUND_PROVIDER.get();
        BOUND_PROVIDER.set(this);
        try { return action.call(); }
        finally {
            if (previous == null) BOUND_PROVIDER.remove();
            else BOUND_PROVIDER.set(previous);
        }
    }

    /** A native sampler may scan hundreds of Y values in one exact ground column. */
    public <T> T withSamplingBinding(Callable<T> action) throws Exception {
        return withBinding(() -> {
            GroundCursor previous = GROUND_CURSOR.get();
            GROUND_CURSOR.set(new GroundCursor(this));
            try { return action.call(); }
            finally {
                if (previous == null) GROUND_CURSOR.remove();
                else GROUND_CURSOR.set(previous);
            }
        });
    }

    /** Exact pipeline meters, or MIN_VALUE when no complete-tile sampler scope applies. */
    public static int scopedGroundHeight(int x, int z) {
        GroundCursor cursor = GROUND_CURSOR.get();
        if (cursor == null || PREVIEW.get() != null || BOUND_PROVIDER.get() != cursor.provider
                || !legacySampling()) return Integer.MIN_VALUE;
        return cursor.height(x, z);
    }

    private static final class GroundCursor {
        final LocalTerrainProvider provider;
        WeakReference<CacheEntry> entry = new WeakReference<>(null);
        long generation;
        int startX, startZ, tileSize, scale;

        GroundCursor(LocalTerrainProvider provider) { this.provider = provider; }

        int height(int x, int z) {
            provider.scope.requireOpen();
            int currentScale = WorldScaleManager.getCurrentScale();
            int currentTileSize = TerrainDiffusionConfig.tileSize();
            long currentGeneration = provider.cacheGeneration;
            CacheEntry ready = entry.get();
            if (ready != null && ready.valid && generation == currentGeneration
                    && scale == currentScale && tileSize == currentTileSize
                    && x >= startX && x < startX + tileSize && z >= startZ && z < startZ + tileSize) {
                return ready.data.heightmap[z - startZ][x - startX];
            }
            int sx = Math.floorDiv(x, currentTileSize) * currentTileSize;
            int sz = Math.floorDiv(z, currentTileSize) * currentTileSize;
            HeightmapData data = provider.fetchGroundHeightmap(sz, sx, sz + currentTileSize, sx + currentTileSize);
            CacheEntry fetched = provider.CACHE.get(new CacheKey(sz, sx, sz + currentTileSize,
                    sx + currentTileSize, currentScale));
            if (fetched == null) fetched = provider.GROUND_CACHE.get(new CacheKey(sz, sx, sz + currentTileSize,
                    sx + currentTileSize, currentScale));
            // Never attach a pre-clear result to a post-clear generation, nor retain evicted tiles.
            if (fetched != null && fetched.valid && fetched.data == data
                    && provider.cacheGeneration == currentGeneration) {
                entry = new WeakReference<>(fetched);
                generation = currentGeneration;
                scale = currentScale;
                tileSize = currentTileSize;
                startX = sx;
                startZ = sz;
            } else {
                entry.clear();
            }
            return data.heightmap[z - sz][x - sx];
        }
    }

    public static void clearCache() {
        LocalTerrainProvider provider = INSTANCE;
        if (provider != null) provider.clearLocalCache();
    }

    private void clearLocalCache() {
        synchronized (cacheLock) {
            CACHE.values().forEach(entry -> entry.valid = false);
            cacheGeneration++;
            if (requestTelemetry != null) requestTelemetry.clearGeneration();
            CACHE.clear();
            GROUND_CACHE.values().forEach(entry -> entry.valid = false);
            GROUND_CACHE.clear();
            partialCache.clear();
            coldEcologyCache.clear();
            detailTiles.clear();
            referenceCache.clear();
            focus.reset();
            offeredFocus = warmedReference = null;
            referenceBytes = 0;
            partialPending.values().forEach(task -> task.cancel(false));
            partialPending.clear();
            PENDING.values().forEach(task -> task.cancel(false));
            PENDING.clear();
            GROUND_PENDING.values().forEach(task -> task.cancel(false));
            GROUND_PENDING.clear();
        }
    }

    // =========================================================================
    // Explorer API — all pipeline calls routed through INFERENCE_EXECUTOR
    // =========================================================================

    /** Returns the current world seed used by the pipeline. */
    public static long getSeed() {
        PreviewSession preview = PREVIEW.get();
        if (preview != null) return preview.seed;
        LocalTerrainProvider bound = BOUND_PROVIDER.get();
        LocalTerrainProvider provider = bound != null ? bound : INSTANCE;
        return provider == null ? 0L : provider.seed;
    }

    /** Thread-scoped preview scale; never changes the loaded world's saved/runtime scale. */
    public static Integer previewScale() {
        PreviewSession preview = PREVIEW.get();
        return preview == null ? null : preview.scale;
    }

    public static PreviewSession createPreviewSession(long seed, int scale) {
        return createPreviewSession(seed, scale, WorldScaleManager.naturalTerrainProfile());
    }

    public static PreviewSession createPreviewSession(long seed, int scale, int naturalTerrainProfile) {
        if (naturalTerrainProfile < 0 || naturalTerrainProfile > 2)
            throw new IllegalArgumentException("Unknown natural terrain profile " + naturalTerrainProfile);
        return new PreviewSession(seed, WorldScaleManager.clampScale(scale), naturalTerrainProfile);
    }

    /**
     * Independent seeded pipeline and bounded tile cache. Shared ONNX models still execute on
     * the single inference thread. Closing invalidates queued work without interrupting ONNX.
     */
    public static final class PreviewSession implements AutoCloseable {
        private final long seed;
        private final int scale;
        private final InferenceExecutor.Scope scope = INFERENCE_EXECUTOR.openScope();
        private final Map<CacheKey, HeightmapData> cache = new LinkedHashMap<>(16, .75f, true);
        private final Map<CacheKey, FutureTask<HeightmapData>> pending = new LinkedHashMap<>();
        private LocalTerrainProvider provider;
        private boolean closed;

        private final int naturalTerrainProfile;

        private PreviewSession(long seed, int scale, int naturalTerrainProfile) {
            this.seed = seed;
            this.scale = scale;
            this.naturalTerrainProfile = naturalTerrainProfile;
        }
        public int naturalTerrainProfile() { return naturalTerrainProfile; }
        public long seed() { return seed; }
        public int scale() { return scale; }

        public void run(Runnable action) {
            synchronized (this) { requireOpen(); }
            PreviewSession previous = PREVIEW.get();
            PREVIEW.set(this);
            try { action.run(); }
            finally {
                if (previous == null) PREVIEW.remove();
                else PREVIEW.set(previous);
            }
        }

        private LocalTerrainProvider provider() {
            synchronized (this) {
                requireOpen();
                if (provider != null) return provider;
            }
            PipelineModels.awaitLoad();
            PipelineModels models = PipelineModels.getInstance();
            if (models == null) throw new IllegalStateException("PipelineModels failed to load");
            synchronized (this) {
                requireOpen();
                if (provider == null) {
                    provider = new LocalTerrainProvider(seed, models, scope, naturalTerrainProfile);
                    provider.previewOwner = this;
                    provider.fastGroundSampling = true;
                }
                return provider;
            }
        }

        private void requireOpen() {
            if (closed) throw new CancellationException("Terrain preview session closed");
            scope.requireOpen();
        }

        private HeightmapData fetch(CacheKey key) {
            FutureTask<HeightmapData> future;
            synchronized (this) {
                requireOpen();
                HeightmapData ready = cache.get(key);
                if (ready != null) { provider.hits.increment(); return ready; }
                future = pending.get(key);
                if (future == null) {
                    LocalTerrainProvider local = provider;
                    local.misses.incrementAndGet();
                    future = scope.submit(InferenceExecutor.Priority.BACKGROUND, () -> {
                        synchronized (this) { requireOpen(); }
                        try {
                            long started = System.nanoTime(), before = local.pipeline.getTotalComputedWindowCount();
                            HeightmapData result = scale == 1
                                    ? local.handle1x(key.i1, key.j1, key.i2, key.j2)
                                    : local.handleUpsampled(key.i1, key.j1, key.i2, key.j2, scale);
                            local.computedWindows.addAndGet(local.pipeline.getTotalComputedWindowCount() - before);
                            local.executionNanos.addAndGet(System.nanoTime() - started);
                            synchronized (this) {
                                requireOpen();
                                cache.put(key, result);
                                while (cache.size() > 16) { cache.remove(cache.keySet().iterator().next()); local.evictions.incrementAndGet(); }
                            }
                            return result;
                        } finally {
                            synchronized (this) { pending.remove(key); }
                        }
                    });
                    pending.put(key, future);
                } else { provider.joined.incrementAndGet(); }
            }
            try { return future.get(); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Terrain preview caller interrupted");
            } catch (java.util.concurrent.ExecutionException failed) {
                if (failed.getCause() instanceof CancellationException cancelled) throw cancelled;
                throw new IllegalStateException("Terrain preview tile failed: " + key, failed.getCause());
            }
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            scope.close();
            pending.values().forEach(future -> future.cancel(false));
            pending.clear();
            cache.clear();
            // An active ONNX call can finish using its local provider reference. No stale
            // result may enter the cache, and shared models belong to PipelineModels.
            provider = null;
        }
    }

    /**
     * Run elevation and climate inference on the inference thread.
     *
     * @return float[2]: [0] = elev (H*W), [1] = climate (5*H*W, or null)
     */
    public static float[][] getPipelineData(int i1, int j1, int i2, int j2, boolean withClimate) throws Exception {
        LocalTerrainProvider provider = getInstance();
        return provider.submitToInferenceThread(() -> provider.pipeline.get(i1, j1, i2, j2, withClimate));
    }

    /**
     * Fetch a coarse tensor slice on the inference thread.
     * Coordinates are in coarse index units (1 unit = 256 native pixels).
     *
     * @return FloatTensor with shape [7, ci1-ci0, cj1-cj0]
     */
    public static FloatTensor getPipelineCoarse(int ci0, int cj0, int ci1, int cj1) throws Exception {
        LocalTerrainProvider provider = getInstance();
        return provider.submitToInferenceThread(() -> provider.pipeline.getCoarseSlice(ci0, cj0, ci1, cj1));
    }

    /** Coarse-only ecological overview; bounds are game blocks and maxima are exclusive. */
    public static BroadEcologyClimate getBroadEcologyClimate(int minX, int minZ, int maxX, int maxZ, int scale)
            throws Exception {
        LocalTerrainProvider provider = getInstance();
        return provider.submitToInferenceThread(() -> provider.pipeline.getBroadEcologyClimate(minZ, minX, maxZ, maxX, scale));
    }

    public WorldPipeline.CoarseOverview locateOverview(int minX, int minZ, int maxX, int maxZ,
                                                       int scale, int lapseHalo, boolean ecology) throws Exception {
        return submitToInferenceThread(() -> pipeline.getCoarseOverview(minZ, minX, maxZ, maxX, scale, lapseHalo, ecology));
    }

    /** Coarse-only hint batch. Exact terrain is still fetched for every accepted search result. */
    public static CoarseBiomeHints getCoarseBiomeHints(int minX, int minZ, int maxX, int maxZ, int scale)
            throws Exception {
        int nativePerCell = 32 * WorldPipelineModelConfig.latentCompression();
        int blocksPerCell = nativePerCell * scale;
        int cx0 = Math.floorDiv(minX, blocksPerCell), cz0 = Math.floorDiv(minZ, blocksPerCell);
        int cx1 = Math.floorDiv(maxX, blocksPerCell) + 1, cz1 = Math.floorDiv(maxZ, blocksPerCell) + 1;
        FloatTensor data = getPipelineCoarse(cz0 - 1, cx0 - 1, cz1 + 1, cx1 + 1);
        return new CoarseBiomeHints(data, cx0, cz0, cx1 - cx0, cz1 - cz0,
                blocksPerCell, nativePerCell * NATIVE_RESOLUTION);
    }

    private <T> T submitToInferenceThread(Callable<T> task) throws Exception {
        return scope.submit(requestPriority(), task).get();
    }

    /**
     * Fetch heightmap for a block-coordinate region (i=Z, j=X).
     * Coordinates are in block space; scale from config determines blocks per native pixel.
     * Blocks the calling thread until the tile is ready (one tile can take 10–30+ seconds).
     * If the caller is the server or a chunk worker, the game will stall until this returns.
     */
    /** Read-only weather/decoration lookup. Never starts inference or updates cache retention. */
    public HeightmapData peekHeightmap(int i1, int j1, int i2, int j2) {
        synchronized (cacheLock) {
            CacheEntry cached = CACHE.get(new CacheKey(i1, j1, i2, j2, WorldScaleManager.getCurrentScale()));
            return cached != null && cached.valid ? cached.data : null;
        }
    }

    /** Read an aligned exact biome tile only if its classified terrain is already resident. */
    public HeightmapData peekBiomeTile(int startX, int startZ) {
        int scale = WorldScaleManager.getCurrentScale(), reference = TerrainDiffusionConfig.tileSize();
        int size = sampleTileSize();
        int refX = Math.floorDiv(startX, reference) * reference, refZ = Math.floorDiv(startZ, reference) * reference;
        HeightmapData data;
        synchronized (cacheLock) {
            if (!legacySampling()) {
                HeightmapData ready = partialCache.get(new PartialKey(new CacheKey(startZ, startX,
                        startZ + size, startX + size, scale), true, reference));
                if (ready != null) return ready;
            }
            CacheEntry complete = CACHE.get(new CacheKey(refZ, refX, refZ + reference, refX + reference, scale));
            if (complete == null || !complete.valid) return null;
            data = complete.data;
        }
        return size == reference ? data : cropData(data, startZ - refZ, startX - refX, size, size);
    }

    public HeightmapData fetchHeightmap(int i1, int j1, int i2, int j2) {
        scope.requireOpen();
        int scale = WorldScaleManager.getCurrentScale();
        if (previewOwner != null) return previewOwner.fetch(new CacheKey(i1, j1, i2, j2, scale));
        // Capture before lookup: a clear during a fetch must never stamp old data with a new generation.
        long generation = cacheGeneration;
        if (RECENT_TILE_CACHE_ENABLED) {
            RecentTile recent = RECENT_TILE.get();
            if (recent != null && recent.provider.get() == this && recent.generation == generation
                    && recent.key.i1 == i1 && recent.key.j1 == j1
                    && recent.key.i2 == i2 && recent.key.j2 == j2 && recent.key.scale == scale) {
                CacheEntry entry = recent.entry.get();
                if (entry != null && entry.valid) {
                    hits.increment();
                    // Approximate LRU, refreshed every 64 consecutive hits instead of two shared writes per hit.
                    if ((++recent.hits & 63) == 0) entry.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                    return entry.data;
                }
            }
        }
        CacheKey key = new CacheKey(i1, j1, i2, j2, scale);
        CacheEntry cached = CACHE.get(key);
        if (cached != null && cached.valid) {
            hits.increment();
            cached.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
            if (RECENT_TILE_CACHE_ENABLED) RECENT_TILE.set(new RecentTile(this, cached, key, generation));
            return cached.data;
        }

        HeightmapData result = this.genHeightmap(key, i1, j1, i2, j2);
        if (RECENT_TILE_CACHE_ENABLED) {
            CacheEntry ready = CACHE.get(key);
            if (ready != null && ready.valid && ready.data == result && cacheGeneration == generation)
                RECENT_TILE.set(new RecentTile(this, ready, key, generation));
        }
        return result;
    }

    /** The owner tile includes a halo. A caller always chooses its owner from the queried world column. */
    public static OrogenyWaterTile getOrogenyWaterTile(int x, int z) {
        var settings = WorldOrogenyRiverState.settings();
        return settings == null ? null : orogenyColumnTile(x, z).orogenyWater;
    }

    public static short getOrogenyBaseMeters(int x, int z) {
        int tileSize = TerrainDiffusionConfig.tileSize();
        return orogenyColumnTile(x, z).heightmap[Math.floorMod(z, tileSize)][Math.floorMod(x, tileSize)];
    }

    public static int getOrogenyBaseGroundY(int x, int z) {
        var settings = WorldOrogenyRiverState.settings();
        if (settings == null) throw new IllegalStateException("Orogeny rivers are not active");
        return HeightConverter.convertToMinecraftHeight(getOrogenyBaseMeters(x, z), settings.scale(), settings.terrainProfile()) - 1;
    }

    private static HeightmapData orogenyColumnTile(int x, int z) {
        int tileSize = TerrainDiffusionConfig.tileSize();
        int left = x - Math.floorMod(x, tileSize), top = z - Math.floorMod(z, tileSize);
        return getInstance().fetchHeightmap(top, left, top + tileSize, left + tileSize);
    }

    private Supplier<HeightmapData> prepareCompleteTile(int i1, int j1, int i2, int j2, int scale) {
        var settings = WorldOrogenyRiverState.settings();
        int tileSize = TerrainDiffusionConfig.tileSize();
        if (settings == null || settings.seed() != seed || settings.scale() != scale
                || i2 - i1 != tileSize || j2 - j1 != tileSize
                || Math.floorMod(i1, tileSize) != 0 || Math.floorMod(j1, tileSize) != 0) {
            HeightmapData result = scale <= 1 ? handle1x(i1, j1, i2, j2) : handleUpsampled(i1, j1, i2, j2, scale);
            return () -> result;
        }

        if (orogenyRivers == null || orogenyRivers.params().blockScale != scale) {
            // Discharge thresholds affect channel size too. Only the map coordinates and
            // terrain sampling follow the world scale, not the channel classification.
            var params = new RiverMap.Params().forScale(RiverCarver.REFERENCE_SCALE, 1f);
            params.blockScale = scale;
            orogenyRivers = new RiverService(256, params.flowSteps + 16, params);
        }
        int halo = OROGENY_HALO;
        int i0 = i1 - halo, j0 = j1 - halo;
        java.util.function.IntUnaryOperator groundY = meters ->
                HeightConverter.convertToMinecraftHeight((short) meters, scale, settings.terrainProfile()) - 1;
        int span = tileSize + 2 * halo;
        Supplier<RiverCarver.Channels> channels = () -> planRivers(span, i0, j0, scale, groundY);
        if (scale <= 1) {
            HeightmapData data = handle1x(i1, j1, i2, j2);
            HeightmapData padded = handle1x(i0, j0, i2 + halo, j2 + halo);
            var plan = channels.get();
            return () -> finishTile(data, padded, plan, groundY, tileSize, halo);
        }
        // All native inputs, including region reads triggered by lake ownership,
        // stay on the inference thread and retain their original ordering.
        Supplier<HeightmapData> center = timedTerrain(i1, j1, i2, j2, scale, false);
        CompletableFuture<HeightmapData> post = CompletableFuture.supplyAsync(center, PostProcessing.WORKER);
        try {
            Supplier<HeightmapData> ring = timedTerrain(i0, j0, i2 + halo, j2 + halo, scale, true);
            var plan = channels.get();
            // Prepare an independent margin while the previous tile carves and publishes.
            // At most two tiles can own these buffers. Never speculate on dry tiles.
            var margin = plan == null ? null : CompletableFuture.supplyAsync(ring, PostProcessing.MARGIN);
            return () -> {
                HeightmapData data, padded;
                try { padded = margin == null ? null : margin.join(); }
                finally {
                    boolean waiting = !post.isDone();
                    long waitStart = waiting ? System.nanoTime() : 0;
                    data = post.join();
                    if (waiting) centerWaitNanos.add(System.nanoTime() - waitStart);
                }
                if (plan == null) return data;
                return GenerationTimeline.measure(GenerationTimeline.RIVER,
                        () -> finishTile(data, padded, plan, groundY, tileSize, halo));
            };
        } catch (Throwable failed) {
            post.join();
            throw failed;
        }
    }

    private Supplier<HeightmapData> timedTerrain(int i1, int j1, int i2, int j2, int scale, boolean ring) {
        long inputStart = System.nanoTime();
        Supplier<HeightmapData> post = prepareUpsampled(i1, j1, i2, j2, scale, ring);
        terrainInputNanos.add(System.nanoTime() - inputStart);
        return () -> {
            long start = System.nanoTime();
            try { return GenerationTimeline.measure(GenerationTimeline.TERRAIN, () -> detailTiles.run(post)); }
            finally {
                (ring ? ringPostNanos : centerPostNanos).add(System.nanoTime() - start);
                if (ring) ringTiles.increment();
            }
        };
    }

    private RiverCarver.Channels planRivers(int span, int i0, int j0, int scale,
                                             java.util.function.IntUnaryOperator groundY) {
        // RiverService asks for input only on a miss. Record the actual model read separately
        // from drainage and cropping, without putting a timer on each cached pixel access.
        final class Regions implements RiverCarver.Regions, RiverService.Source {
            long input, map, mapStarted, count;
            @Override public float[][] get(int a, int b, int c, int d) {
                long started = System.nanoTime();
                float[][] data = pipeline.riverInput(a, b, c, d, false);
                mapStarted = System.nanoTime();
                input += mapStarted - started;
                count++;
                return data;
            }
            @Override public RiverService.Region get(int ri, int rj) {
                RiverService.Region result = orogenyRivers.region(ri, rj, this);
                if (mapStarted != 0) {
                    map += System.nanoTime() - mapStarted;
                    mapStarted = 0;
                }
                return result;
            }
        }
        Regions regions = new Regions();
        long started = System.nanoTime();
        if (PostProcessing.PARALLEL_RIVERS) {
            orogenyRivers.prepareLakes(i0, j0, span, scale, regions, job ->
                    PostProcessing.DRAINAGE.execute(() -> {
                        long begin = System.nanoTime();
                        GenerationTimeline.measure(GenerationTimeline.DRAINAGE, () -> {
                            job.run();
                            return null;
                        });
                        riverMapNanos.add(System.nanoTime() - begin);
                    }));
            drainageWaitNanos.add(System.nanoTime() - started - regions.input);
            regions.mapStarted = 0;
            started = System.nanoTime() - regions.input;
        }
        var result = RiverCarver.plan(span, span, i0, j0, scale, groundY,
                orogenyRivers.regionSize(), orogenyRivers.trust(), regions);
        riverPlanNanos.add(System.nanoTime() - started - regions.input - regions.map);
        riverInputNanos.add(regions.input);
        riverMapNanos.add(regions.map);
        riverRegions.add(regions.count);
        return result;
    }

    private HeightmapData finishTile(HeightmapData data, HeightmapData padded, RiverCarver.Channels plan,
                                            java.util.function.IntUnaryOperator groundY, int tileSize, int halo) {
        if (plan == null) return data;
        long started = System.nanoTime();
        try { return carveTile(data, padded, plan, groundY, tileSize, halo); }
        finally { riverCarveNanos.add(System.nanoTime() - started); }
    }

    private static HeightmapData carveTile(HeightmapData data, HeightmapData padded, RiverCarver.Channels plan,
                                           java.util.function.IntUnaryOperator groundY, int tileSize, int halo) {
        for (int r = 0; r < tileSize; r++) {
            System.arraycopy(data.heightmap[r], 0, padded.heightmap[r + halo], halo, tileSize);
        }
        var tile = plan.carve(padded.heightmap);
        if (tile == null) return data;
        protectOrogenyHostWater(tile, padded, groundY);
        OrogenyContourBanks.fitRiver(tile, padded.heightmap, groundY);
        return new HeightmapData(data.heightmap, data.biomeIds, data.terralithBiomeIds, data.ecology,
                data.wetlandWaterLevels, data.width, data.height, tile);
    }

    private static void protectOrogenyHostWater(OrogenyWaterTile tile, HeightmapData base,
                                                java.util.function.IntUnaryOperator groundY) {
        if (base.wetlandWaterLevels == null) return;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            int level = base.wetlandWaterLevels[z][x];
            if (level == 0 || groundY.applyAsInt(base.heightmap[z][x]) >= level - 1) continue;
            if (tile.waterY[z][x] != OrogenyWaterTile.NONE) continue;
            tile.isLake[z][x] = true;
            tile.surfaceY[z][x] = OrogenyWaterTile.NONE;
            tile.waterY[z][x] = OrogenyWaterTile.NONE;
            tile.nearMouth[z][x] = false;
            tile.downstreamX[z][x] = 0;
            tile.downstreamZ[z][x] = 0;
        }
    }

    private HeightmapData genHeightmap(CacheKey key, int i1, int j1, int i2, int j2) {
        int scale = key.scale;
        FutureTask<HeightmapData> task;
        synchronized (cacheLock) {
            scope.requireOpen();
            CacheEntry ready = CACHE.get(key); // Completion may have raced the optimistic lookup.
            if (ready != null) {
                hits.increment();
                ready.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                return ready.data;
            }
            task = PENDING.get(key);
            if (task == null) {
                misses.incrementAndGet();
                long generation = cacheGeneration;
                CacheEntry priorGround = GROUND_CACHE.get(key);
                final RequestAdmission telemetryAdmission = requestTelemetry == null ? null : requestTelemetry.admit(key, generation,
                        WorkKind.FULL, priorGround != null && priorGround.valid, GROUND_PENDING.containsKey(key));
                Callable<Callable<HeightmapData>> stages = () -> {
                    long started = System.nanoTime();
                    try {
                        long before = pipeline.getTotalComputedWindowCount();
                        Supplier<HeightmapData> finish = prepareCompleteTile(i1, j1, i2, j2, scale);
                        // Read the per-tile delta before another tile can enter the model.
                        long windows = pipeline.getTotalComputedWindowCount() - before;
                        return () -> {
                            boolean published = false;
                            try {
                                HeightmapData data = finish.get();
                                long packStart = System.nanoTime();
                                prepareEcology(data);
                                ecologyPackNanos.add(System.nanoTime() - packStart);
                                long elapsed = System.nanoTime() - started;
                                computedWindows.addAndGet(windows);
                                executionNanos.addAndGet(elapsed);
                                LOG.debug("Terrain Diffusion ({}) finished generating region {}x{} ({} newly computed windows)",
                                        OnnxModel.getResolvedInferenceProvider(), j2 - j1, i2 - i1, windows);
                                synchronized (cacheLock) {
                                    scope.requireOpen();
                                    if (generation != cacheGeneration)
                                        throw new CancellationException("Terrain cache generation changed");
                                    retainEcology(data);
                                    CACHE.put(key, new CacheEntry(data, new AtomicLong(CACHE_CLOCK.incrementAndGet())));
                                    CacheEntry ground = GROUND_CACHE.remove(key);
                                    if (ground != null) ground.valid = false;
                                    evictLruTo(activeCacheSize);
                                    if (telemetryAdmission != null) requestTelemetry.completed(telemetryAdmission, windows, elapsed);
                                    published = true;
                                }
                                return data;
                            } finally {
                                releaseCompleteTile(key, generation, published, telemetryAdmission);
                            }
                        };
                    } catch (Throwable failed) {
                        releaseCompleteTile(key, generation, false, telemetryAdmission);
                        throw failed;
                    }
                };
                var rivers = WorldOrogenyRiverState.settings();
                int side = TerrainDiffusionConfig.tileSize();
                boolean overlap = scale > 1 && rivers != null && rivers.seed() == seed && rivers.scale() == scale
                        && i2 - i1 == side && j2 - j1 == side && (i1 & (side - 1)) == 0 && (j1 & (side - 1)) == 0;
                task = overlap ? scope.submitPipelined(requestPriority(), stages)
                        : scope.submit(requestPriority(), () -> stages.call().call());
                PENDING.put(key, task);
                LOG.debug("Terrain Diffusion ({}) uncached region requested: ({}, {})-({}, {}) size {}x{}",
                        OnnxModel.getResolvedInferenceProvider(), j1, i1, j2, i2, j2 - j1, i2 - i1);
            } else {
                joined.incrementAndGet();
                INFERENCE_EXECUTOR.promote(task, requestPriority());
            }
        }
        try {
            return task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Terrain tile caller interrupted");
        } catch (java.util.concurrent.ExecutionException failed) {
            if (failed.getCause() instanceof CancellationException cancelled) throw cancelled;
            throw new IllegalStateException("Terrain tile failed: " + key, failed.getCause());
        }
    }

    private void releaseCompleteTile(CacheKey key, long generation, boolean published, RequestAdmission admission) {
        synchronized (cacheLock) {
            if (!published && admission != null) requestTelemetry.abandon(admission);
            if (generation == cacheGeneration) PENDING.remove(key);
        }
    }

    private void evictLruTo(int maxSize) {
        synchronized (cacheLock) {
            int total = CACHE.size() + GROUND_CACHE.size();
            if (total <= maxSize + MAX_CACHE_SIZE_HEADROOM / 2) return;
            // Both capabilities share the budget. Evicting only ground entries when
            // full tiles occupy the budget immediately discards every new ground
            // tile, making density-column scans recompute it for every sample.
            // Snapshot recency before sorting: cache hits may update it outside this lock.
            record Candidate(CacheKey key, CacheEntry entry, boolean full, long accessed) { }
            java.util.stream.Stream.concat(
                    CACHE.entrySet().stream().map(e -> new Candidate(e.getKey(), e.getValue(),
                            true, e.getValue().lastAccessed.get())),
                    GROUND_CACHE.entrySet().stream().map(e -> new Candidate(e.getKey(), e.getValue(),
                            false, e.getValue().lastAccessed.get())))
                    .sorted(Comparator.comparingLong(Candidate::accessed))
                    .limit(Math.max(MAX_CACHE_SIZE_HEADROOM, total - maxSize))
                    .forEach(candidate -> {
                        var cache = candidate.full() ? CACHE : GROUND_CACHE;
                        if (cache.remove(candidate.key(), candidate.entry())) {
                            candidate.entry().valid = false;
                            if (candidate.full()) coldEcologyCache.forget(candidate.entry().data.ecology);
                            evictions.incrementAndGet();
                        }
                    });
        }
    }

    /** Exact ground only; partial entries never masquerade as complete biome/ecology tiles. */
    public HeightmapData fetchGroundHeightmap(int i1, int j1, int i2, int j2) {
        if (!fastGroundSampling)
            return legacySampling() ? fetchCompleteRegion(i1, j1, i2, j2) : fetchPartial(i1, j1, i2, j2, true);
        return fetchFastGround(i1, j1, i2, j2);
    }

    private HeightmapData fetchFastGround(int i1, int j1, int i2, int j2) {
        scope.requireOpen();
        int scale = WorldScaleManager.getCurrentScale(), tile = TerrainDiffusionConfig.tileSize();
        int ri = Math.floorDiv(i1, tile) * tile, rj = Math.floorDiv(j1, tile) * tile;
        if (i2 <= i1 || j2 <= j1 || i2 > ri + tile || j2 > rj + tile)
            throw new IllegalArgumentException("Ground read must fit one terrain tile");
        boolean full = i1 == ri && j1 == rj && i2 == ri + tile && j2 == rj + tile;
        long observedGeneration = cacheGeneration;
        if (RECENT_TILE_CACHE_ENABLED) {
            RecentTile recent = RECENT_GROUND_TILE.get();
            if (recent != null && recent.provider.get() == this
                    && recent.generation == observedGeneration
                    && recent.key.i1 == ri && recent.key.j1 == rj
                    && recent.key.i2 == ri + tile && recent.key.j2 == rj + tile && recent.key.scale == scale) {
                CacheEntry entry = recent.entry.get();
                if (entry != null && entry.valid) {
                    hits.increment();
                    if ((++recent.hits & 63) == 0) entry.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                    return full ? entry.data : cropData(entry.data, i1 - ri, j1 - rj, i2 - i1, j2 - j1);
                }
            }
        }
        CacheKey key = new CacheKey(ri, rj, ri + tile, rj + tile, scale);
        FutureTask<HeightmapData> task;
        synchronized (cacheLock) {
            scope.requireOpen();
            CacheEntry complete = CACHE.get(key);
            if (complete != null && complete.valid) {
                hits.increment(); complete.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                rememberGround(key, complete, observedGeneration);
                return full ? complete.data : cropData(complete.data, i1-ri, j1-rj, i2-i1, j2-j1);
            }
            task = PENDING.get(key);
            if (task == null) {
                CacheEntry ground = GROUND_CACHE.get(key);
                if (ground != null && ground.valid) {
                    hits.increment(); ground.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                    rememberGround(key, ground, observedGeneration);
                    return full ? ground.data : cropData(ground.data, i1-ri, j1-rj, i2-i1, j2-j1);
                }
                task = GROUND_PENDING.get(key);
                if (task == null) {
                    misses.incrementAndGet(); long generation = cacheGeneration;
                    final RequestAdmission telemetryAdmission = requestTelemetry == null ? null
                            : requestTelemetry.admit(key, generation, WorkKind.GROUND, false, false);
                    task = scope.submit(requestPriority(), () -> {
                        boolean published = false;
                        try {
                            // A foreground complete request may overtake queued ground work.
                            // Reuse its result before doing any inference or publishing a duplicate.
                            synchronized (cacheLock) {
                                scope.requireOpen();
                                if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
                                CacheEntry ready = CACHE.get(key);
                                if (ready != null && ready.valid) {
                                    if (telemetryAdmission != null) {
                                        requestTelemetry.queuedGroundReusedFull(telemetryAdmission);
                                        requestTelemetry.abandon(telemetryAdmission);
                                    }
                                    return ready.data;
                                }
                            }
                            long started = System.nanoTime(), before = pipeline.getTotalComputedWindowCount();
                            HeightmapData data = handleGround(ri, rj, ri + tile, rj + tile, scale);
                            long windows = pipeline.getTotalComputedWindowCount() - before;
                            long elapsed = System.nanoTime() - started;
                            computedWindows.addAndGet(windows);
                            executionNanos.addAndGet(elapsed);
                            synchronized (cacheLock) {
                                scope.requireOpen();
                                if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
                                GROUND_CACHE.put(key, new CacheEntry(data, new AtomicLong(CACHE_CLOCK.incrementAndGet())));
                                evictLruTo(activeCacheSize);
                                if (telemetryAdmission != null) requestTelemetry.completed(telemetryAdmission, windows, elapsed);
                                published = true;
                            }
                            return data;
                        } finally {
                            synchronized (cacheLock) {
                                if (!published && telemetryAdmission != null) requestTelemetry.abandon(telemetryAdmission);
                                if (generation == cacheGeneration) GROUND_PENDING.remove(key);
                            }
                        }
                    });
                    GROUND_PENDING.put(key, task);
                } else { joined.incrementAndGet(); INFERENCE_EXECUTOR.promote(task, requestPriority()); }
            } else {
                joined.incrementAndGet();
                INFERENCE_EXECUTOR.promote(task, requestPriority());
            }
        }
        try {
            HeightmapData data = task.get();
            CacheEntry entry = CACHE.get(key);
            if (entry == null || entry.data != data) entry = GROUND_CACHE.get(key);
            if (entry != null && entry.data == data) rememberGround(key, entry, observedGeneration);
            return full ? data : cropData(data, i1 - ri, j1 - rj, i2 - i1, j2 - j1);
        }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new CancellationException("Ground tile caller interrupted"); }
        catch (java.util.concurrent.ExecutionException failed) {
            if (failed.getCause() instanceof CancellationException cancelled) throw cancelled;
            throw new IllegalStateException("Ground tile failed: " + key, failed.getCause());
        }
    }

    private void rememberGround(CacheKey key, CacheEntry entry, long generation) {
        if (RECENT_TILE_CACHE_ENABLED && entry.valid && generation == cacheGeneration)
            RECENT_GROUND_TILE.set(new RecentTile(this, entry, key, generation));
    }

    private HeightmapData handleGround(int i1, int j1, int i2, int j2, int scale) {
        if (scale == 1 && naturalTerrainProfile != 0)
            return outlineScaleOne(i1, j1, i2, j2,
                    (ri, rj, ei, ej) -> handleGroundCore(ri, rj, ei, ej, 1));
        return handleGroundCore(i1, j1, i2, j2, scale);
    }

    /** Ground-only callers must see the same planned water outline as density and fluids. */
    private HeightmapData handleGroundCore(int i1, int j1, int i2, int j2, int scale) {
        int h = i2 - i1, w = j2 - j1;
        int i1n = Math.floorDiv(i1, scale), j1n = Math.floorDiv(j1, scale);
        int i2n = -Math.floorDiv(-i2, scale), j2n = -Math.floorDiv(-j2, scale);
        int halo = scale == 1 ? MacroBiomeContext.CONTEXT_PAD + 2
                : (int) Math.ceil((MacroBiomeContext.CONTEXT_PAD + 2f) / scale) + 2;
        int ni = i1n - halo, nj = j1n - halo, nh = i2n - i1n + 2 * halo, nw = j2n - j1n + 2 * halo;
        // Habitat geometry is required for exact terrain, but the fast path still avoids
        // full native climate inference and never recursively waits on a classified tile.
        float[] nativeElevation = pipeline.getElevationCrop(ni, nj, ni + nh, nj + nw,
                ni, nj, ni + nh, nj + nw);
        float[] padded;
        if (scale == 1) {
            padded = cropFlat(nativeElevation, i1 - ni - 1, j1 - nj - 1, h + 2, w + 2, nh, nw);
        } else {
            int pi = i1n - 2, pj = j1n - 2, ph = i2n - i1n + 4, pw = j2n - j1n + 4;
            padded = ExactTerrainSampling.resizeCrop(nativeElevation, ni, nj, nh, nw, pi, pj, ph, pw,
                    scale, i1 - 1, j1 - 1, h + 2, w + 2);
        }
        float[] smooth = cropFlat(padded, 1, 1, h, w, h + 2, w + 2);
        float meters = NATIVE_RESOLUTION / scale;
        float[] ground = addElevationNoise(smooth, padded, i1, j1, h, w, meters);
        ShoreContext shore = MacroBiomeContext.terrain(nativeElevation, ni, nj, nh, nw,
                scale, meters, i1, j1, h, w, seed, naturalTerrainProfile >= 2);
        HeightmapData shaped = withEcology(new HeightmapData(toHeights(ground, h, w), null, w, h),
                smooth, padded, BiomeClassifier.computeSlopeRatio(padded, h, w, meters), shore, i1, j1, scale, meters);
        return new HeightmapData(shaped.heightmap, null, null, null, shaped.wetlandWaterLevels, w, h);
    }

    /** Original classifiers, including caves' ground and natural ecology, over a small region. */
    public HeightmapData fetchBiomeHeightmap(int i1, int j1, int i2, int j2) {
        return legacySampling() ? fetchCompleteRegion(i1, j1, i2, j2) : fetchPartial(i1, j1, i2, j2, true);
    }

    // Dense Streams sampling needs complete classified tiles across interleaved regions.
    // Rebuilding large reference planes for tiny output crops can dominate startup.
    private HeightmapData fetchCompleteRegion(int i1, int j1, int i2, int j2) {
        int tile = TerrainDiffusionConfig.tileSize();
        int ri = Math.floorDiv(i1, tile) * tile, rj = Math.floorDiv(j1, tile) * tile;
        if (i2 <= i1 || j2 <= j1 || i2 > ri + tile || j2 > rj + tile)
            throw new IllegalArgumentException("Terrain read crosses reference tile");
        HeightmapData complete = fetchHeightmap(ri, rj, ri + tile, rj + tile);
        if (i1 == ri && j1 == rj && i2 == ri + tile && j2 == rj + tile) return complete;
        return cropData(complete, i1 - ri, j1 - rj, i2 - i1, j2 - j1);
    }

    private HeightmapData fetchPartial(int i1, int j1, int i2, int j2, boolean biomes) {
        scope.requireOpen();
        int scale = WorldScaleManager.getCurrentScale(), tile = TerrainDiffusionConfig.tileSize();
        int ri = Math.floorDiv(i1, tile) * tile, rj = Math.floorDiv(j1, tile) * tile;
        if (i2 <= i1 || j2 <= j1 || i2 - i1 > SAMPLE_TILE_SIZE || j2 - j1 > SAMPLE_TILE_SIZE)
            throw new IllegalArgumentException("Partial read must fit the bounded sample tile");
        if (i2 > ri + tile || j2 > rj + tile) throw new IllegalArgumentException("Partial read crosses reference tile");
        CacheKey full = new CacheKey(ri, rj, ri + tile, rj + tile, scale);
        if (legacySampling())
            return cropData(fetchHeightmap(ri, rj, ri + tile, rj + tile), i1 - ri, j1 - rj, i2 - i1, j2 - j1);
        PartialKey key = new PartialKey(new CacheKey(i1, j1, i2, j2, scale), biomes, tile);
        FutureTask<HeightmapData> task;
        CacheEntry complete;
        long generation;
        synchronized (cacheLock) {
            scope.requireOpen();
            HeightmapData ready = partialCache.get(key);
            if (ready == null && !biomes) ready = partialCache.get(new PartialKey(key.bounds, true, tile));
            if (ready != null) { hits.increment(); return ready; }
            complete = CACHE.get(full);
            generation = cacheGeneration;
            if (complete != null) {
                hits.increment(); complete.lastAccessed.set(CACHE_CLOCK.incrementAndGet());
                task = null;
            } else {
                task = requestPartialLocked(key, ri, rj, tile, biomes, generation);
            }
        }
        if (complete != null) {
            HeightmapData cropped = cropData(complete.data, i1 - ri, j1 - rj, i2 - i1, j2 - j1);
            prepareEcology(cropped);
            synchronized (cacheLock) {
                scope.requireOpen();
                if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
                return cachePartial(key, cropped);
            }
        }
        try { return task.get(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new CancellationException("Terrain sample interrupted");
        } catch (java.util.concurrent.ExecutionException failed) {
            if (failed.getCause() instanceof CancellationException cancelled) throw cancelled;
            throw new IllegalStateException("Exact terrain sample failed: " + key, failed.getCause());
        }
    }

    private FutureTask<HeightmapData> requestPartialLocked(PartialKey key, int ri, int rj, int tile,
                                                           boolean biomes, long generation) {
        FutureTask<HeightmapData> task = partialPending.get(key);
        if (task == null && !biomes) task = partialPending.get(new PartialKey(key.bounds, true, tile));
        if (task == null) {
            misses.incrementAndGet();
            task = scope.submit(requestPriority(), () -> {
                long start = System.nanoTime(), before = pipeline.getTotalComputedWindowCount();
                try {
                    HeightmapData data = handlePartial(key, ri, rj, generation);
                    prepareEcology(data);
                    computedWindows.addAndGet(pipeline.getTotalComputedWindowCount() - before);
                    executionNanos.addAndGet(System.nanoTime() - start);
                    synchronized (cacheLock) {
                        scope.requireOpen();
                        if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
                        return cachePartial(key, data);
                    }
                } finally {
                    synchronized (cacheLock) { if (generation == cacheGeneration) partialPending.remove(key); }
                }
            });
            partialPending.put(key, task);
        } else {
            joined.incrementAndGet(); INFERENCE_EXECUTOR.promote(task, requestPriority());
        }
        return task;
    }

    private HeightmapData cachePartial(PartialKey key, HeightmapData data) {
        HeightmapData existing = partialCache.get(key);
        if (existing != null) return existing;
        retainEcology(data);
        partialCache.put(key, data);
        while (partialCache.size() > 512) {
            HeightmapData evicted = partialCache.remove(partialCache.keySet().iterator().next());
            coldEcologyCache.forget(evicted.ecology); evictions.incrementAndGet();
        }
        return data;
    }

    /** Called on the single inference lane; publication also observes external cache invalidation. */
    private float[][] referenceData(CacheKey bounds, boolean climate, long generation) {
        synchronized (cacheLock) {
            scope.requireOpen();
            if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
            float[][] ready = referenceCache.get(bounds);
            if (ready != null && (!climate || ready[1] != null)) {
                if (bounds.equals(warmedReference)) { prefetchUsed++; warmedReference = null; }
                referenceHits.incrementAndGet();
                return ready;
            }
            referenceMisses.incrementAndGet();
        }
        float[][] result = pipeline.get(bounds.i1, bounds.j1, bounds.i2, bounds.j2, climate);
        synchronized (cacheLock) {
            scope.requireOpen();
            if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
            long bytes = referenceSize(result);
            if (bytes <= MAX_REFERENCE_BYTES) {
                float[][] previous = referenceCache.remove(bounds);
                if (previous != null) referenceBytes -= referenceSize(previous);
                while (!referenceCache.isEmpty() && (referenceCache.size() >= MAX_REFERENCE_ENTRIES
                        || referenceBytes + bytes > MAX_REFERENCE_BYTES)) {
                    CacheKey oldest = referenceCache.keySet().iterator().next();
                    referenceBytes -= referenceSize(referenceCache.remove(oldest));
                    referenceEvictions.incrementAndGet();
                }
                referenceCache.put(bounds, result);
                referenceBytes += bytes;
            }
        }
        return result;
    }

    /** Does not request chunks. The normal sparse sampling path consumes the reference planes. */
    public void samplePlayerFocus(java.util.UUID player, int x, int z) {
        synchronized (cacheLock) {
            if (player == null || previewOwner != null || legacySampling()) {
                focus.reset(); offeredFocus = null; return;
            }
            int tile = TerrainDiffusionConfig.tileSize();
            DirectionalTileFocus.Tile next = focus.sample(player, x, z, tile);
            if (next == null) { offeredFocus = null; return; }
            int scale = WorldScaleManager.getCurrentScale();
            CacheKey bounds = partialReferenceBounds(next.z(), next.x(), tile, scale, true);
            float[][] cached = referenceCache.get(bounds);
            if ((cached != null && cached[1] != null) || bounds.equals(offeredFocus)
                    || CACHE.containsKey(new CacheKey(next.z(), next.x(), next.z() + tile, next.x() + tile, scale))) return;
            long generation = cacheGeneration;
            boolean admitted = scope.submitIfIdle(() -> {
                synchronized (cacheLock) {
                    if (generation != cacheGeneration || !bounds.equals(offeredFocus)) return null;
                }
                referenceData(bounds, true, generation);
                synchronized (cacheLock) {
                    if (generation == cacheGeneration && referenceCache.containsKey(bounds)) warmedReference = bounds;
                }
                return null;
            });
            if (admitted) { offeredFocus = bounds; prefetchOffered++; }
        }
    }

    private static long referenceSize(float[][] planes) {
        long bytes = 0;
        for (float[] plane : planes) if (plane != null) bytes += (long) plane.length * Float.BYTES;
        return bytes;
    }

    private HeightmapData handlePartial(PartialKey key, int referenceI, int referenceJ, long generation) {
        CacheKey bounds = key.bounds;
        if (bounds.scale == 1 && key.biomes && naturalTerrainProfile != 0) {
            int pad = FreshwaterPlanOutline.HALO;
            PartialKey expanded = new PartialKey(new CacheKey(bounds.i1 - pad, bounds.j1 - pad,
                    bounds.i2 + pad, bounds.j2 + pad, 1), true, key.referenceTileSize);
            HeightmapData shaped = handlePartialCore(expanded, referenceI, referenceJ, generation);
            return cropOutlined(shaped, pad, bounds.i1 - pad, bounds.j1 - pad,
                    bounds.i2 - bounds.i1, bounds.j2 - bounds.j1);
        }
        return handlePartialCore(key, referenceI, referenceJ, generation);
    }

    /** Produces a bounded classified sample.  Scale-one outline padding is owned by the wrapper. */
    private HeightmapData handlePartialCore(PartialKey key, int referenceI, int referenceJ, long generation) {
        CacheKey b = key.bounds;
        int h = b.i2 - b.i1, w = b.j2 - b.j1, scale = b.scale;
        CacheKey reference = partialReferenceBounds(referenceI, referenceJ, key.referenceTileSize, scale, key.biomes);
        int si = reference.i1, sj = reference.j1, sh = reference.i2 - si, sw = reference.j2 - sj;
        float[][] nativeData = referenceData(reference, key.biomes, generation);
        float[] elevation, padded, climate = null;
        if (scale == 1) {
            elevation = cropFlat(nativeData[0], b.i1 - si, b.j1 - sj, h, w, sh, sw);
            padded = cropFlat(nativeData[0], b.i1 - si - 1, b.j1 - sj - 1, h + 2, w + 2, sh, sw);
            if (key.biomes) climate = cropClimate(nativeData[1], sh, sw, b.i1 - si, b.j1 - sj, h, w);
        } else {
            int refI = Math.floorDiv(referenceI, scale) - 2, refJ = Math.floorDiv(referenceJ, scale) - 2;
            int refH = -Math.floorDiv(-(referenceI + key.referenceTileSize), scale) + 2 - refI;
            int refW = -Math.floorDiv(-(referenceJ + key.referenceTileSize), scale) + 2 - refJ;
            padded = ExactTerrainSampling.resizeCrop(nativeData[0], si, sj, sh, sw, refI, refJ, refH, refW,
                    scale, b.i1 - 1, b.j1 - 1, h + 2, w + 2);
            elevation = cropFlat(padded, 1, 1, h, w, h + 2, w + 2);
            if (key.biomes) {
                climate = new float[4 * h * w];
                for (int channel = 0; channel < 4; channel++) {
                    ExactTerrainSampling.resizeCropInto(nativeData[1], channel * sh * sw, si, sj, sh, sw,
                            refI, refJ, refH, refW, scale, b.i1, b.j1, h, w, climate, channel * h * w);
                }
            }
        }
        float meters = NATIVE_RESOLUTION / scale;
        float[] ground = addElevationNoise(elevation, padded, b.i1, b.j1, h, w, meters);
        if (!key.biomes) return new HeightmapData(toHeights(ground, h, w), null, w, h);
        BiomeClassifier.TerralithContext context = MacroBiomeContext.build(nativeData[0], nativeData[1], si, sj, sh, sw,
                scale, meters, b.i1, b.j1, h, w, seed, naturalTerrainProfile >= 2);
        return classifyWithEcology(ground, elevation, padded, climate, context, b.i1, b.j1, h, w, scale, meters);
    }

    private CacheKey partialReferenceBounds(int row, int col, int tile, int scale, boolean biomes) {
        int halo = scale == 1 ? MacroBiomeContext.CONTEXT_PAD + 2
                + (naturalTerrainProfile != 0 && biomes ? FreshwaterPlanOutline.HALO : 0)
                : (int) Math.ceil((MacroBiomeContext.CONTEXT_PAD + 2f) / scale) + 2;
        return new CacheKey(Math.floorDiv(row, scale) - halo, Math.floorDiv(col, scale) - halo,
                -Math.floorDiv(-(row + tile), scale) + halo, -Math.floorDiv(-(col + tile), scale) + halo, scale);
    }

    private static short[][] toHeights(float[] values, int h, int w) {
        short[][] result = new short[h][w];
        for (int r = 0; r < h; r++) for (int c = 0; c < w; c++)
            result[r][c] = (short) Math.max(-32768, Math.min(32767, (int) Math.floor(values[r * w + c])));
        return result;
    }

    private static HeightmapData cropData(HeightmapData source, int r, int c, int h, int w) {
        short[][] ground = cropShort(source.heightmap, r, c, h, w), biomes = cropShort(source.biomeIds, r, c, h, w);
        short[][] terralith = cropShort(source.terralithBiomeIds, r, c, h, w);
        EcologyData ecology = source.ecology == null ? null : source.ecology.crop(c, r, w, h);
        return new HeightmapData(ground, biomes, terralith, ecology,
                cropShort(source.wetlandWaterLevels, r, c, h, w), w, h, source.orogenyWater);
    }

    private static short[][] cropShort(short[][] source, int r, int c, int h, int w) {
        if (source == null) return null;
        short[][] result = new short[h][w];
        for (int row = 0; row < h; row++) System.arraycopy(source[row + r], c, result[row], 0, w);
        return result;
    }

    @FunctionalInterface
    private interface ScaleOneFactory {
        HeightmapData create(int i1, int j1, int i2, int j2);
    }

    /**
     * The plan-view outline has a finite neighbourhood.  Classifying that halo
     * before cropping keeps adjacent tile, sparse and ground reads bit-identical
     * at their shared edge.  The helper is deliberately scale-one only: a
     * fractional resample would otherwise change the model sample identity.
     */
    private HeightmapData outlineScaleOne(int i1, int j1, int i2, int j2, ScaleOneFactory factory) {
        int pad = FreshwaterPlanOutline.HALO;
        HeightmapData shaped = factory.create(i1 - pad, j1 - pad, i2 + pad, j2 + pad);
        return cropOutlined(shaped, pad, i1 - pad, j1 - pad, i2 - i1, j2 - j1);
    }

    private HeightmapData cropOutlined(HeightmapData shaped, int pad, int paddedI, int paddedJ,
                                       int height, int width) {
        // I is the row/Z coordinate and J is column/X throughout this provider.
        FreshwaterPlanOutline.apply(shaped.heightmap, shaped.wetlandWaterLevels,
                pad, paddedJ, paddedI, NATIVE_RESOLUTION, seed);
        return cropData(shaped, pad, pad, height, width);
    }

    // =========================================================================
    // Scale == 1: block coords == native pixel coords
    // =========================================================================

    private HeightmapData handle1x(int i1, int j1, int i2, int j2) {
        if (naturalTerrainProfile != 0)
            return outlineScaleOne(i1, j1, i2, j2, this::handle1xCore);
        return handle1xCore(i1, j1, i2, j2);
    }

    /** Keeps the expensive model read and classification reusable for padded outline requests. */
    private HeightmapData handle1xCore(int i1, int j1, int i2, int j2) {
        int H = i2 - i1, W = j2 - j1;
        int halo = MacroBiomeContext.CONTEXT_PAD + 2;
        int hi0 = i1 - halo, hj0 = j1 - halo, hi2 = i2 + halo, hj2 = j2 + halo;
        float[][] macro = pipeline.get(hi0, hj0, hi2, hj2, true);
        int macroH = hi2 - hi0, macroW = hj2 - hj0;
        float[] elevFlat = cropFlat(macro[0], i1 - hi0, j1 - hj0, H, W, macroH, macroW);
        float[] elevPadded = cropFlat(macro[0], i1 - hi0 - 1, j1 - hj0 - 1, H + 2, W + 2, macroH, macroW);
        float[] climate = cropClimate(macro[1], macroH, macroW, i1 - hi0, j1 - hj0, H, W);
        BiomeClassifier.TerralithContext terralithContext = MacroBiomeContext.build(macro[0], macro[1],
                hi0, hj0, macroH, macroW, 1, NATIVE_RESOLUTION, i1, j1, H, W, seed, naturalTerrainProfile >= 2);

        float[] ground = addElevationNoise(elevFlat, elevPadded, i1, j1, H, W, NATIVE_RESOLUTION);
        return classifyWithEcology(ground, elevFlat, elevPadded, climate, terralithContext,
                i1, j1, H, W, 1, NATIVE_RESOLUTION);
    }

    // =========================================================================
    // Scale > 1: pipeline at native res → bilinear upsample to block res
    // =========================================================================

    private HeightmapData handleUpsampled(int i1, int j1, int i2, int j2, int scale) {
        return prepareUpsampled(i1, j1, i2, j2, scale, false).get();
    }

    private Supplier<HeightmapData> prepareUpsampled(int i1, int j1, int i2, int j2, int scale,
                                                     boolean riverOnly) {
        int i1n = Math.floorDiv(i1, scale), j1n = Math.floorDiv(j1, scale);
        int i2n = -Math.floorDiv(-i2, scale), j2n = -Math.floorDiv(-j2, scale);
        // The expanded read supplies both the normal bilinear padding and the
        // globally addressed Terralith context halo in one pipeline request.
        int haloNative = (int) Math.ceil((MacroBiomeContext.CONTEXT_PAD + 2f) / scale) + 2;
        int macroI0 = i1n - haloNative, macroJ0 = j1n - haloNative;
        int macroI2 = i2n + haloNative, macroJ2 = j2n + haloNative;
        int macroH = macroI2 - macroI0, macroW = macroJ2 - macroJ0;
        // Preserve the model read sequence even when only river heights are consumed.
        float[][] macro = riverOnly ? pipeline.riverInput(macroI0, macroJ0, macroI2, macroJ2, true)
                : pipeline.get(macroI0, macroJ0, macroI2, macroJ2, true);
        BroadEcologyClimate broad = pipeline.getBroadEcologyClimate(i1, j1, i2, j2, scale);
        return () -> {
            int h = i2 - i1, w = j2 - j1;
            float meters = NATIVE_RESOLUTION / scale;
            int pi = i1n - 2, pj = j1n - 2, ph = i2n - i1n + 4, pw = j2n - j1n + 4;
            // Retain the exact original resize frame. Even the center of a larger window
            // can have different rounding, so its wetland levels must be computed separately.
            float[] padded = ExactTerrainSampling.resizeCrop(macro[0], macroI0, macroJ0, macroH, macroW,
                    pi, pj, ph, pw, scale, i1 - 1, j1 - 1, h + 2, w + 2);
            float[] smooth = cropFlat(padded, 1, 1, h, w, h + 2, w + 2);
            float[] ground = addElevationNoise(smooth, padded, i1, j1, h, w, meters);
            if (riverOnly) {
                // RiverCarver and host-water protection consume only heights and wetland water.
                HeightmapData terrain = new HeightmapData(toHeights(ground, h, w), null, w, h);
                if (naturalTerrainProfile == 0) return terrain;
                ShoreContext shore = MacroBiomeContext.terrain(macro[0], macroI0, macroJ0, macroH, macroW,
                        scale, meters, i1, j1, h, w, seed, naturalTerrainProfile >= 2);
                return finishEcology(terrain, smooth, padded, BiomeClassifier.computeSlopeRatio(padded, h, w, meters),
                        shore, i1, j1, scale, meters, broad, true);
            }
            float[] nativeClimate = cropClimate(macro[1], macroH, macroW, pi - macroI0, pj - macroJ0, ph, pw);
            float[] climate = upsampleClimate(nativeClimate, ph, pw, i1 - pi * scale, j1 - pj * scale, h, w, scale);
            var context = MacroBiomeContext.build(macro[0], macro[1], macroI0, macroJ0, macroH, macroW,
                    scale, meters, i1, j1, h, w, seed, naturalTerrainProfile >= 2);
            return classifyWithEcology(ground, smooth, padded, climate, context, i1, j1, h, w, scale, meters, broad);
        };
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private HeightmapData classifyWithEcology(float[] ground, float[] elevation, float[] padded, float[] climate,
                                              BiomeClassifier.TerralithContext context, int i, int j,
                                              int h, int w, int scale, float meters) {
        return classifyWithEcology(ground, elevation, padded, climate, context, i, j, h, w, scale, meters,
                pipeline.getBroadEcologyClimate(i, j, i + h, j + w, scale));
    }

    private HeightmapData classifyWithEcology(float[] ground, float[] elevation, float[] padded, float[] climate,
                                              BiomeClassifier.TerralithContext context, int i, int j,
                                              int h, int w, int scale, float meters, BroadEcologyClimate broad) {
        float[] slopes = BiomeClassifier.computeSlopeRatio(padded, h, w, meters);
        short[] terralith = new short[h * w];
        short[] biomes = BiomeClassifier.classifyWithSlopes(elevation, climate, i, j, slopes, h, w, meters, terralith, context);
        return finishEcology(buildHeightmapData(ground, biomes, terralith, h, w), elevation, padded, slopes,
                context.shore(), i, j, scale, meters, broad, false);
    }

    private HeightmapData withEcology(HeightmapData data, float[] elevation, float[] paddedElevation, float[] slopes,
                                      ShoreContext shore, int i0, int j0, int scale, float metersPerBlock) {
        BroadEcologyClimate climate = pipeline.getBroadEcologyClimate(i0, j0, i0 + data.height, j0 + data.width, scale);
        return finishEcology(data, elevation, paddedElevation, slopes, shore, i0, j0, scale, metersPerBlock, climate, false);
    }

    private HeightmapData finishEcology(HeightmapData data, float[] elevation, float[] paddedElevation, float[] slopes,
                                      ShoreContext shore, int i0, int j0, int scale, float metersPerBlock,
                                      BroadEcologyClimate climate, boolean riverOnly) {
        int h = data.height, w = data.width, n = riverOnly ? 0 : h * w;
        float[] snowRetention = riverOnly ? null : EcologyClassifier.snowRetention(paddedElevation, h, w, metersPerBlock);
        var settings = previewOwner == null ? WorldOrogenyRiverState.settings() : null;
        boolean regional = settings != null && settings.seed() == seed && settings.scale() == scale;
        short[] biomes = new short[n], terrain = new short[n];
        float[] cover = new float[n], temperature = new float[n], moisture = new float[n];
        float[] openWater = new float[n], wetness = new float[n], marine = new float[n];
        short[][] wetlandWater = null;
        for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) {
            int index = r * w + c, x = j0 + c, z = i0 + r;
            if (riverOnly && WetlandTerrain.unshaped(shore, index)) continue;
            var broad = climate.sample(x, z);
            var selection = regional ? EcologyClassifier.selectRegional(x, z, elevation[index], slopes[index],
                    broad.temperature(), broad.precipitation(), broad.elevation(),
                    shore.waterDistanceBlocks(index), shore.openWaterFraction(index), shore.reliefSlope(index),
                    shore.valleyPotential(index), shore.marinePotential(index), shore.alpineRelief(index),
                    EcologyClassifier.sunExposure(paddedElevation, (r+1)*(w+2)+c+1, w+2, metersPerBlock))
                    : EcologyClassifier.select(x, z, elevation[index], slopes[index],
                    broad.temperature(), broad.precipitation(), broad.elevation(),
                    shore.waterDistanceBlocks(index), shore.openWaterFraction(index), shore.reliefSlope(index),
                    shore.valleyPotential(index), shore.marinePotential(index), shore.alpineRelief(index));
            var sample = selection.sample();
            if (!riverOnly) {
                biomes[index] = (short) sample.biomeId(); terrain[index] = selection.terrainBiomeId();
                cover[index] = sample.treeCover(); temperature[index] = sample.temperature();
                moisture[index] = sample.moisture();
                openWater[index] = shore.openWaterFraction(index);
                wetness[index] = sample.wetness(); marine[index] = sample.marineInfluence();
            }
            if (naturalTerrainProfile == 0) continue;
            short original = data.heightmap[r][c];
            // Existing ocean profiles are untouched: the wetland policy admits only land.
            int boundary = original >= 0 ? 63 + (int) (original / metersPerBlock) : 62;
            var shaped = WetlandTerrain.shape(original, boundary, sample, selection.terrainBiomeId(),
                    x, z, seed, metersPerBlock, shore.wetlandTerrain(), c, r);
            data.heightmap[r][c] = (short) shaped.terrainMeters();
            if (shaped.waterLevel() != 0) {
                if (wetlandWater == null) wetlandWater = new short[h][w];
                wetlandWater[r][c] = (short) shaped.waterLevel();
            }
        }
        return new HeightmapData(data.heightmap, data.biomeIds, data.terralithBiomeIds,
                riverOnly ? null : new EcologyData(w, h, biomes, terrain, cover, temperature, moisture, slopes,
                        snowRetention, openWater, wetness, marine), wetlandWater, w, h);
    }

    private float[] addElevationNoise(float[] elevSmooth, float[] elevPadded,
                                       int i1, int j1, int H, int W, float pixelSizeM) {
        return ElevationDetail.apply(elevSmooth, elevPadded, i1, j1, H, W,
                pixelSizeM, NATIVE_RESOLUTION, seed);
    }

    private static float[] upsampleClimate(float[] climNative, int nH, int nW,
                                            int cropI1, int cropJ1, int H, int W,
                                            int scale) {
        if (climNative == null) return null;
        float[] result = new float[4 * H * W];
        for (int ch = 0; ch < 4; ch++) {
            ExactTerrainSampling.resizeCropInto(climNative, ch * nH * nW, 0, 0, nH, nW,
                    0, 0, nH, nW, scale, cropI1, cropJ1, H, W, result, ch * H * W);
        }
        return result;
    }

    private static float[] cropFlat(float[][] src, int r0, int c0, int H, int W, int srcH, int srcW) {
        float[] out = new float[H * W];
        for (int r = 0; r < H; r++) {
            int sr = Math.max(0, Math.min(srcH - 1, r0 + r));
            for (int c = 0; c < W; c++)
                out[r * W + c] = src[sr][Math.max(0, Math.min(srcW - 1, c0 + c))];
        }
        return out;
    }

    private static float[] cropFlat(float[] src, int r0, int c0, int h, int w, int srcH, int srcW) {
        float[] result = new float[h * w];
        for (int r = 0; r < h; r++) System.arraycopy(src, (r0 + r) * srcW + c0, result, r * w, w);
        return result;
    }

    private static float[] cropClimate(float[] source, int sourceH, int sourceW, int r0, int c0, int h, int w) {
        if (source == null) return null;
        float[] result = new float[4 * h * w];
        for (int channel = 0; channel < 4; channel++)
            for (int r = 0; r < h; r++)
                System.arraycopy(source, channel * sourceH * sourceW + (r0 + r) * sourceW + c0,
                        result, channel * h * w + r * w, w);
        return result;
    }

    private static HeightmapData buildHeightmapData(float[] elevFlat, short[] biomeFlat, short[] terralithFlat, int H, int W) {
        short[][] heightmap = new short[H][W];
        short[][] biomeIds  = new short[H][W];
        short[][] terralithBiomeIds = new short[H][W];
        for (int r = 0; r < H; r++)
            for (int c = 0; c < W; c++) {
                float e = elevFlat[r * W + c];
                heightmap[r][c] = (short) Math.max(-32768, Math.min(32767, (int) Math.floor(e)));
                biomeIds[r][c]  = biomeFlat[r * W + c];
                terralithBiomeIds[r][c] = terralithFlat[r * W + c];
            }
        return new HeightmapData(heightmap, biomeIds, terralithBiomeIds, W, H);
    }
}
