package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Fixture harness: production provider/classifiers with deterministic non-native pipeline inputs. */
public final class LocalTerrainProviderCacheTest {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("benchmark")) {
            try { benchmarkCachedLookup(); } finally { LocalTerrainProvider.shutdownAll(); }
            return;
        }
        System.setProperty("td.inference.legacySampling", "false");
        var provider = LocalTerrainProvider.getInstance();
        try {
            if (!Boolean.getBoolean("td.inference.requestTelemetry")) {
                provider.withRequestOrigin(LocalTerrainProvider.RequestOrigin.STRUCTURE, () -> {
                    check(!provider.performanceSnapshot().requestTelemetry().enabled(), "telemetry is opt-in");
                    return null;
                });
            }
            cacheOnlyWeatherRead(provider);
            independentBiomes(provider);
            terrainTraces(provider);
            prefetchReference(provider);
            rechecksCompletedAfterOptimisticMiss(provider);
            concurrentMissesJoin(provider);
            invalidationDoesNotPublishOrRemoveReplacement(provider);
            boundedPartialCache(provider);
            referenceCacheReuseAndBound(provider);
            exactPartialParity(provider);
            naturalTerrainOptOut(provider);
            completeTileDefaultReusesInterleavedRegions(provider);
            recentTileBoundariesAndInvalidation(provider);
            recentTileEvictionAndRecency(provider);
            System.setProperty("td.inference.legacySampling", "true");
            concurrentMissesJoin(provider);
            invalidationDoesNotPublishOrRemoveReplacement(provider);
            previewIsolation(provider);
            groundOnlyProfileParity(provider);
            fastGroundCursorParity(provider);
            if (Boolean.getBoolean("td.inference.requestTelemetry")) requestTelemetry(provider);
            providerLifecycle(provider);
            System.out.println("PASS recent tile: bounds/scale, clear, eviction, amortized recency, exact hit metrics, full-tile coalescing/invalidation, preview isolation, seed changes, closed provider, same-seed reopen");
            System.out.println("PASS LocalTerrainProviderCacheTest: completed race, pending coalescing, generation invalidation, 512-entry bound, native-reference reuse/upgrade/byte bounds/invalidation, request-shape-dependent scales1..6 exact height/biome/ecology parity, fast ground profile/cursor lifecycle, queued ground promotion");
        } finally { LocalTerrainProvider.shutdownAll(); }
    }

    private static void independentBiomes(LocalTerrainProvider provider) {
        WorldScaleManager.profile = 3;
        try {
            for (int scale : new int[]{1, 3, 6}) {
                WorldScaleManager.scale = scale;
                LocalTerrainProvider.init(0);
                var prior = provider.fetchHeightmap(-256, 0, 0, 256);
                check(prior.terralithBiomeIds != null, "legacy profile 3 still classifies Terralith");
                LocalTerrainProvider.init(0, true);
                var partial = provider.fetchBiomeHeightmap(-256, 240, -240, 256);
                var tile = provider.fetchHeightmap(-256, 0, 0, 256);
                check(partial.terralithBiomeIds == null && tile.terralithBiomeIds == null,
                        "independent mode allocated external palette");
                check(Arrays.deepEquals(prior.heightmap, tile.heightmap)
                        && Arrays.deepEquals(prior.wetlandWaterLevels, tile.wetlandWaterLevels)
                        && Arrays.deepEquals(prior.biomeIds, tile.biomeIds), "independence changed terrain or water");
                int waters = 0, land = 0, cooled = 0;
                for (int z = 0; z < 256; z++) for (int x = 0; x < 256; x++) {
                    short id = tile.ecology.terrainBiomeId(x, z);
                    check(id <= 0, "non-TD class label");
                    if (id == 0) land++;
                    if (ShoreClassifier.isIndependentOcean(id)) waters++;
                    check((id == 0) == (tile.ecology.biomeId(x, z) != 0), "lost land/water assignment");
                    var old = prior.ecology.sample(x, z);
                    var climate = tile.ecology.sample(x, z);
                    check(old.slope() == climate.slope() && old.moisture() == climate.moisture(),
                            "lapse changed rainfall or terrain");
                    if (ShoreClassifier.isIndependentOcean(id))
                        check(Math.abs(climate.temperature() - EcologyClassifier.independentTemperature(0, 16, 650, 144))
                                < .001f, "ocean applied lapse below sea level");
                    if (climate.temperature() < 14 && old.temperature() >= 14) cooled++;
                    if (z < 16 && x >= 240) check(id == partial.ecology.terrainBiomeId(x - 240, z)
                            && climate.equals(partial.ecology.sample(x - 240, z))
                            && tile.heightmap[z][x] == partial.heightmap[z][x - 240], "partial mismatch");
                }
                check(waters > 0 && land > 0, "fixture must contain both land and sea");
                // At scale 6 the smaller native area contains only low coastal hills.
                if (scale == 1) check(cooled > 0, "independent climate never escaped the legacy two-degree cap");
                check(tile.column(0, 0).terralithBiomeIds == null, "locate witness resolves external cache");
                try (var preview = LocalTerrainProvider.createPreviewSession(0, scale, 3, false)) {
                    preview.run(() -> check(LocalTerrainProvider.getInstance().fetchHeightmap(0, 0, 16, 16)
                            .terralithBiomeIds != null, "legacy creation preview inherited gameplay biome mode"));
                }
                check(provider.fetchHeightmap(-256, 0, 0, 256) == tile, "preview changed gameplay mode");
                LocalTerrainProvider.init(0);
                check(Arrays.deepEquals(prior.terralithBiomeIds, provider.fetchHeightmap(-256, 0, 0, 256)
                        .terralithBiomeIds), "same-seed reload retained independent cache");
                try (var preview = LocalTerrainProvider.createPreviewSession(0, scale, 3, true)) {
                    preview.run(() -> check(LocalTerrainProvider.getInstance().fetchHeightmap(0, 0, 16, 16)
                            .terralithBiomeIds == null, "independent creation preview inherited legacy mode"));
                }
            }
            WorldScaleManager.scale = 1;
            WorldPipeline.wetlandFixture = true;
            LocalTerrainProvider.init(321);
            var basin = provider.fetchHeightmap(-256, 0, 0, 256);
            LocalTerrainProvider.init(321, true);
            var independent = provider.fetchHeightmap(-256, 0, 0, 256);
            check(waterColumns(basin) > 0 && Arrays.deepEquals(basin.heightmap, independent.heightmap)
                    && Arrays.deepEquals(basin.wetlandWaterLevels, independent.wetlandWaterLevels),
                    "independent climate changed wetland cuts or water");
            // Same valley below a cold high plateau. Ecological suitability now
            // crosses the flood threshold but must not redraw the water table.
            WorldPipeline.coldPlateau = true;
            LocalTerrainProvider.init(321);
            var frozen = provider.fetchHeightmap(-256, 0, 0, 256);
            LocalTerrainProvider.init(321, true);
            var thawed = provider.fetchHeightmap(-256, 0, 0, 256);
            check(waterColumns(frozen) == 0 && frozen.ecology.sample(248, 8).wetness() == 0
                    && thawed.ecology.sample(248, 8).wetness() > .9f,
                    "valley fixture must cross the wetland threshold");
            check(Arrays.deepEquals(frozen.heightmap, thawed.heightmap)
                    && Arrays.deepEquals(frozen.wetlandWaterLevels, thawed.wetlandWaterLevels),
                    "warming a valley cannot add new cuts or water planes");
            System.out.println("PASS independent profile 3: scales 1/3/6, level and preview isolation, regional climate, unchanged terrain and wetland water");
        } finally {
            WorldPipeline.coldPlateau = false;
            WorldPipeline.wetlandFixture = false;
            WorldScaleManager.profile = 2;
            WorldScaleManager.scale = 1;
            LocalTerrainProvider.init(0);
        }
    }

    private static void terrainTraces(LocalTerrainProvider provider) {
        try {
            for (int profile : new int[]{4, 5}) for (int scale : new int[]{1, 2, 3, 4, 5, 6}) {
                WorldScaleManager.profile = profile;
                WorldScaleManager.scale = scale;
                LocalTerrainProvider.init(123, true);
                var partial = provider.fetchBiomeHeightmap(-256, 240, -240, 256);
                var tile = provider.fetchHeightmap(-256, 0, 0, 256);
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    var trace = tile.terrainTrace(240 + x, z);
                    check(trace.upstreamX() == 1 && trace.equals(partial.terrainTrace(x, z)), "trace crop");
                    if (scale == 1) check(trace.erosion() == z / 15f && trace.sediment() == x / 15f, "trace axes");
                }
                check(tile.terrainTrace(244, 5).equals(tile.column(244, 5).terrainTrace(0, 0)), "trace column");
                WorldScaleManager.profile = 3;
                LocalTerrainProvider.init(123, true);
                check(provider.fetchHeightmap(-256, 0, 0, 256).terrainTrace(244, 5) == RealisticTerrain.TerrainTrace.NONE,
                        "old terrain acquired new traces");
            }
            System.out.println("PASS profiles 4/5 trace crops, columns and legacy isolation at scales 1..6");
        } finally {
            WorldScaleManager.profile = 2;
            WorldScaleManager.scale = 1;
            LocalTerrainProvider.init(0);
        }
    }

    private static void prefetchReference(LocalTerrainProvider provider) throws Exception {
        System.clearProperty("td.inference.legacySampling");
        check(!provider.directionalPrefetchEnabled(), "legacy world retains default");
        check(!provider.tryIdleOverview(-128,-128,128,128,1,1,true,unused -> {}),
                "legacy worlds never schedule an overview");
        WorldScaleManager.profile = 3;
        WorldScaleManager.fastGroundSampling = true;
        var player = java.util.UUID.randomUUID();
        try {
            for (int scale : new int[]{1, 3}) {
                WorldScaleManager.scale = scale;
                LocalTerrainProvider.init(0);
                check(provider.directionalPrefetchEnabled(), "profile 3 enables prefetch");
                var expected = provider.fetchHeightmap(0,256,256,512);
                LocalTerrainProvider.clearCache();
                WorldPipeline.release = new CountDownLatch(1);
                WorldPipeline.entered = new CountDownLatch(1);
                int before = WorldPipeline.calls.get();
                for (int x : new int[]{44,54,64}) provider.samplePlayerFocus(player,x,8,160,1,0);
                try {
                    check(WorldPipeline.entered.await(5,TimeUnit.SECONDS), "idle admission");
                    check(!provider.tryIdleOverview(-128,-128,128,128,scale,1,true,unused -> {}),
                            "horizon cannot queue behind inference");
                    check(provider.horizonView(scale).sample(320,8) == null,
                            "horizon must not wait for a pending prefetched tile");
                } finally { WorldPipeline.release.countDown(); }
                WorldPipeline.entered = null;
                var overview = new CompletableFuture<WorldPipeline.CoarseOverview>();
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while (!provider.tryIdleOverview(-256,-128,768,512,scale,1,true,overview::complete)) {
                    check(System.nanoTime() < deadline,"idle overview not admitted");
                    Thread.sleep(1);
                }
                var coarse = overview.get(5,TimeUnit.SECONDS);
                check(coarse.climate().sample(767,511).temperature() > 0,"overview contains the requested edge");
                var horizon = provider.horizonView(scale);
                check(horizon.sample(320,8) != null && horizon.sample(-320,8) == null,
                        "horizon reuses completed directional ground without creating a missing tile");
                var ground = provider.fetchGroundHeightmap(0,256,256,512);
                var full = provider.fetchHeightmap(0,256,256,512);
                check(provider.horizonView(scale).sample(320,8).meters() == full.heightmap[8][64],
                        "classified terrain wins over prediction");
                check(WorldPipeline.calls.get() == before + 1, "one speculative read serves fast ground and complete tiles");
                check(Arrays.deepEquals(expected.heightmap, ground.heightmap)
                        && Arrays.deepEquals(expected.biomeIds, full.biomeIds)
                        && Arrays.deepEquals(expected.heightmap, full.heightmap), "prefetch terrain parity");
            }
            System.setProperty("td.inference.directionalPrefetch", "false");
            check(!provider.directionalPrefetchEnabled(), "profile 3 explicit opt-out");
        } finally {
            WorldPipeline.entered = null;
            WorldPipeline.release = null;
            System.clearProperty("td.inference.directionalPrefetch");
            WorldScaleManager.scale = 1;
            WorldScaleManager.profile = 2;
            WorldScaleManager.fastGroundSampling = false;
            System.setProperty("td.inference.legacySampling", "false");
            LocalTerrainProvider.init(0);
        }
    }

    private static void completeTileDefaultReusesInterleavedRegions(LocalTerrainProvider provider) {
        LocalTerrainProvider.clearCache();
        WorldScaleManager.scale = 1;
        System.clearProperty("td.inference.legacySampling");
        check(LocalTerrainProvider.legacySampling(), "production defaults to complete tiles");
        int tile = LocalTerrainProvider.sampleTileSize();
        int before = WorldPipeline.calls.get();
        for (int pass = 0; pass < 2; pass++) for (int region = 0; region < 12; region++) {
            int x = (region - 6) * tile;
            var ground = provider.fetchGroundHeightmap(0, x, tile, x + tile);
            var biome = provider.fetchBiomeHeightmap(0, x, tile, x + tile);
            check(ground == biome, "height and biome reuse the same complete tile");
        }
        check(WorldPipeline.calls.get() - before == 12, "interleaved revisits must not rebuild reference planes");
        System.setProperty("td.inference.legacySampling", "false");
    }

    private static void cacheOnlyWeatherRead(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache();
        WorldScaleManager.scale = 1;
        var before = provider.performanceSnapshot();
        int calls = WorldPipeline.calls.get();
        check(LocalTerrainProvider.peekInstance() == provider, "peek must reuse live provider");
        check(provider.peekHeightmap(0, 0, 16, 16) == null, "cold cache read is absent");
        check(WorldPipeline.calls.get() == calls && provider.performanceSnapshot().misses() == before.misses(),
                "weather misses cannot start inference");
        var data = provider.fetchHeightmap(0, 0, 16, 16);
        before = provider.performanceSnapshot();
        calls = WorldPipeline.calls.get();
        check(provider.peekHeightmap(0, 0, 16, 16) == data, "peek returns exact cached data");
        WorldScaleManager.scale = 2;
        check(provider.peekHeightmap(0, 0, 16, 16) == null, "weather cache isolates scale");
        WorldScaleManager.scale = 1;
        check(provider.withBinding(LocalTerrainProvider::peekInstance) == provider, "peek honors binding");
        LocalTerrainProvider.clearCache();
        check(provider.peekHeightmap(0, 0, 16, 16) == null, "peek observes invalidation");
        check(WorldPipeline.calls.get() == calls && provider.performanceSnapshot().misses() == before.misses(),
                "weather reads and invalidation do not compute terrain");
        System.out.println("PASS cache-only weather: miss/hit/scale/binding/clear without inference");
    }

    private static void rechecksCompletedAfterOptimisticMiss(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        var expected = provider.fetchHeightmap(0,0,16,16);
        int before=WorldPipeline.calls.get();
        Class<?> keyType=Class.forName(LocalTerrainProvider.class.getName()+"$CacheKey");
        Constructor<?> ctor=keyType.getDeclaredConstructor(int.class,int.class,int.class,int.class,int.class);ctor.setAccessible(true);
        Object key=ctor.newInstance(0,0,16,16,1);
        Method generate=LocalTerrainProvider.class.getDeclaredMethod("genHeightmap",keyType,int.class,int.class,int.class,int.class);generate.setAccessible(true);
        Object result=generate.invoke(provider,key,0,0,16,16);
        check(result==expected && before==WorldPipeline.calls.get(),"completed result must be rechecked inside admission lock");
        check(provider.performanceSnapshot().hits()==1,"locked cache recheck counted as hit");
    }

    private static void concurrentMissesJoin(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache();provider.resetPerformanceMetrics();
        int tile = LocalTerrainProvider.legacySampling() ? 256 : 16;
        WorldPipeline.entered=new CountDownLatch(1);WorldPipeline.release=new CountDownLatch(1);
        int before=WorldPipeline.calls.get();
        var first=CompletableFuture.supplyAsync(()->provider.fetchGroundHeightmap(0,0,tile,tile));
        check(WorldPipeline.entered.await(5,TimeUnit.SECONDS),"native fixture entered");
        var waiters=new ArrayList<CompletableFuture<LocalTerrainProvider.HeightmapData>>();
        for(int i=0;i<5;i++)waiters.add(CompletableFuture.supplyAsync(()->provider.fetchGroundHeightmap(0,0,tile,tile)));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(provider.performanceSnapshot().pendingJoins()<5 && System.nanoTime()<deadline)Thread.onSpinWait();
        check(provider.performanceSnapshot().pendingJoins()==5,"all pending callers coalesced");
        WorldPipeline.release.countDown();
        var expected=first.get(5,TimeUnit.SECONDS);
        for(var waiter:waiters)check(waiter.get(5,TimeUnit.SECONDS)==expected,"shared result identity");
        WorldPipeline.entered=null;WorldPipeline.release=null;
        check(WorldPipeline.calls.get()==before+1,"one actual generation for six callers");
    }

    private static void invalidationDoesNotPublishOrRemoveReplacement(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache();provider.resetPerformanceMetrics();
        WorldPipeline.entered=new CountDownLatch(1);WorldPipeline.release=new CountDownLatch(1);
        var first=CompletableFuture.supplyAsync(()->provider.fetchGroundHeightmap(0,0,16,16));
        check(WorldPipeline.entered.await(5,TimeUnit.SECONDS),"invalidation fixture entered");
        LocalTerrainProvider.clearCache();
        var replacement=CompletableFuture.supplyAsync(()->provider.fetchGroundHeightmap(0,0,16,16));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(provider.performanceSnapshot().misses()<2 && System.nanoTime()<deadline)Thread.onSpinWait();
        check(provider.performanceSnapshot().misses()==2,"new generation admitted");
        WorldPipeline.release.countDown();
        replacement.get(5,TimeUnit.SECONDS);
        try {first.join();throw new AssertionError("old caller should be cancelled");}
        catch(java.util.concurrent.CompletionException expected){check(expected.getCause() instanceof java.util.concurrent.CancellationException,"cancellation cause");}
        WorldPipeline.entered=null;WorldPipeline.release=null;
        check((LocalTerrainProvider.legacySampling() ? provider.performanceSnapshot().fullTiles()
                : provider.performanceSnapshot().partialTiles())==1,"only replacement published");
        long misses=provider.performanceSnapshot().misses();provider.fetchGroundHeightmap(0,0,16,16);
        check(provider.performanceSnapshot().misses()==misses,"replacement remains cached");
        if (Boolean.getBoolean("td.inference.requestTelemetry") && LocalTerrainProvider.legacySampling())
            check(provider.performanceSnapshot().requestTelemetry().fullCompleted().count() == 1,
                    "cancelled pre-clear full task is not reported as completed telemetry");
    }

    private static void boundedPartialCache(LocalTerrainProvider provider) {
        LocalTerrainProvider.clearCache();provider.resetPerformanceMetrics();
        for(int i=0;i<520;i++)provider.fetchGroundHeightmap(0,i*16,16,i*16+16);
        check(provider.performanceSnapshot().partialTiles()==512,"partial cache bounded");
        check(provider.performanceSnapshot().evictions()==8,"evictions counted");
        check(provider.performanceSnapshot().referenceMisses()==33,"520 ground subtiles reuse 33 original reference tiles");
        check(provider.performanceSnapshot().referenceTiles()<=8,"native reference entry bound");
    }

    private static void referenceCacheReuseAndBound(LocalTerrainProvider provider) {
        LocalTerrainProvider.clearCache();provider.resetPerformanceMetrics();
        provider.fetchGroundHeightmap(0,0,16,16);
        provider.fetchGroundHeightmap(0,16,16,32);
        var afterGround = provider.performanceSnapshot();
        check(afterGround.referenceHits()==1 && afterGround.referenceMisses()==1,
                "adjacent ground reads share one height reference: hits=" + afterGround.referenceHits()
                        + " misses=" + afterGround.referenceMisses());
        provider.fetchBiomeHeightmap(0,0,16,16);
        provider.fetchGroundHeightmap(0,32,16,48);
        var afterBiome = provider.performanceSnapshot();
        check(afterBiome.referenceMisses()==1 && afterBiome.referenceHits()==2,
                "climate upgrades the retained ground reference and remains reusable by height-only callers: hits="
                        + afterBiome.referenceHits() + " misses=" + afterBiome.referenceMisses());
        for(int i=1;i<5;i++)provider.fetchBiomeHeightmap(0,i*256,16,i*256+16);
        var metrics=provider.performanceSnapshot();
        check(metrics.referenceBytes()<=32L*1024*1024 && metrics.referenceTiles()<=8,"native reference retained memory bounded");
        check(metrics.referenceEvictions()>0,"native reference byte-limit evictions counted");
        provider.resetPerformanceMetrics();
        check(provider.performanceSnapshot().referenceMisses()==0 && provider.performanceSnapshot().referenceBytes()==metrics.referenceBytes(),
                "reset metrics preserves cache residency");
        LocalTerrainProvider.clearCache();
        check(provider.performanceSnapshot().referenceBytes()==0 && provider.performanceSnapshot().referenceTiles()==0,
                "cache invalidation drops native reference planes");
    }

    private static void exactPartialParity(LocalTerrainProvider provider) {
        exactPartialParity(provider, false);
        exactPartialParity(provider, true);
    }

    private static void exactPartialParity(LocalTerrainProvider provider, boolean wetlandFixture) {
        WorldPipeline.wetlandFixture = wetlandFixture;
        try {
        for(int scale=1;scale<=6;scale++) {
            WorldScaleManager.scale=scale;LocalTerrainProvider.clearCache();
            // Partial first so a full cache hit cannot disguise a sparse-path difference.
            var ground=provider.fetchGroundHeightmap(-256,240,-240,256);
            var biome=provider.fetchBiomeHeightmap(-256,240,-240,256);
            var full=provider.fetchHeightmap(-256,0,0,256);
            int wetlandColumns = 0;
            for(int r=0;r<16;r++)for(int c=0;c<16;c++) {
                check(ground.heightmap[r][c]==full.heightmap[r][240+c],"ground scale="+scale);
                check(biome.heightmap[r][c]==full.heightmap[r][240+c],"biome ground scale="+scale);
                check(waterLevel(ground, r, c)==waterLevel(full, r, 240+c),
                        "ground wetland water scale="+scale);
                check(waterLevel(biome, r, c)==waterLevel(full, r, 240+c),
                        "biome wetland water scale="+scale);
                if (waterLevel(full, r, 240+c) != 0) wetlandColumns++;
                check(biome.biomeIds[r][c]==full.biomeIds[r][240+c],"vanilla scale="+scale);
                check(biome.terralithBiomeIds[r][c]==full.terralithBiomeIds[r][240+c],"terralith scale="+scale);
                check(biome.ecology.terrainBiomeId(c,r)==full.ecology.terrainBiomeId(c+240,r),"ecology terrain scale="+scale);
                check(biome.ecology.sample(c,r).equals(full.ecology.sample(c+240,r)),"ecology fields scale="+scale);
            }
            if (wetlandFixture)
            {
                int coreX = 248, coreZ = 8;
                var core = full.ecology.sample(coreX, coreZ);
                check(wetlandColumns > 0, "wetland fixture exercises shaped water scale=" + scale
                        + " for full/partial/fast-ground parity: height=" + full.heightmap[coreZ][coreX]
                        + " water=" + waterLevel(full, coreZ, coreX) + " wet=" + core.wetness()
                        + " moisture=" + core.moisture() + " slope=" + core.slope()
                        + " " + wetlandContext(provider, scale));
            }
        }
        } finally { WorldPipeline.wetlandFixture = false; }
        WorldScaleManager.scale=1;
    }

    private static void naturalTerrainOptOut(LocalTerrainProvider provider) {
        WorldScaleManager.scale = 1;
        WorldPipeline.wetlandFixture = true;
        try {
            WorldScaleManager.naturalTerrain = true;
            LocalTerrainProvider.init(321); LocalTerrainProvider.clearCache();
            var enabled = provider.fetchHeightmap(-256, 0, 0, 256);
            check(waterColumns(enabled) > 0, "natural terrain fixture is shaped before opt-out");

            WorldScaleManager.naturalTerrain = false;
            LocalTerrainProvider.init(321); LocalTerrainProvider.clearCache();
            var disabled = provider.fetchHeightmap(-256, 0, 0, 256);
            check(disabled.wetlandWaterLevels == null, "natural-terrain opt-out leaves no wetland water plane");
            check(disabled.heightmap[8][248] == 32,
                    "natural-terrain opt-out retains the fixture's raw core height");
            check(!Arrays.deepEquals(enabled.heightmap, disabled.heightmap),
                    "natural-terrain opt-out restores original unshaped heights");

            WorldScaleManager.naturalTerrain = true;
            LocalTerrainProvider.init(321); LocalTerrainProvider.clearCache();
            var restored = provider.fetchHeightmap(-256, 0, 0, 256);
            check(Arrays.deepEquals(enabled.heightmap, restored.heightmap)
                            && Arrays.deepEquals(enabled.wetlandWaterLevels, restored.wetlandWaterLevels),
                    "re-enabling natural terrain at init restores deterministic wetland shaping");
        } finally {
            WorldPipeline.wetlandFixture = false;
            WorldScaleManager.naturalTerrain = true;
            LocalTerrainProvider.init(321); LocalTerrainProvider.clearCache();
        }
    }

    private static void recentTileBoundariesAndInvalidation(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        var first = provider.fetchHeightmap(-16, -16, 0, 0);
        for (int i = 0; i < 1000; i++) check(provider.fetchHeightmap(-16, -16, 0, 0) == first, "recent identity");
        check(provider.performanceSnapshot().hits() == 1000, "every recent hit counted exactly");
        check(provider.fetchHeightmap(-15, -16, 0, 0) != first, "i1 participates in recent key");
        provider.fetchHeightmap(-16, -16, 0, 0);
        check(provider.fetchHeightmap(-16, -15, 0, 0) != first, "j1 participates in recent key");
        provider.fetchHeightmap(-16, -16, 0, 0);
        check(provider.fetchHeightmap(-16, -16, 1, 0) != first, "i2 participates in recent key");
        provider.fetchHeightmap(-16, -16, 0, 0);
        check(provider.fetchHeightmap(-16, -16, 0, 1) != first, "j2 participates in recent key");
        for (int scale = 2; scale <= 6; scale++) {
            WorldScaleManager.scale = scale;
            var scaled = provider.fetchHeightmap(-16, -16, 0, 0);
            check(scaled != first, "scale participates in recent key");
            check(provider.fetchHeightmap(-16, -16, 0, 0) == scaled, "scaled recent identity");
        }
        WorldScaleManager.scale = 1;
        check(provider.fetchHeightmap(-16, -16, 0, 0) == first, "map fallback returns original scale");
        CompletableFuture.runAsync(LocalTerrainProvider::clearCache).get(5, TimeUnit.SECONDS);
        check(provider.fetchHeightmap(-16, -16, 0, 0) != first, "other thread clear invalidates recent entry");
        provider.resetPerformanceMetrics();
        provider.fetchHeightmap(-16, -16, 0, 0);
        check(provider.performanceSnapshot().hits() == 1, "metrics reset retains recent tile but resets count");
    }

    private static void recentTileEvictionAndRecency(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache();
        var first = provider.fetchHeightmap(0, 0, 16, 16);
        var field = LocalTerrainProvider.class.getDeclaredField("CACHE_CLOCK"); field.setAccessible(true);
        var clock = (java.util.concurrent.atomic.AtomicLong) field.get(provider);
        long before = clock.get();
        for (int i = 0; i < 128; i++) provider.fetchHeightmap(0, 0, 16, 16);
        check(clock.get() > before && clock.get() <= before + 3, "recent hits periodically refresh approximate LRU");
        CompletableFuture.runAsync(() -> {
            for (int i = 1; i <= 80; i++) provider.fetchHeightmap(0, i * 16, 16, i * 16 + 16);
        }).get(20, TimeUnit.SECONDS);
        check(provider.performanceSnapshot().evictions() > 0, "full cache eviction exercised");
        check(provider.fetchHeightmap(0, 0, 16, 16) != first, "eviction on another thread invalidates recent entry");
    }

    private static void previewIsolation(LocalTerrainProvider gameplay) {
        var original = gameplay.fetchHeightmap(0, 0, 16, 16);
        LocalTerrainProvider.HeightmapData[] previewData = new LocalTerrainProvider.HeightmapData[1];
        LocalTerrainProvider[] previewProvider = new LocalTerrainProvider[1];
        try (var preview = LocalTerrainProvider.createPreviewSession(51, 2)) {
            preview.run(() -> {
                previewProvider[0] = LocalTerrainProvider.getInstance();
                previewData[0] = previewProvider[0].fetchHeightmap(0, 0, 16, 16);
                check(previewData[0] != original, "preview never returns gameplay recent entry");
                check(previewProvider[0].fetchHeightmap(0, 0, 16, 16) == previewData[0], "preview own cache reused");
            });
        }
        expectClosed(() -> previewProvider[0].fetchHeightmap(0, 0, 16, 16));
        check(gameplay.fetchHeightmap(0, 0, 16, 16) == original, "preview leaves gameplay cache untouched");
    }

    private static void providerLifecycle(LocalTerrainProvider provider) {
        LocalTerrainProvider.init(7);
        var first = provider.fetchHeightmap(0, 0, 16, 16);
        LocalTerrainProvider.init(8);
        var changed = provider.fetchHeightmap(0, 0, 16, 16);
        check(first != changed && first.heightmap[0][0] != changed.heightmap[0][0], "seed switch invalidates recent data");
        LocalTerrainProvider.shutdownGameplay();
        expectClosed(() -> provider.fetchHeightmap(0, 0, 16, 16));
        expectClosed(() -> provider.fetchGroundHeightmap(0, 0, 16, 16));
        LocalTerrainProvider.beginGameplay(); LocalTerrainProvider.init(8);
        var reopened = LocalTerrainProvider.getInstance();
        var fresh = reopened.fetchHeightmap(0, 0, 16, 16);
        check(reopened != provider && fresh != changed, "same-seed reopen uses new provider and data");
        check(fresh.heightmap[0][0] == changed.heightmap[0][0], "same seed preserves terrain");
        expectClosed(() -> provider.fetchHeightmap(0, 0, 16, 16));
    }

    /** Ground-only reads must retain full-tile coordinate context without climate work. */
    private static void groundOnlyProfileParity(LocalTerrainProvider provider) throws Exception {
        System.setProperty("td.inference.legacySampling", "true");
        WorldScaleManager.fastGroundSampling = true;
        LocalTerrainProvider.init(91);
        fastGroundWaterParity(provider, false);
        fastGroundWaterParity(provider, true);
        WorldScaleManager.scale = 1;
        LocalTerrainProvider.clearCache();
        int fullCrops = WorldPipeline.cropCalls.get();
        var fullGround = provider.fetchGroundHeightmap(0, 0, 256, 256);
        check(fullGround == provider.fetchGroundHeightmap(0, 0, 256, 256), "repeated fast full-tile ground keeps identity");
        check(WorldPipeline.cropCalls.get() == fullCrops + 1, "repeated fast full-tile ground reuses recent hint");
        provider.fetchHeightmap(0, 0, 256, 256);
        int afterFullPromotion = WorldPipeline.cropCalls.get();
        provider.fetchGroundHeightmap(0, 0, 16, 16);
        check(WorldPipeline.cropCalls.get() == afterFullPromotion, "ground crop reuses promoted complete tile");
        LocalTerrainProvider.clearCache();
        int crops = WorldPipeline.cropCalls.get();
        var first = CompletableFuture.supplyAsync(() -> provider.fetchGroundHeightmap(0, 0, 16, 16));
        var second = CompletableFuture.supplyAsync(() -> provider.fetchGroundHeightmap(0, 0, 16, 16));
        check(first.get(5, TimeUnit.SECONDS).heightmap[0][0] == second.get(5, TimeUnit.SECONDS).heightmap[0][0],
                "same fast-ground bounds share one complete result");
        check(WorldPipeline.cropCalls.get() == crops + 1, "one crop request for same fast-ground bounds");
        LocalTerrainProvider.clearCache();
        crops = WorldPipeline.cropCalls.get();
        var afterClear = provider.fetchGroundHeightmap(0, 0, 16, 16);
        check(afterClear.heightmap[0][0] == first.get().heightmap[0][0]
                        && WorldPipeline.cropCalls.get() == crops + 1,
                "fast-ground invalidation recomputes same-bounds result");
        queuedBackgroundGroundYieldsToForegroundFull(provider);
        WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
        var stale = CompletableFuture.supplyAsync(() -> provider.fetchGroundHeightmap(288, 288, 304, 304));
        check(WorldPipeline.entered.await(5, TimeUnit.SECONDS), "fast-ground pending fixture entered");
        LocalTerrainProvider.clearCache();
        WorldPipeline.release.countDown();
        try { stale.join(); throw new AssertionError("cleared fast-ground pending result escaped"); }
        catch (java.util.concurrent.CompletionException expected) {
            check(expected.getCause() instanceof java.util.concurrent.CancellationException, "fast-ground clear cancels stale pending result");
        }
        WorldPipeline.entered = null; WorldPipeline.release = null;
        int[] sampled = provider.withSamplingBinding(() -> new int[] {
                LocalTerrainProvider.scopedGroundHeight(-1, -1), LocalTerrainProvider.scopedGroundHeight(-1, -1)});
        check(sampled[0] != Integer.MIN_VALUE && sampled[0] == sampled[1], "sampling cursor falls back to a stable complete tile");
        WorldScaleManager.fastGroundSampling = false;
        LocalTerrainProvider.init(91);
    }

    private static void fastGroundWaterParity(LocalTerrainProvider provider, boolean wetlandFixture) {
        WorldPipeline.wetlandFixture = wetlandFixture;
        try {
        for (int scale = 1; scale <= 6; scale++) {
            WorldScaleManager.scale = scale;
            LocalTerrainProvider.clearCache();
            int climates = WorldPipeline.climateCalls.get();
            int groundZ = wetlandFixture ? -256 : -16;
            int groundEndZ = wetlandFixture ? -240 : 0;
            int fullRow = wetlandFixture ? 0 : 240;
            var ground = provider.fetchGroundHeightmap(groundZ, 240, groundEndZ, 256);
            check(WorldPipeline.climateCalls.get() == climates, "fast ground avoids climate scale=" + scale);
            var full = provider.fetchHeightmap(-256, 0, 0, 256);
            check(full.ecology != null && full.biomeIds.length == 256, "full after ground remains complete scale=" + scale);
            int wetlandColumns = 0;
            for (int r = 0; r < 16; r++) for (int c = 0; c < 16; c++) {
                check(ground.heightmap[r][c] == full.heightmap[fullRow + r][240 + c],
                        "fast ground/full parity scale=" + scale);
                check(waterLevel(ground, r, c) == waterLevel(full, fullRow + r, 240 + c),
                        "fast ground wetland water scale=" + scale);
                if (waterLevel(full, fullRow + r, 240 + c) != 0) wetlandColumns++;
            }
            if (wetlandFixture)
                check(wetlandColumns > 0, "fast ground fixture exercises shaped water scale=" + scale);
        }
        } finally { WorldPipeline.wetlandFixture = false; }
    }

    /** The sampler cursor must preserve the fast-ground result, including its own nested scope. */
    private static void fastGroundCursorParity(LocalTerrainProvider provider) throws Exception {
        System.setProperty("td.inference.legacySampling", "true");
        WorldScaleManager.fastGroundSampling = true;
        WorldScaleManager.scale = 1;
        LocalTerrainProvider.init(123);
        LocalTerrainProvider.clearCache();
        provider.withSamplingBinding(() -> {
            int[][] points = {{-257, -257}, {-256, -1}, {-1, -256}, {-1, -1},
                    {0, 0}, {255, 255}, {256, 256}};
            for (int[] point : points) {
                int x = point[0], z = point[1];
                int sx = Math.floorDiv(x, 256) * 256, sz = Math.floorDiv(z, 256) * 256;
                var tile = provider.fetchGroundHeightmap(sz, sx, sz + 256, sx + 256);
                check(LocalTerrainProvider.scopedGroundHeight(x, z) == tile.heightmap[z - sz][x - sx],
                        "fast cursor exact at signed tile boundary");
            }
            for (int scale = 2; scale <= 6; scale++) {
                WorldScaleManager.scale = scale;
                var tile = provider.fetchGroundHeightmap(-256, -256, 0, 0);
                check(LocalTerrainProvider.scopedGroundHeight(-1, -1) == tile.heightmap[255][255],
                        "fast cursor exact after scale change=" + scale);
            }
            WorldScaleManager.scale = 1;
            LocalTerrainProvider.scopedGroundHeight(0, 0);
            long before = WorldPipeline.cropCalls.get();
            LocalTerrainProvider.clearCache();
            LocalTerrainProvider.scopedGroundHeight(0, 0);
            check(WorldPipeline.cropCalls.get() == before + 1, "fast cursor clear discards scoped entry");

            LocalTerrainProvider.scopedGroundHeight(0, 0);
            before = WorldPipeline.cropCalls.get();
            try {
                provider.withSamplingBinding(() -> {
                    LocalTerrainProvider.scopedGroundHeight(256, 0);
                    throw new IllegalStateException("expected nested sampler failure");
                });
                throw new AssertionError("nested sampler failure swallowed");
            } catch (IllegalStateException expected) { }
            long hitsBeforeRestore = provider.performanceSnapshot().hits();
            LocalTerrainProvider.scopedGroundHeight(0, 0);
            check(WorldPipeline.cropCalls.get() == before + 1,
                    "nested fast cursor restoration retains outer tile after failure");
            check(provider.performanceSnapshot().hits() == hitsBeforeRestore,
                    "restored outer cursor bypasses the provider cache lookup");
            return null;
        });
        check(LocalTerrainProvider.scopedGroundHeight(0, 0) == Integer.MIN_VALUE,
                "fast cursor removed after outer scope");
        WorldScaleManager.fastGroundSampling = false;
        WorldScaleManager.scale = 1;
        LocalTerrainProvider.init(91);
    }

    private static void requestTelemetry(LocalTerrainProvider provider) throws Exception {
        System.setProperty("td.inference.legacySampling", "true");
        WorldScaleManager.fastGroundSampling = true;
        WorldScaleManager.scale = 1;
        LocalTerrainProvider.init(1234);
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        provider.withRequestOrigin(LocalTerrainProvider.RequestOrigin.STRUCTURE,
                () -> provider.fetchGroundHeightmap(0, 0, 16, 16));
        var afterGround = provider.performanceSnapshot().requestTelemetry();
        check(afterGround.enabled() && afterGround.groundCompleted().count() == 1,
                "telemetry records successful fast-ground completion");
        check(afterGround.origins().stream().filter(row -> row.origin() == LocalTerrainProvider.RequestOrigin.STRUCTURE)
                .findFirst().orElseThrow().ground().count() == 1, "telemetry captures admission origin");
        provider.fetchHeightmap(0, 0, 256, 256);
        var upgrade = provider.performanceSnapshot().requestTelemetry();
        check(upgrade.fullCompleted().count() == 1 && upgrade.groundToFullUpgrade().count() == 1,
                "ground-to-full remains a separately classified capability upgrade");
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        for (int tile = 0; tile < 70; tile++) provider.fetchGroundHeightmap(0, tile * 256, 16, tile * 256 + 16);
        provider.fetchGroundHeightmap(0, 0, 16, 16);
        var repeated = provider.performanceSnapshot().requestTelemetry();
        check(repeated.sameKindRepeat().count() >= 1 && repeated.sameKindRepeat().computedWindows() >= 0,
                "telemetry records repeated completed same-kind work and its actual pipeline work");
        check(repeated.historyTrackedKeys() <= 4096 && repeated.historyComplete(), "telemetry history remains bounded and covered");
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        try {
            provider.withRequestOrigin(LocalTerrainProvider.RequestOrigin.STREAMS_DEMAND, () -> {
                provider.withRequestOrigin(LocalTerrainProvider.RequestOrigin.STRUCTURE,
                        () -> provider.fetchGroundHeightmap(0, 256, 16, 272));
                throw new IllegalStateException("expected origin restoration");
            });
        } catch (IllegalStateException expected) { }
        provider.fetchGroundHeightmap(0, 512, 16, 528);
        var restored = provider.performanceSnapshot().requestTelemetry();
        check(restored.origins().stream().filter(row -> row.origin() == LocalTerrainProvider.RequestOrigin.STRUCTURE)
                .findFirst().orElseThrow().ground().count() == 1, "nested origin is retained for its admission: " + restored.origins());
        check(restored.origins().stream().filter(row -> row.origin() == LocalTerrainProvider.RequestOrigin.UNSCOPED)
                .findFirst().orElseThrow().ground().count() == 1, "origin scope restores after failure");
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
        try {
            for (int pair = 0; pair < 2; pair++) {
                int x = 768;
                var ground = CompletableFuture.supplyAsync(() -> provider.fetchGroundHeightmap(0, x, 16, x + 16));
                check(WorldPipeline.entered.await(5, TimeUnit.SECONDS), "overlap ground entered fixture");
                var full = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(0, x, 256, x + 256));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (provider.performanceSnapshot().misses() < 2 + pair * 2 && System.nanoTime() < deadline) Thread.onSpinWait();
                check(provider.performanceSnapshot().misses() == 2 + pair * 2, "same-key full admitted while ground active");
                WorldPipeline.release.countDown();
                ground.get(5, TimeUnit.SECONDS); full.get(5, TimeUnit.SECONDS);
                if (pair == 0) {
                    removeFullTile(provider, 0, x, 256, x + 256, 1);
                    WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
                }
            }
            var overlap = provider.performanceSnapshot().requestTelemetry();
            check(overlap.bothCompletedOverlap().count() == 2,
                    "two active same-key ground/full pairs record independently");
            check(overlap.bothCompletedOverlap().computedWindows()
                            == overlap.groundCompleted().computedWindows() + overlap.fullCompleted().computedWindows()
                            && overlap.bothCompletedOverlap().executionNanos()
                            == overlap.groundCompleted().executionNanos() + overlap.fullCompleted().executionNanos(),
                    "overlap work totals include both completed tasks");
        } finally {
            WorldPipeline.release.countDown(); WorldPipeline.entered = null; WorldPipeline.release = null;
        }
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
        try {
            var ground = CompletableFuture.supplyAsync(() -> provider.fetchGroundHeightmap(0, 1280, 16, 1296));
            check(WorldPipeline.entered.await(5, TimeUnit.SECONDS), "failed-pair ground entered fixture");
            var failedFull = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(0, 1280, 256, 1536));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (provider.performanceSnapshot().misses() < 2 && System.nanoTime() < deadline) Thread.onSpinWait();
            check(provider.performanceSnapshot().misses() == 2, "failed full admitted against active ground");
            WorldPipeline.failClimate = true; WorldPipeline.release.countDown();
            ground.get(5, TimeUnit.SECONDS);
            try { failedFull.join(); throw new AssertionError("fixture full failure escaped"); }
            catch (java.util.concurrent.CompletionException expected) { }
            WorldPipeline.failClimate = false;
            provider.fetchHeightmap(0, 1280, 256, 1536);
            check(provider.performanceSnapshot().requestTelemetry().bothCompletedOverlap().count() == 0,
                    "failed paired full cannot arm a later retry as an overlap");
        } finally {
            WorldPipeline.failClimate = false; WorldPipeline.release.countDown();
            WorldPipeline.entered = null; WorldPipeline.release = null;
        }
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        provider.fetchGroundHeightmap(0, 1536, 16, 1552);
        insertGroundPending(provider, 0, 1536, 256, 1792, 1);
        provider.fetchHeightmap(0, 1536, 256, 1792);
        var publicationRace = provider.performanceSnapshot().requestTelemetry();
        check(publicationRace.bothCompletedOverlap().count() == 1,
                "full admitted during ground publication window inherits completed ground work");
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
        try {
            var blocker = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(-256, -256, 0, 0));
            check(WorldPipeline.entered.await(5, TimeUnit.SECONDS), "reset fixture blocker entered");
            var queuedGround = CompletableFuture.supplyAsync(() -> {
                try { return provider.withPriority(InferenceExecutor.Priority.BACKGROUND,
                        () -> provider.fetchGroundHeightmap(0, 1536, 16, 1552)); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (provider.performanceSnapshot().misses() < 2 && System.nanoTime() < deadline) Thread.onSpinWait();
            var full = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(0, 1536, 256, 1792));
            while (provider.performanceSnapshot().misses() < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
            provider.resetPerformanceMetrics();
            WorldPipeline.release.countDown();
            blocker.get(5, TimeUnit.SECONDS); full.get(5, TimeUnit.SECONDS); queuedGround.get(5, TimeUnit.SECONDS);
            check(provider.performanceSnapshot().requestTelemetry().queuedGroundReusedFull() == 0,
                    "pre-reset queued ground cannot increment the new telemetry epoch");
        } finally {
            WorldPipeline.release.countDown(); WorldPipeline.entered = null; WorldPipeline.release = null;
        }
        LocalTerrainProvider.clearCache();
        var ledgerField = LocalTerrainProvider.class.getDeclaredField("requestTelemetry");
        ledgerField.setAccessible(true);
        Object ledger = ledgerField.get(provider);
        Class<?> keyType = Class.forName(LocalTerrainProvider.class.getName() + "$CacheKey");
        Constructor<?> keyConstructor = keyType.getDeclaredConstructor(int.class, int.class, int.class, int.class, int.class);
        keyConstructor.setAccessible(true);
        Class<?> kindType = Class.forName(LocalTerrainProvider.class.getName() + "$WorkKind");
        Method admit = ledger.getClass().getDeclaredMethod("admit", keyType, long.class, kindType, boolean.class, boolean.class);
        admit.setAccessible(true);
        @SuppressWarnings({"unchecked", "rawtypes"}) Object groundKind = Enum.valueOf((Class) kindType, "GROUND");
        for (int i = 0; i <= 4096; i++)
            admit.invoke(ledger, keyConstructor.newInstance(i, 0, i + 1, 1, 1), 1L, groundKind, false, false);
        var bounded = provider.performanceSnapshot().requestTelemetry();
        check(bounded.historyTrackedKeys() == 4096 && bounded.historyDrops() >= 1 && !bounded.historyComplete(),
                "telemetry history reports bounded coverage after ledger drops");
        WorldScaleManager.fastGroundSampling = false;
        LocalTerrainProvider.init(91);
    }

    /** A queued low-priority ground request must recheck after a full tile wins the lane. */
    private static void queuedBackgroundGroundYieldsToForegroundFull(LocalTerrainProvider provider) throws Exception {
        LocalTerrainProvider.clearCache(); provider.resetPerformanceMetrics();
        WorldPipeline.entered = new CountDownLatch(1); WorldPipeline.release = new CountDownLatch(1);
        try {
            int calls = WorldPipeline.calls.get(), crops = WorldPipeline.cropCalls.get();
            var blocker = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(-256, -256, 0, 0));
            check(WorldPipeline.entered.await(5, TimeUnit.SECONDS), "priority blocker entered");
            var ground = CompletableFuture.supplyAsync(() -> {
                try { return provider.withPriority(InferenceExecutor.Priority.BACKGROUND,
                        () -> provider.fetchGroundHeightmap(0, 0, 256, 256)); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (provider.performanceSnapshot().misses() < 2 && System.nanoTime() < deadline) Thread.onSpinWait();
            check(provider.performanceSnapshot().misses() >= 2, "background ground queued behind blocker");
            var full = CompletableFuture.supplyAsync(() -> provider.fetchHeightmap(0, 0, 256, 256));
            while (provider.performanceSnapshot().misses() < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
            check(provider.performanceSnapshot().misses() >= 3, "foreground full queued after background ground");
            WorldPipeline.release.countDown();
            blocker.get(5, TimeUnit.SECONDS);
            var fullData = full.get(5, TimeUnit.SECONDS);
            check(ground.get(5, TimeUnit.SECONDS) == fullData, "foreground full tile wins queued background ground");
            check(WorldPipeline.calls.get() == calls + 2 && WorldPipeline.cropCalls.get() == crops,
                    "ground recheck performs no additional pipeline crop work");
            check(provider.performanceSnapshot().groundTiles() == 0, "ground recheck leaves no duplicate ground cache entry");
            if (Boolean.getBoolean("td.inference.requestTelemetry")) {
                var telemetry = provider.performanceSnapshot().requestTelemetry();
                check(telemetry.groundCompleted().count() == 0 && telemetry.bothCompletedOverlap().count() == 0
                                && telemetry.queuedGroundReusedFull() == 1,
                        "overtaken queued ground is not reported as a completed overlap");
                removeFullTile(provider, 0, 0, 256, 256, 1);
                provider.fetchGroundHeightmap(0, 0, 16, 16);
                check(provider.performanceSnapshot().requestTelemetry().bothCompletedOverlap().count() == 0,
                        "unrelated ground after suppressed pair cannot complete the old pair");
            }
        } finally {
            WorldPipeline.release.countDown();
            WorldPipeline.entered = null; WorldPipeline.release = null;
        }
    }

    private static void expectClosed(Runnable action) {
        try { action.run(); throw new AssertionError("closed provider returned cached data"); }
        catch (java.util.concurrent.CancellationException expected) { }
    }

    /** Removes one retained result without advancing generation, for stale-pair telemetry tests. */
    @SuppressWarnings("unchecked")
    private static void removeFullTile(LocalTerrainProvider provider, int i1, int j1, int i2, int j2, int scale)
            throws Exception {
        var cacheField = LocalTerrainProvider.class.getDeclaredField("CACHE");
        cacheField.setAccessible(true);
        var cache = (java.util.Map<Object, Object>) cacheField.get(provider);
        Class<?> keyType = Class.forName(LocalTerrainProvider.class.getName() + "$CacheKey");
        Constructor<?> constructor = keyType.getDeclaredConstructor(int.class, int.class, int.class, int.class, int.class);
        constructor.setAccessible(true);
        Object entry = cache.remove(constructor.newInstance(i1, j1, i2, j2, scale));
        check(entry != null, "fixture removes completed full tile");
        var valid = entry.getClass().getDeclaredField("valid"); valid.setAccessible(true); valid.setBoolean(entry, false);
    }

    /** Simulates the narrow post-publication/pre-finally visibility window of a ground task. */
    @SuppressWarnings("unchecked")
    private static void insertGroundPending(LocalTerrainProvider provider, int i1, int j1, int i2, int j2, int scale)
            throws Exception {
        var pendingField = LocalTerrainProvider.class.getDeclaredField("GROUND_PENDING");
        pendingField.setAccessible(true);
        var pending = (java.util.Map<Object, java.util.concurrent.FutureTask<?>>) pendingField.get(provider);
        Class<?> keyType = Class.forName(LocalTerrainProvider.class.getName() + "$CacheKey");
        Constructor<?> constructor = keyType.getDeclaredConstructor(int.class, int.class, int.class, int.class, int.class);
        constructor.setAccessible(true);
        pending.put(constructor.newInstance(i1, j1, i2, j2, scale), new java.util.concurrent.FutureTask<>(() -> null));
    }

    private static volatile long benchmarkSink;

    /** Lookup microbenchmark only: deterministic tiles are computed before timing, no ONNX or chunk generation. */
    private static void benchmarkCachedLookup() throws Exception {
        var provider = LocalTerrainProvider.getInstance();
        provider.fetchHeightmap(0, 0, 16, 16);
        int callsBefore = WorldPipeline.calls.get();
        for (int threads : new int[]{1, 4}) {
            try (var pool = Executors.newFixedThreadPool(threads)) {
                int iterations = 500_000;
                double[] samples = new double[5];
                for (int round = -3; round < samples.length; round++) {
                    var ready = new CountDownLatch(threads); var start = new CountDownLatch(1);
                    var futures = new ArrayList<Future<Long>>();
                    long hitsBefore = provider.performanceSnapshot().hits();
                    for (int thread = 0; thread < threads; thread++) futures.add(pool.submit(() -> {
                        ready.countDown(); start.await();
                        long sum = 0;
                        for (int i = 0; i < iterations; i++) sum += provider.fetchHeightmap(0, 0, 16, 16).heightmap[0][0];
                        return sum;
                    }));
                    ready.await(); long began = System.nanoTime(); start.countDown();
                    for (var future : futures) benchmarkSink += future.get();
                    long elapsed = System.nanoTime() - began;
                    check(provider.performanceSnapshot().hits() - hitsBefore == (long) threads * iterations, "concurrent hit metrics exact after workers finish");
                    if (round >= 0) samples[round] = (double) elapsed / (threads * iterations);
                }
                Arrays.sort(samples);
                System.out.printf(java.util.Locale.ROOT,
                        "BENCH cached lookup only recentTileCache=%s threads=%d median=%.2f ns/op throughput=%.2f Mops/s range=%.2f..%.2f ns/op%n",
                        System.getProperty("td.inference.recentTileCache", "true"), threads,
                        samples[2], 1000.0 / samples[2], samples[0], samples[4]);
            }
        }
        check(WorldPipeline.calls.get() == callsBefore, "benchmark only measures warmed cache hits");
    }

    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}

    private static short waterLevel(LocalTerrainProvider.HeightmapData data, int z, int x) {
        return data.wetlandWaterLevels == null ? 0 : data.wetlandWaterLevels[z][x];
    }

    private static int waterColumns(LocalTerrainProvider.HeightmapData data) {
        if (data.wetlandWaterLevels == null) return 0;
        int count = 0;
        for (short[] row : data.wetlandWaterLevels) for (short level : row)
            if (level != 0) count++;
        return count;
    }

    /** Diagnostic only: inspect the exact bounded terrain context used by the full tile. */
    private static String wetlandContext(LocalTerrainProvider provider, int scale) {
        try {
            var field = LocalTerrainProvider.class.getDeclaredField("pipeline");
            field.setAccessible(true); Object pipeline = field.get(provider);
            var get = pipeline.getClass().getDeclaredMethod("get", int.class, int.class,
                    int.class, int.class, boolean.class);
            get.setAccessible(true);
            int i1 = -256, j1 = 0, i2 = 0, j2 = 256;
            int i1n = Math.floorDiv(i1, scale), j1n = Math.floorDiv(j1, scale);
            int i2n = -Math.floorDiv(-i2, scale), j2n = -Math.floorDiv(-j2, scale);
            int halo = (int) Math.ceil((MacroBiomeContext.CONTEXT_PAD + 2f) / scale) + 2;
            int ni = i1n - halo, nj = j1n - halo, nh = i2n - i1n + 2 * halo, nw = j2n - j1n + 2 * halo;
            float[][] macro = (float[][]) get.invoke(pipeline, ni, nj, ni + nh, nj + nw, true);
            var context = MacroBiomeContext.build(macro[0], macro[1], ni, nj, nh, nw,
                    scale, 16f / scale, i1, j1, 256, 256);
            var terrain = context.shore().wetlandTerrain();
            return "plane=" + terrain.waterPlane(248, 8) + " confidence=" + terrain.basinConfidence(248, 8);
        } catch (ReflectiveOperationException failure) {
            return "context=" + failure.getClass().getSimpleName();
        }
    }
}
