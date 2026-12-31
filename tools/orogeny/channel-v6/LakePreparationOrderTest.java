package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Compare asynchronous Orogeny region preparation with the original serial plan. */
public final class LakePreparationOrderTest {
    private static final int SIDE = 64;
    private static final int MARGIN = 24;
    private static final int SCALE = 5;
    private static final int CACHE_LIMIT = 24;
    private static final int SPAN = 64;
    private static final int Z = -26, X = -29;

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static long key(int i, int j) { return ((long) i << 32) | (j & 0xffffffffL); }
    private static int row(long key) { return (int) (key >> 32); }
    private static int col(long key) { return (int) key; }

    private static final class Geometry {
        private final int size, margin, side;
        private final HashMap<Long, RiverService.Region> regions = new HashMap<>();
        private final LinkedHashSet<Long> visits = new LinkedHashSet<>();

        Geometry(int size, int margin) {
            this.size = size;
            this.margin = margin;
            this.side = size + margin * 2;
        }

        RiverService.Region visit(int i, int j) {
            long code = key(i, j);
            visits.add(code);
            return regions.computeIfAbsent(code, ignored -> {
                int top = i * size - margin, left = j * size - margin;
                byte[] kind = new byte[side * side];
                float[] ground = new float[kind.length], water = new float[kind.length];
                for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
                    int rz = Math.floorMod(z + top, size);
                    int rx = Math.floorMod(x + left, size);
                    // Lake patches run across both negative and positive region seams.
                    if ((rz <= 2 || rz >= size - 2) && (rx <= 3 || rx >= size - 3)) {
                        int p = z * side + x;
                        kind[p] = RiverMap.LAKE;
                        ground[p] = 80f + z;
                        water[p] = 100f + i - j;
                    }
                }
                var data = new RiverMap.Result(kind, new int[kind.length], water, ground);
                return new RiverService.Region(top, left, side, side, data, null, i, j, size);
            });
        }

        int check(int z, int x, int h, int w, int scale) {
            visits.clear();
            int pad = Math.max(3, scale) / scale + 1;
            int top = Math.floorDiv(z, scale) - pad, left = Math.floorDiv(x, scale) - pad;
            int bottom = Math.floorDiv(z + h - 1, scale) + pad;
            int right = Math.floorDiv(x + w - 1, scale) + pad;
            for (int i = top; i <= bottom; i++)
                for (int j = left; j <= right; j++)
                    LegacyRiverCarver.lakeRegion(this::visit, i, j, size);
            long[] expected = visits.stream().mapToLong(Long::longValue).toArray();
            long[] proposed = RiverCarver.lakeInputs(z, x, h, w, scale, size, margin);
            require(Arrays.equals(expected, proposed), "first visits at " + z + "," + x
                    + " with scale " + scale + ", size " + size + ", margin " + margin
                    + " expected " + Arrays.toString(expected) + " got " + Arrays.toString(proposed));
            return expected.length;
        }
    }

    private static int geometry() {
        int checked = 0;
        for (int[] fixture : new int[][]{{64, 0}, {64, 24}, {64, 40}, {256, 96}}) {
            Geometry geometry = new Geometry(fixture[0], fixture[1]);
            int size = fixture[0], margin = fixture[1];
            for (int scale : new int[]{1, 2, 3, 5, 6})
                for (int boundary : new int[]{-size, 0, size})
                    for (int edge : new int[]{-margin, 0, margin, size - margin})
                        for (int phase : new int[]{-1, 0, 1}) {
                            int z = scale * boundary + phase;
                            int x = scale * (-size + edge) + phase;
                            checked += geometry.check(z, x, 1, scale * 8 + 1, scale);
                        }
            checked += geometry.check(-324, -322, 50, 54, 5);
        }
        require(RiverCarver.lakeInputs(-320, -320, 641, 641, 5, 64, 24).length == 0,
                "wide windows should retain serial planning");
        return checked;
    }

    private static RiverService service() {
        var params = new RiverMap.Params();
        params.flowSteps = 12;
        params.streamQ = 0.9f;
        params.riverQ = 8f;
        params.mainQ = 30f;
        params.blockScale = SCALE;
        return new RiverService(SIDE, MARGIN, params);
    }

    private static float terrain(int z, int x) {
        double valley = 4.0 * Math.sin(z * .041);
        return (float) (180 + z * .31 + Math.abs(x - valley) * 1.2);
    }

    private static final class Inputs implements RiverService.Source {
        private final Thread owner = Thread.currentThread();
        private final List<Long> reads = new ArrayList<>();
        @Override
        public float[][] get(int i, int j, int endI, int endJ) {
            require(Thread.currentThread() == owner, "native source left the owner thread");
            int side = SIDE + 2 * MARGIN;
            require(endI - i == side && endJ - j == side
                    && Math.floorMod(i + MARGIN, SIDE) == 0
                    && Math.floorMod(j + MARGIN, SIDE) == 0, "wrong input extent");
            reads.add(key((i + MARGIN) / SIDE, (j + MARGIN) / SIDE));
            int n = side * side;
            float[] elevation = new float[n], climate = new float[5 * n];
            for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
                int k = z * side + x;
                elevation[k] = terrain(i + z, j + x);
                climate[k] = 16f;
                climate[n + k] = 5f;
                climate[2 * n + k] = 3_400f;
                climate[3 * n + k] = .3f;
            }
            return new float[][]{elevation, climate};
        }
    }

    private static short[][] heightmap(int z, int x) {
        short[][] heights = new short[SPAN][SPAN];
        for (int r = 0; r < SPAN; r++) for (int c = 0; c < SPAN; c++)
            heights[r][c] = (short) Math.floor(terrain(Math.floorDiv(z + r, SCALE), Math.floorDiv(x + c, SCALE)));
        return heights;
    }

    private static int toY(int meters) { return 62 + Math.floorDiv(meters, 6); }

    private static OrogenyWaterTile original(RiverService service, Inputs source, int z, int x) {
        var plan = LegacyRiverCarver.plan(SPAN, SPAN, z, x, SCALE, LakePreparationOrderTest::toY,
                service.regionSize(), service.trust(), (i, j) -> service.region(i, j, source));
        return plan == null ? null : plan.carve(heightmap(z, x));
    }

    private static OrogenyWaterTile prepared(RiverService service, Inputs source, int z, int x, Executor jobs) {
        service.prepareLakes(z, x, SPAN, SCALE, source, jobs);
        var plan = RiverCarver.plan(SPAN, SPAN, z, x, SCALE, LakePreparationOrderTest::toY,
                service.regionSize(), service.trust(), (i, j) -> service.region(i, j, source));
        return plan == null ? null : plan.carve(heightmap(z, x));
    }

    private static int compareWater(OrogenyWaterTile before, OrogenyWaterTile after) {
        require((before == null) == (after == null), "river presence changed");
        if (before == null) return 0;
        require(before.minZ == after.minZ && before.minX == after.minX
                && before.height == after.height && before.width == after.width,
                "different river bounds");
        require(Arrays.deepEquals(before.surfaceY, after.surfaceY)
                && Arrays.deepEquals(before.waterY, after.waterY)
                && Arrays.deepEquals(before.downstreamX, after.downstreamX)
                && Arrays.deepEquals(before.downstreamZ, after.downstreamZ)
                && Arrays.deepEquals(before.isLake, after.isLake)
                && Arrays.deepEquals(before.nearMouth, after.nearMouth), "river blocks changed");
        int wet = 0;
        for (int z = 0; z < before.height; z++) for (int x = 0; x < before.width; x++) {
            require(Float.floatToRawIntBits(before.channelOffset[z][x]) == Float.floatToRawIntBits(after.channelOffset[z][x]),
                    "channel offset changed at " + z + "," + x);
            require(Float.floatToRawIntBits(before.channelWidth[z][x]) == Float.floatToRawIntBits(after.channelWidth[z][x]),
                    "channel width changed at " + z + "," + x);
            if (before.waterY[z][x] != OrogenyWaterTile.NONE) wet++;
        }
        return wet;
    }

    private static void history(Inputs before, Inputs after, RiverService serial, RiverService proposed) {
        require(before.reads.equals(after.reads), "model request order changed: "
                + before.reads + " vs " + after.reads);
        Set<Long> known = new LinkedHashSet<>(before.reads);
        for (long k : known) require(
                serial.isCached(row(k), col(k)) == proposed.isCached(row(k), col(k)),
                "different LRU contents at " + row(k) + "," + col(k));
    }

    private static void await(CountDownLatch gate) {
        try { require(gate.await(10, TimeUnit.SECONDS), "second worker did not finish"); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) {
        int geometryVisits = geometry();
        long[] expected = RiverCarver.lakeInputs(Z, X, SPAN, SPAN, SCALE, SIDE, MARGIN);
        require(expected.length >= 3, "fixture must touch at least three regions");
        var serial = service();
        var proposed = service();
        var before = new Inputs();
        var after = new Inputs();
        int wet = 0;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var sequence = new AtomicInteger();
            var finished = new ConcurrentLinkedQueue<Integer>();
            var secondDone = new CountDownLatch(1);
            Executor outOfOrder = job -> {
                int turn = sequence.getAndIncrement();
                workers.execute(() -> {
                    if (turn == 0) await(secondDone);
                    try { job.run(); }
                    finally {
                        finished.add(turn);
                        if (turn == 1) secondDone.countDown();
                    }
                });
            };
            wet += compareWater(original(serial, before, Z, X), prepared(proposed, after, Z, X, outOfOrder));
            require(!finished.isEmpty() && finished.peek() != 0, "did not reorder worker completion");
            history(before, after, serial, proposed);
            require(before.reads.subList(0, expected.length).equals(Arrays.stream(expected).boxed().toList()),
                    "serial plan's first model reads differ from lakeInputs");
            for (int[] pos : new int[][]{{-320, -320}, {-316, -34}, {-33, 287}, {1, -64}, {Z, X}}) {
                wet += compareWater(original(serial,before,pos[0],pos[1]),
                        prepared(proposed,after,pos[0],pos[1],workers));
                history(before, after, serial, proposed);
            }

            serial = service();
            proposed = service();
            before = new Inputs();
            after = new Inputs();
            long victim = expected[1];
            serial.region(row(victim), col(victim), before);
            proposed.region(row(victim), col(victim), after);
            for (int i = 0; i < CACHE_LIMIT - 1; i++) {
                serial.region(30 + i, 20, before);
                proposed.region(30 + i, 20, after);
            }
            require(serial.isCached(row(victim), col(victim)) && proposed.isCached(row(victim), col(victim)),
                    "test must begin with a full cache and its oldest key among the upcoming inputs");
            wet += compareWater(original(serial,before,Z,X), prepared(proposed,after,Z,X,workers));
            history(before, after, serial, proposed);
            require(before.reads.size() > CACHE_LIMIT + 1 && before.reads.indexOf(victim) == 0
                    && before.reads.lastIndexOf(victim) > CACHE_LIMIT,
                    "earlier async miss must evict the later cached input");
            final int beforeWide = after.reads.size();
            proposed.prepareLakes(-320,-320,641,SCALE,after,workers);
            require(after.reads.size() == beforeWide, "wide request must bypass eager model reads");

            // A recency change can be invisible until the next eviction. Flush one
            // new key at a time, verifying the evicted key after every insertion.
            for (int i = 0; i < CACHE_LIMIT; i++) {
                serial.region(-45 - i, 43, before);
                proposed.region(-45 - i, 43, after);
                history(before, after, serial, proposed);
            }
        }
        require(wet > 0, "no real river water was compared");
        System.out.println("PASS first accesses=" + geometryVisits + " wet blocks=" + wet
                + " ordered model reads with >24 distinct regions and reordered workers");
    }
}
