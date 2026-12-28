package com.github.xandergos.terraindiffusionmc.pipeline;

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
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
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

    public static final class HeightmapData {
        public final short[][] heightmap;
        public final short[][] biomeIds;
        public final short[][] terralithBiomeIds;
        public final EcologyData ecology;
        private final float[] traces;
        /** Exclusive fluid surface Y for a shaped wetland column; zero means no local water. */
        public final short[][] wetlandWaterLevels;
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
                              EcologyData ecology, short[][] wetlandWaterLevels, int width, int height, float[] traces) {
            this.traces = traces;
            this.heightmap = heightmap;
            this.biomeIds  = biomeIds;
            this.terralithBiomeIds = terralithBiomeIds;
            this.ecology = ecology;
            this.wetlandWaterLevels = wetlandWaterLevels;
            this.width     = width;
            this.height    = height;
        }

        /** Copy one exact column without retaining the rest of its terrain tile. */
        public HeightmapData column(int x, int z) {
            return cropData(this, z, x, 1, 1);
        }

        public RealisticTerrain.TerrainTrace terrainTrace(int x, int z) {
            return traces == null ? RealisticTerrain.TerrainTrace.NONE
                    : RealisticTerrain.TerrainTrace.decode((int) traces[z * width + x]);
        }

        private HeightmapData withTraces(float[][] macro, int row, int col, int stride, int i, int j, int scale) {
            if (macro.length < 3) return this;
            return new HeightmapData(heightmap, biomeIds, terralithBiomeIds, ecology, wetlandWaterLevels,
                    width, height, RealisticTerrain.traceCrop(macro[2], row, col, stride, i, j, height, width, scale));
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
    public record PerformanceSnapshot(long hits, long misses, long pendingJoins, long evictions,
                                      long computedWindows, long executionNanos, int fullTiles, int partialTiles,
                                      long referenceHits, long referenceMisses, long referenceEvictions, long referenceBytes, int referenceTiles,
                                      InferenceExecutor.Snapshot inference, int groundTiles,
                                      RequestTelemetry requestTelemetry,
                                      Map<String, Map<String, Long>> windowTelemetry) { }

    /** Hit totals are exact after callers drain; a live LongAdder snapshot may lag concurrent hits. */
    public PerformanceSnapshot performanceSnapshot() {
        Map<String, Map<String, Long>> windowTelemetry = requestTelemetry == null ? Map.of() : pipeline.windowTelemetry();
        synchronized (cacheLock) {
            return new PerformanceSnapshot(hits.sum(), misses.get(), joined.get(), evictions.get(),
                    computedWindows.get(), executionNanos.get(), CACHE.size(), partialCache.size(),
                    referenceHits.get(), referenceMisses.get(), referenceEvictions.get(), referenceBytes, referenceCache.size(), INFERENCE_EXECUTOR.snapshot(), GROUND_CACHE.size(),
                    requestTelemetry == null ? disabledRequestTelemetry() : requestTelemetry.snapshot(), windowTelemetry);
        }
    }

    /** Reset while callers are idle when an exact measurement boundary is required. */
    public void resetPerformanceMetrics() {
        hits.reset(); misses.set(0); joined.set(0); evictions.set(0); computedWindows.set(0); executionNanos.set(0);
        referenceHits.set(0); referenceMisses.set(0); referenceEvictions.set(0);
        if (requestTelemetry != null) synchronized (cacheLock) { requestTelemetry.resetCounters(); }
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
    private volatile boolean independentBiomes;
    private PreviewSession previewOwner;
    private static final ThreadLocal<PreviewSession> PREVIEW = new ThreadLocal<>();
    private static final ThreadLocal<LocalTerrainProvider> BOUND_PROVIDER = new ThreadLocal<>();
    private static final ThreadLocal<GroundCursor> GROUND_CURSOR = new ThreadLocal<>();

    private LocalTerrainProvider(long seed, PipelineModels models, InferenceExecutor.Scope scope, int naturalTerrainProfile) {
        this.seed = seed;
        this.scope = scope;
        this.pipeline = new WorldPipeline(seed, models, naturalTerrainProfile);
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
        init(seed, false);
    }

    public static void init(long seed, boolean independentBiomes) {
        LocalTerrainProvider provider = getInstance();
        int profile = WorldScaleManager.naturalTerrainProfile();
        if (independentBiomes && (profile < 3 || profile > 6))
            throw new IllegalArgumentException("Independent biomes require profile 3 to 6");
        try {
            provider.scope.submit(() -> {
                provider.pipeline.setSeed(seed, profile);
                provider.pipeline.enableDecoderDiskCache();
                provider.seed = seed;
                provider.fastGroundSampling = WorldScaleManager.isFastGroundSampling();
                provider.naturalTerrainProfile = profile;
                provider.independentBiomes = independentBiomes;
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
        LocalTerrainProvider live = INSTANCE;
        return createPreviewSession(seed, scale, WorldScaleManager.naturalTerrainProfile(),
                live != null && live.independentBiomes);
    }

    public static PreviewSession createPreviewSession(long seed, int scale, int naturalTerrainProfile) {
        return createPreviewSession(seed, scale, naturalTerrainProfile, false);
    }

    public static PreviewSession createPreviewSession(long seed, int scale, int naturalTerrainProfile,
                                                       boolean independentBiomes) {
        if (naturalTerrainProfile < 0 || naturalTerrainProfile > 6)
            throw new IllegalArgumentException("Unknown natural terrain profile " + naturalTerrainProfile);
        if (independentBiomes && naturalTerrainProfile < 3)
            throw new IllegalArgumentException("Independent biomes require profile 3 to 6");
        return new PreviewSession(seed, WorldScaleManager.clampScale(scale), naturalTerrainProfile, independentBiomes);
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

        private final boolean independentBiomes;

        private PreviewSession(long seed, int scale, int naturalTerrainProfile, boolean independentBiomes) {
            this.seed = seed;
            this.scale = scale;
            this.naturalTerrainProfile = naturalTerrainProfile;
            this.independentBiomes = independentBiomes;
        }
        public boolean independentBiomes() { return independentBiomes; }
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
                    provider.independentBiomes = independentBiomes;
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

    /**
     * A speculative, coarse-only window. Never enqueues behind gameplay or waits for a model.
     * The callback runs on the inference lane and must only publish the immutable result.
     * Closing the world / changing settings may cancel an admitted request without a callback.
     */
    public boolean tryIdleOverview(int minX, int minZ, int maxX, int maxZ, int scale, int lapseHalo,
                                   boolean ecology, java.util.function.Consumer<WorldPipeline.CoarseOverview> accept) {
        if (this != INSTANCE || previewOwner != null || naturalTerrainProfile < 3
                || scale != WorldScaleManager.getCurrentScale()) return false;
        if (minX >= maxX || minZ >= maxZ || (long) maxX - minX > 6144 || (long) maxZ - minZ > 6144
                || lapseHalo < 0 || lapseHalo > 4 || accept == null) throw new IllegalArgumentException("Invalid overview");
        long generation = cacheGeneration;
        return scope.submitIfIdle(() -> {
            if (generation != cacheGeneration || this != INSTANCE || naturalTerrainProfile < 3) return null;
            var result = pipeline.getCoarseOverview(minZ, minX, maxZ, maxX, scale, lapseHalo, ecology);
            if (this == INSTANCE && generation == cacheGeneration && scale == WorldScaleManager.getCurrentScale())
                accept.accept(result);
            return null;
        });
    }

    public record HorizonPoint(short meters, float canopy, float temperature, int water) { }
    @FunctionalInterface public interface HorizonView {
        HorizonPoint sample(int x, int z);
    }

    /** One background preview job. Never consult a pending task, restore a cold tile or change LRU order. */
    public HorizonView horizonView(int scale) {
        int full = TerrainDiffusionConfig.tileSize(), small = sampleTileSize();
        var tiles = new java.util.HashMap<CacheKey, HeightmapData>();
        // Also reuse already completed directional prefetch, without marking it consumed by gameplay.
        var nativeHeights = new java.util.HashMap<CacheKey, float[]>();
        GROUND_CACHE.forEach((key, entry) -> { if (entry.valid && key.scale == scale) tiles.put(key, entry.data); });
        CACHE.forEach((key, entry) -> { if (entry.valid && key.scale == scale) tiles.put(key, entry.data); });
        synchronized (cacheLock) {
            referenceCache.forEach((key, planes) -> {
                if (key.scale == scale) nativeHeights.put(key, planes[0]);
            });
            partialCache.forEach((key, data) -> {
                if (key.bounds.scale == scale) {
                    if (key.biomes) tiles.put(key.bounds, data);
                    else tiles.putIfAbsent(key.bounds, data);
                }
            });
        }
        int[] sizes = full == small ? new int[]{full} : new int[]{small, full};
        return (x, z) -> {
            HorizonPoint ground = null;
            for (int size : sizes) {
                int x0 = Math.floorDiv(x, size) * size, z0 = Math.floorDiv(z, size) * size;
                var data = tiles.get(new CacheKey(z0, x0, z0 + size, x0 + size, scale));
                if (data == null) continue;
                short meters = data.heightmap[z - z0][x - x0];
                int water = data.wetlandWaterLevels == null ? 0 : data.wetlandWaterLevels[z - z0][x - x0];
                var climate = data.ecology == null ? null : data.ecology.currentSnapshot();
                if (climate != null) {
                    int i = (z - z0) * data.width + x - x0;
                    return new HorizonPoint(meters, climate.cover[i], climate.temperature[i], water);
                }
                if (ground == null) ground = new HorizonPoint(meters, 0, Float.NaN, water);
            }
            if (ground == null && !nativeHeights.isEmpty()) {
                int x0 = Math.floorDiv(x, full) * full, z0 = Math.floorDiv(z, full) * full;
                CacheKey b = partialReferenceBounds(z0, x0, full, scale, true);
                float[] heights = nativeHeights.get(b);
                int i = Math.floorDiv(z, scale), j = Math.floorDiv(x, scale);
                if (heights != null && i >= b.i1 && i < b.i2 && j >= b.j1 && j < b.j2) {
                    float m = heights[(i - b.i1) * (b.j2 - b.j1) + j - b.j1];
                    return new HorizonPoint((short)Math.floor(m), 0, Float.NaN, 0);
                }
            }
            return ground;
        };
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
                task = scope.submit(requestPriority(), () -> {
                    boolean published = false;
                    try {
                        long started = System.nanoTime();
                        long before = pipeline.getTotalComputedWindowCount();
                        HeightmapData data = scale <= 1
                                ? handle1x(i1, j1, i2, j2)
                                : handleUpsampled(i1, j1, i2, j2, scale);
                        prepareEcology(data);
                        long windows = pipeline.getTotalComputedWindowCount() - before;
                        long elapsed = System.nanoTime() - started;
                        computedWindows.addAndGet(windows);
                        executionNanos.addAndGet(elapsed);
                        LOG.debug("Terrain Diffusion ({}) finished generating region {}x{} ({} newly computed windows)",
                                OnnxModel.getResolvedInferenceProvider(), j2 - j1, i2 - i1,
                                pipeline.getTotalComputedWindowCount() - before);
                        synchronized (cacheLock) {
                            scope.requireOpen();
                            if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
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
                        synchronized (cacheLock) {
                            if (!published && telemetryAdmission != null) requestTelemetry.abandon(telemetryAdmission);
                            if (generation == cacheGeneration) PENDING.remove(key);
                        }
                    }
                });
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

    /**
     * V3 atlas only, invoked on its own worker. Keep the native elevation crop's
     * reference padding and absolute relief coordinates. Biomes and local wetland
     * surfaces are resolved later by normal chunk terrain generation.
     */
    public BroadEcologyClimate sampleRiverTile(int x, int z, int side, short[] meters) {
        if (side != 256 || x % side != 0 || z % side != 0 || meters.length != side * side)
            throw new IllegalArgumentException("Invalid native river input tile");
        try {
            return scope.submit(InferenceExecutor.Priority.NORMAL, () -> {
                WorldPipeline river = pipeline.riverInputs();
                int halo = MacroBiomeContext.CONTEXT_PAD + 2 + (naturalTerrainProfile == 0 ? 0 : FreshwaterPlanOutline.HALO);
                int endZ = z + side, endX = x + side;
                int pad = ElevationDetail.atNativeResolution() ? 1 : 0;
                float[] elevation = river.getElevationCrop(z - halo, x - halo, endZ + halo, endX + halo,
                        z - pad, x - pad, endZ + pad, endX + pad);
                if (pad != 0) {
                    float[] smooth = cropFlat(elevation, 1, 1, side, side, side + 2, side + 2);
                    elevation = addElevationNoise(smooth, elevation, z, x, side, side, NATIVE_RESOLUTION);
                }
                copyRiverHeights(elevation, meters);
                return river.getBroadEcologyClimate(z, x, endZ, endX, 1);
            }).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Native river input interrupted");
        } catch (java.util.concurrent.ExecutionException failure) {
            throw new IllegalStateException("Could not sample river tile at " + x + ", " + z, failure.getCause());
        }
    }

    static void copyRiverHeights(float[] elevation, short[] meters) {
        if (meters.length != elevation.length) throw new IllegalArgumentException("Invalid river tile size");
        for (int k = 0; k < elevation.length; k++) {
            if (!Float.isFinite(elevation[k])) throw new IllegalStateException("Invalid river elevation");
            meters[k] = (short) Math.clamp((int) Math.floor(elevation[k]), Short.MIN_VALUE, Short.MAX_VALUE);
        }
    }

    record PreviewRiverTile(RealisticTerrain.Input terrain, BroadEcologyClimate climate) {}

    /** Profile 6 evaluates each latent independently. A scale-one preview can
     * reuse its own model windows and shape this detached input on the atlas thread. */
    Future<PreviewRiverTile> requestPreviewRiverTile(int x, int z, int side) {
        if (previewOwner == null || naturalTerrainProfile != 6 || previewOwner.scale() != 1)
            throw new IllegalStateException("Expected a scale-one profile-6 preview");
        if (side != 256 || x % side != 0 || z % side != 0)
            throw new IllegalArgumentException("Invalid native river input tile");
        return scope.submit(InferenceExecutor.Priority.NORMAL, () -> {
            int pad = ElevationDetail.atNativeResolution() ? 1 : 0;
            return new PreviewRiverTile(pipeline.realismInput(z - pad, x - pad, z + side + pad, x + side + pad),
                    pipeline.getBroadEcologyClimate(z, x, z + side, x + side, 1));
        });
    }

    /** Planning only. Native pixels, never a scaled gameplay cache key or a world scale change. */
    public short[][] fetchNativeRiverGround(int x, int z) {
        int tile = TerrainDiffusionConfig.tileSize();
        if (x % tile != 0 || z % tile != 0)
            throw new IllegalArgumentException("River planning requires an aligned native tile");
        try {
            return scope.submit(requestPriority(), () -> handleGround(z, x, z + tile, x + tile, 1).heightmap).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("River terrain sampling interrupted");
        } catch (java.util.concurrent.ExecutionException failure) {
            throw new IllegalStateException("Could not sample native river terrain at " + x + ", " + z, failure.getCause());
        }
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
        float[][] warmed = prefetchedMacro(ni, nj, ni + nh, nj + nw, scale);
        float[] nativeElevation = warmed != null ? warmed[0] : pipeline.getElevationCrop(ni, nj, ni + nh, nj + nw,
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

    /** Isolated profile-6 ecology and traces. No legacy biome planes or gameplay cache entries. */
    public HeightmapData fetchPreviewEcology(int i1, int j1, int i2, int j2) {
        if (previewOwner == null || previewOwner.scale() != 1 || naturalTerrainProfile != 6 || !independentBiomes)
            throw new IllegalStateException("Requires an independent scale-one profile-6 preview");
        try {
            return submitToInferenceThread(() -> outlineScaleOne(i1, j1, i2, j2, this::previewEcologyCore));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Terrain preview interrupted");
        } catch (Exception failure) {
            throw new IllegalStateException("Terrain preview failed", failure);
        }
    }

    private HeightmapData previewEcologyCore(int i, int j, int endI, int endJ) {
        int h = endI - i, w = endJ - j;
        int halo = MacroBiomeContext.INTERIOR_PAD + 2;
        int si = i - halo, sj = j - halo, sh = h + 2 * halo, sw = w + 2 * halo;
        var input = pipeline.realismInput(si, sj, si + sh, sj + sw);
        float[] trace = new float[sh * sw];
        float[] elevation = input.apply(RealisticTerrain.Settings.DEFAULT, trace);
        ShoreContext shore = MacroBiomeContext.interior(elevation, halo, i, j, h, w, NATIVE_RESOLUTION, seed);
        if (shore == null) return handle1xCore(i, j, endI, endJ);
        float[] smooth = cropFlat(elevation, halo, halo, h, w, sh, sw);
        float[] padded = cropFlat(elevation, halo - 1, halo - 1, h + 2, w + 2, sh, sw);
        float[] ground = addElevationNoise(smooth, padded, i, j, h, w, NATIVE_RESOLUTION);
        return withEcology(new HeightmapData(toHeights(ground, h, w), null, w, h),
                smooth, padded, BiomeClassifier.computeSlopeRatio(padded, h, w, NATIVE_RESOLUTION),
                shore, i, j, 1, NATIVE_RESOLUTION)
                .withTraces(new float[][]{elevation, null, trace}, si, sj, sw, i, j, 1);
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
        return referenceData(bounds, climate, generation, false);
    }

    private float[][] referenceData(CacheKey bounds, boolean climate, long generation, boolean speculative) {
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
        float[][] result = pipeline.surface(bounds.i1, bounds.j1, bounds.i2, bounds.j2, climate, true);
        synchronized (cacheLock) {
            scope.requireOpen();
            if (generation != cacheGeneration) throw new CancellationException("Terrain cache generation changed");
            if (speculative && !bounds.equals(offeredFocus)) return result;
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
                if (speculative) warmedReference = bounds;
            }
        }
        return result;
    }

    public boolean directionalPrefetchEnabled() {
        boolean realistic = naturalTerrainProfile >= 3;
        return previewOwner == null && (realistic || !legacySampling())
                && Boolean.parseBoolean(System.getProperty("td.inference.directionalPrefetch", realistic ? "true" : "false"));
    }

    /** Complete tiles and fast ground use exactly the same native bounds as
     * sparse reads. Avoid retaining additional planes on ordinary cache misses. */
    private float[][] prefetchedMacro(int i1, int j1, int i2, int j2, int scale) {
        if (naturalTerrainProfile < 3 || previewOwner != null) return null;
        CacheKey bounds = new CacheKey(i1, j1, i2, j2, scale);
        synchronized (cacheLock) {
            float[][] planes = referenceCache.get(bounds);
            if (planes == null || planes[1] == null) return null;
            if (bounds.equals(warmedReference)) { prefetchUsed++; warmedReference = null; }
            referenceHits.incrementAndGet();
            return planes;
        }
    }

    /** Predict one reference tile. Never requests chunks or waits on inference. */
    public void samplePlayerFocus(java.util.UUID player, int x, int z) {
        samplePlayerFocus(player, x, z, 0, 0, 0);
    }

    public void samplePlayerFocus(java.util.UUID player, int x, int z, int viewBlocks, double lookX, double lookZ) {
        synchronized (cacheLock) {
            if (player == null || !directionalPrefetchEnabled()) {
                focus.reset(); offeredFocus = null; return;
            }
            int tile = TerrainDiffusionConfig.tileSize();
            DirectionalTileFocus.Tile next = naturalTerrainProfile >= 3
                    ? focus.frontier(player, x, z, tile, viewBlocks, lookX, lookZ) : focus.sample(player, x, z, tile);
            if (next == null) { offeredFocus = null; return; }
            int scale = WorldScaleManager.getCurrentScale();
            CacheKey bounds = partialReferenceBounds(next.z(), next.x(), tile, scale, true);
            if (!bounds.equals(offeredFocus)) offeredFocus = null;
            int planes = naturalTerrainProfile >= 4 ? 7 : 6;
            if ((long) (bounds.i2 - bounds.i1) * (bounds.j2 - bounds.j1) > MAX_REFERENCE_BYTES / (planes * Float.BYTES)) return;
            float[][] cached = referenceCache.get(bounds);
            CacheKey complete = new CacheKey(next.z(), next.x(), next.z() + tile, next.x() + tile, scale);
            if ((cached != null && cached[1] != null) || bounds.equals(offeredFocus)
                    || CACHE.containsKey(complete) || PENDING.containsKey(complete) || GROUND_PENDING.containsKey(complete)) return;
            long generation = cacheGeneration;
            boolean admitted = scope.submitIfIdle(() -> {
                synchronized (cacheLock) {
                    if (generation != cacheGeneration || !bounds.equals(offeredFocus)) return null;
                }
                try {
                    referenceData(bounds, true, generation, true);
                } finally {
                    synchronized (cacheLock) {
                        if (generation == cacheGeneration && bounds.equals(offeredFocus)) offeredFocus = null;
                    }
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
        return classifyWithEcology(ground, elevation, padded, climate, context, b.i1, b.j1, h, w, scale, meters)
                .withTraces(nativeData, si, sj, sw, b.i1, b.j1, scale);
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
                cropShort(source.wetlandWaterLevels, r, c, h, w), w, h, source.traces == null ? null
                : cropFlat(source.traces, r, c, h, w, source.height, source.width));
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
        float[][] macro = prefetchedMacro(hi0, hj0, hi2, hj2, 1);
        if (macro == null) macro = pipeline.surface(hi0, hj0, hi2, hj2, true, true);
        int macroH = hi2 - hi0, macroW = hj2 - hj0;
        float[] elevFlat = cropFlat(macro[0], i1 - hi0, j1 - hj0, H, W, macroH, macroW);
        float[] elevPadded = cropFlat(macro[0], i1 - hi0 - 1, j1 - hj0 - 1, H + 2, W + 2, macroH, macroW);
        float[] climate = cropClimate(macro[1], macroH, macroW, i1 - hi0, j1 - hj0, H, W);
        BiomeClassifier.TerralithContext terralithContext = MacroBiomeContext.build(macro[0], macro[1],
                hi0, hj0, macroH, macroW, 1, NATIVE_RESOLUTION, i1, j1, H, W, seed, naturalTerrainProfile >= 2);

        float[] ground = addElevationNoise(elevFlat, elevPadded, i1, j1, H, W, NATIVE_RESOLUTION);
        return classifyWithEcology(ground, elevFlat, elevPadded, climate, terralithContext,
                i1, j1, H, W, 1, NATIVE_RESOLUTION).withTraces(macro, hi0, hj0, macroW, i1, j1, 1);
    }

    // =========================================================================
    // Scale > 1: pipeline at native res → bilinear upsample to block res
    // =========================================================================

    private HeightmapData handleUpsampled(int i1, int j1, int i2, int j2, int scale) {
        int H = i2 - i1, W = j2 - j1;
        float pixelSizeM = NATIVE_RESOLUTION / scale;

        // Convert block coords to native pixel coords
        int i1n = Math.floorDiv(i1, scale);
        int j1n = Math.floorDiv(j1, scale);
        int i2n = -Math.floorDiv(-i2, scale);
        int j2n = -Math.floorDiv(-j2, scale);

        // The expanded read supplies both the normal bilinear padding and the
        // globally addressed Terralith context halo in one pipeline request.
        int i1p = i1n - 2, j1p = j1n - 2;
        int i2p = i2n + 2, j2p = j2n + 2;
        int nH = i2p - i1p, nW = j2p - j1p;
        int haloNative = (int) Math.ceil((MacroBiomeContext.CONTEXT_PAD + 2f) / scale) + 2;
        int macroI0 = i1n - haloNative, macroJ0 = j1n - haloNative;
        int macroI2 = i2n + haloNative, macroJ2 = j2n + haloNative;
        int macroH = macroI2 - macroI0, macroW = macroJ2 - macroJ0;
        float[][] macro = prefetchedMacro(macroI0, macroJ0, macroI2, macroJ2, scale);
        if (macro == null) macro = pipeline.surface(macroI0, macroJ0, macroI2, macroJ2, true, true);
        float[] elevNativeFlat = cropFlat(macro[0], i1p - macroI0, j1p - macroJ0, nH, nW, macroH, macroW);
        float[] climateNativeFlat = cropClimate(macro[1], macroH, macroW, i1p - macroI0, j1p - macroJ0, nH, nW);

        // Bilinear upsample elevation: (nH, nW) → (nH*scale, nW*scale)
        // Crop offsets in the upsampled array
        int padUp   = 2 * scale;
        int offsetI = i1 - i1n * scale;
        int offsetJ = j1 - j1n * scale;
        int cropI1  = padUp + offsetI;
        int cropJ1  = padUp + offsetJ;

        float[] elevPadded = ExactTerrainSampling.resizeCrop(elevNativeFlat, 0, 0, nH, nW,
                0, 0, nH, nW, scale, cropI1 - 1, cropJ1 - 1, H + 2, W + 2);
        float[] elevSmooth = cropFlat(elevPadded, 1, 1, H, W, H + 2, W + 2);

        // Upsample climate (4, nH, nW) → (4, H, W)
        float[] climate = upsampleClimate(climateNativeFlat, nH, nW, cropI1, cropJ1, H, W, scale);

        float[] elevOut = addElevationNoise(elevSmooth, elevPadded, i1, j1, H, W, pixelSizeM);

        BiomeClassifier.TerralithContext terralithContext = MacroBiomeContext.build(macro[0], macro[1],
                macroI0, macroJ0, macroH, macroW, scale, pixelSizeM, i1, j1, H, W, seed, naturalTerrainProfile >= 2);
        return classifyWithEcology(elevOut, elevSmooth, elevPadded, climate, terralithContext,
                i1, j1, H, W, scale, pixelSizeM).withTraces(macro, macroI0, macroJ0, macroW, i1, j1, scale);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private HeightmapData classifyWithEcology(float[] ground, float[] elevation, float[] padded, float[] climate,
                                              BiomeClassifier.TerralithContext context, int i, int j,
                                              int h, int w, int scale, float meters) {
        float[] slopes = BiomeClassifier.computeSlopeRatio(padded, h, w, meters);
        short[] terralith = independentBiomes ? null : new short[h * w];
        short[] biomes = BiomeClassifier.classifyWithSlopes(elevation, climate, i, j, slopes, h, w, meters, terralith, context);
        return withEcology(buildHeightmapData(ground, biomes, terralith, h, w), elevation, padded, slopes,
                context.shore(), i, j, scale, meters);
    }

    private HeightmapData withEcology(HeightmapData data, float[] elevation, float[] paddedElevation, float[] slopes,
                                      ShoreContext shore, int i0, int j0, int scale, float metersPerBlock) {
        int h = data.height, w = data.width, n = h * w;
        BroadEcologyClimate climate = pipeline.getBroadEcologyClimate(i0, j0, i0 + h, j0 + w, scale);
        float[] snowRetention = EcologyClassifier.snowRetention(paddedElevation, h, w, metersPerBlock);
        short[] biomes = new short[n], terrain = new short[n];
        float[] cover = new float[n], temperature = new float[n], moisture = new float[n];
        float[] openWater = new float[n], wetness = new float[n], marine = new float[n];
        short[][] wetlandWater = null;
        for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) {
            int index = r * w + c, x = j0 + c, z = i0 + r;
            var broad = climate.sample(x, z);
            var selection = EcologyClassifier.select(x, z, elevation[index], slopes[index],
                    broad.temperature(), broad.precipitation(), broad.elevation(),
                    shore.waterDistanceBlocks(index), shore.openWaterFraction(index), shore.reliefSlope(index),
                    shore.valleyPotential(index), shore.marinePotential(index), shore.alpineRelief(index),
                    independentBiomes, naturalTerrainProfile >= 4
                            ? EcologyClassifier.sunExposure(paddedElevation, index + 2 * r + w + 3, w + 2, metersPerBlock) : 0,
                    naturalTerrainProfile);
            var sample = selection.sample();
            biomes[index] = (short) sample.biomeId(); terrain[index] = selection.terrainBiomeId();
            cover[index] = sample.treeCover(); temperature[index] = sample.temperature();
            moisture[index] = sample.moisture();
            openWater[index] = shore.openWaterFraction(index);
            wetness[index] = sample.wetness(); marine[index] = sample.marineInfluence();
            if (naturalTerrainProfile == 0) continue;
            short original = data.heightmap[r][c];
            // Existing ocean profiles are untouched: the wetland policy admits only land.
            int boundary = original >= 0 ? 63 + (int) (original / metersPerBlock) : 62;
            var drainage = selection;
            if (independentBiomes && elevation[index] >= 0
                    && (shore.valleyPotential(index) > 0 || shore.marinePotential(index) > 0)) {
                drainage = EcologyClassifier.drainage(selection, naturalTerrainProfile, x, z, elevation[index], slopes[index],
                        broad.temperature(), broad.precipitation(), broad.elevation(),
                        shore.waterDistanceBlocks(index), shore.openWaterFraction(index), shore.reliefSlope(index),
                        shore.valleyPotential(index), shore.marinePotential(index), shore.alpineRelief(index));
            }
            var shaped = WetlandTerrain.shape(original, boundary, drainage.sample(), drainage.terrainBiomeId(),
                    x, z, seed, metersPerBlock, shore.wetlandTerrain(), c, r);
            data.heightmap[r][c] = (short) shaped.terrainMeters();
            if (shaped.waterLevel() != 0) {
                if (wetlandWater == null) wetlandWater = new short[h][w];
                wetlandWater[r][c] = (short) shaped.waterLevel();
            }
        }
        return new HeightmapData(data.heightmap, data.biomeIds, data.terralithBiomeIds,
                new EcologyData(w, h, biomes, terrain, cover, temperature, moisture, slopes,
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
        short[][] terralithBiomeIds = terralithFlat == null ? null : new short[H][W];
        for (int r = 0; r < H; r++)
            for (int c = 0; c < W; c++) {
                float e = elevFlat[r * W + c];
                heightmap[r][c] = (short) Math.max(-32768, Math.min(32767, (int) Math.floor(e)));
                biomeIds[r][c]  = biomeFlat[r * W + c];
                if (terralithFlat != null) terralithBiomeIds[r][c] = terralithFlat[r * W + c];
            }
        return new HeightmapData(heightmap, biomeIds, terralithBiomeIds, W, H);
    }
}
