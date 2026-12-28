package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverTiles.*;

/** A single owner of I/O and inference requests per world. Never waits on a chunk. */
final class SurfaceRiverAtlas implements AutoCloseable {
    static final int PLAN_LIMIT = 48, PENDING_LIMIT = 128;
    private static final int STORED_SIDE = CORE + 2;
    private final SurfaceRiverTiles store;
    private final SurfaceRiverTerrain.Height height;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("TD surface river atlas").factory());
    private final LinkedHashMap<Long, Core> ready = new LinkedHashMap<>(PLAN_LIMIT, .75f, true);
    private final LinkedHashMap<Long, CompletableFuture<Core>> pending = new LinkedHashMap<>();
    private long builds, reuses;
    private volatile long sourceNanos, planningNanos;
    private volatile boolean closed;

    SurfaceRiverAtlas(SurfaceRiverTiles store, SurfaceRiverTerrain.Height height) {
        this.store = store;
        this.height = height;
    }

    int span() { return CORE * store.settings.scale(); }
    int version() { return store.version; }
    long seed() { return store.settings.seed(); }

    long key(int x, int z) {
        int step = span();
        return ((long) Math.floorDiv(x, step) << 32) ^ (Math.floorDiv(z, step) & 0xffffffffL);
    }

    record Core(int x, int z, Settings settings, SurfaceRiverTerrain.Height height,
                short[] meters, SurfaceRiverPlan plan, SurfaceLakes lakes) {
        int ground(int blockX, int blockZ) {
            short m = SurfaceRiverTerrain.interpolate(meters, x - 1, z - 1, STORED_SIDE, blockX, blockZ, settings.scale());
            return height.boundary(m, settings.scale(), settings.profile()) - 1;
        }
        boolean touchesChunk(int cx, int cz) { return plan.touchesChunk(cx, cz) || lakes.touchesChunk(cx, cz); }

        RiverGeometry.Column column(int blockX, int blockZ) {
            int ground = ground(blockX, blockZ);
            return combine(blockX, blockZ, plan.column(blockX, blockZ, ground));
        }

        RiverGeometry.Column combine(int bx, int bz, RiverGeometry.Column river) {
            int original = river.originalGroundY();
            int level = lakes.surface(bx, bz, original);
            boolean flowing = river.active() && river.waterY() > river.groundY();
            if (level <= 0) {
                int head = river.active() ? lakes.backwater(bx, bz) : 0;
                if (flowing) {
                    // Only submerged reaches lose their current. Keep the riverbed
                    // and all upstream water above the head of the lake.
                    if (head == 0 || river.waterY() >= head) return river;
                    return new RiverGeometry.Column(true, river.groundY(), head, original, 0, river.sealY());
                }
                int rim = Math.max(-level, head);
                if (rim == 0 || level == 0 && river.groundY() >= rim) return river;
                int bank = Math.max(rim, river.active() ? river.groundY() : original);
                return new RiverGeometry.Column(true, bank, Integer.MIN_VALUE, original, 0, rim - 2);
            }
            int bed = Math.min(level - 1, flowing ? river.groundY() : original);
            if (!flowing) bed = lakes.deltaBed(bx, bz, bed, level);
            return new RiverGeometry.Column(true, bed, level, original, 0, bed - 2);
        }

        // Include the lowest adjoining bed in the seal. A cave that intersects
        // a steep shore can open into the side of the lake well below its rim.
        int liner(int bx, int bz, int seal) {
            int i = Math.floorDiv(bx, settings.scale()) - x + 1;
            int j = Math.floorDiv(bz, settings.scale()) - z + 1;
            short min = Short.MAX_VALUE;
            for (int v = j - 1; v <= j + 1; v++) for (int u = i - 1; u <= i + 1; u++)
                min = (short) Math.min(min, meters[v * STORED_SIDE + u]);
            return Math.min(seal, height.boundary(min, settings.scale(), settings.profile()) - 2);
        }
    }

    /** Copy references to completed immutable cores without promoting, loading or planning anything. */
    synchronized java.util.function.IntBinaryOperator horizonGround() {
        var tiles = Map.copyOf(ready);
        return (x, z) -> {
            Core core = tiles.get(key(x, z));
            if (core == null) return Integer.MIN_VALUE;
            return horizonGround(core.column(x, z));
        };
    }

    static int horizonGround(RiverGeometry.Column column) {
        if (column.waterY() > column.groundY()) return 0x40000000 | (column.waterY() + 1);
        return column.groundY() < 62 ? (0x40000000 | 63) : column.groundY() + 1;
    }

    synchronized java.util.List<SurfaceLakes.Lake> knownLakes() {
        return ready.values().stream().flatMap(c -> c.lakes.lakes().stream()).toList();
    }

    synchronized Core cached(long key) {
        Core core = ready.get(key);
        if (core != null) reuses++;
        return core;
    }

    /** No wait under a lock. Multiple chunk steps subscribe to the same immutable result. */
    synchronized CompletableFuture<Core> request(long key) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException("River atlas closed"));
        Core core = cached(key);
        if (core != null) return CompletableFuture.completedFuture(core);
        var queued = pending.get(key);
        if (queued != null) {
            reuses++;
            return queued;
        }
        if (pending.size() >= PENDING_LIMIT) {
            // Keep at most PENDING_LIMIT distinct planning jobs, even during long-distance searches.
            return pending.firstEntry().getValue().thenComposeAsync(ignored -> request(key));
        }
        var promise = new CompletableFuture<Core>();
        pending.put(key, promise);
        worker.execute(() -> produce(key, promise));
        return promise;
    }

    private void produce(long key, CompletableFuture<Core> promise) {
        try {
            int x = (int) (key >> 32) * CORE, z = (int) key * CORE;
            long start = System.nanoTime();
            Window input = new Window(x, z);
            var plan = InfiniteRiverPlanner.build(x, z, CORE, SPACING, store.settings.scale(), input, version(), seed());
            // The route's halo is shared by adjacent regions but is never retained by the plan.
            short[] meters = new short[STORED_SIDE * STORED_SIDE];
            for (int j = 0; j < STORED_SIDE; j++) for (int i = 0; i < STORED_SIDE; i++) {
                meters[j * STORED_SIDE + i] = (short) input.meters(x + i - 1, z + j - 1);
            }
            var lakes = version() >= SurfaceRiverTiles.LAKES
                    ? SurfaceLakes.plan(x, z, CORE, store.settings.scale(), input,
                            version() >= SurfaceRiverTiles.DELTAS, version() >= SurfaceRiverTiles.CONNECTED)
                    : SurfaceLakes.EMPTY;
            Core core = new Core(x, z, store.settings, height, meters, plan, lakes);
            sourceNanos += input.sourceTime;
            planningNanos += System.nanoTime() - start - input.sourceTime;
            synchronized (this) {
                if (closed) throw new CancellationException("River atlas closed");
                ready.put(key, core);
                if (ready.size() > PLAN_LIMIT) ready.pollFirstEntry();
                builds++;
                pending.remove(key);
            }
            promise.complete(core);
        } catch (Throwable error) {
            synchronized (this) { pending.remove(key); }
            promise.completeExceptionally(error);
        }
    }

    private final class Window implements InfiniteRiverPlanner.Terrain {
        private final int tx, tz, count;
        private final Tile[] tiles;
        private long sourceTime;
        Window(int x, int z) {
            int halo = InfiniteRiverPlanner.HALO;
            tx = Math.floorDiv(x - halo, SIDE);
            tz = Math.floorDiv(z - halo, SIDE);
            count = Math.floorDiv(x + CORE + halo - 1, SIDE) - tx + 1;
            tiles = new Tile[count * count];
        }

        private Tile at(int x, int z) {
            int i = Math.floorDiv(x, SIDE) - tx, j = Math.floorDiv(z, SIDE) - tz;
            if (i < 0 || j < 0 || i >= count || j >= count)
                throw new IndexOutOfBoundsException("River planner exceeded the frozen halo at " + x + ", " + z);
            int index = j * count + i;
            if (tiles[index] == null) {
                if (closed) throw new CancellationException("River atlas closed");
                long start = System.nanoTime();
                try {
                    tiles[index] = store.get(tx + i, tz + j);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
                sourceTime += System.nanoTime() - start;
            }
            return tiles[index];
        }

        @Override public int resolution() { return store.settings.resolution(); }
        @Override public int meters(int x, int z) {
            return at(x, z).meters()[Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE)];
        }
        @Override public double runoff(int x, int z) {
            int i = Math.floorMod(x, SIDE) / SPACING, j = Math.floorMod(z, SIDE) / SPACING;
            return at(x, z).runoff()[j * WEIGHT_SIDE + i];
        }
    }

    synchronized Map<String, Long> metrics() {
        long tiles = store.resident;
        return Map.of("tilesLoaded", store.loaded, "tilesGenerated", store.generated, "plansBuilt", builds,
                "plansReused", reuses, "residentPlans", (long) ready.size(), "residentTiles", tiles,
                "retainedTerrainBytes", tiles * TILE_BYTES + 2L * STORED_SIDE * STORED_SIDE * ready.size()
                        + ready.values().stream().mapToLong(c -> c.lakes.bytes()).sum(),
                "pendingPlans", (long) pending.size(), "sourceMillis", sourceNanos / 1_000_000L,
                "planningMillis", planningNanos / 1_000_000L);
    }

    @Override public void close() {
        Map<Long, CompletableFuture<Core>> jobs;
        synchronized (this) {
            closed = true;
            jobs = Map.copyOf(pending);
            pending.clear();
            ready.clear();
        }
        worker.shutdownNow();
        for (var job : jobs.values()) job.cancel(false);
    }
}
