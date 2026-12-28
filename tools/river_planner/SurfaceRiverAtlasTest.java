package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureRiverView;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class SurfaceRiverAtlasTest {
    private static final SurfaceRiverTerrain.Height HEIGHT = (m, scale, profile) -> 63 + Math.floorDiv(m * scale, 30);
    private static final SurfaceRiverTiles.Settings SETTINGS = new SurfaceRiverTiles.Settings(8984794872968810960L, 1, 1, 30, 2);

    private static void sample(int x, int z, int n, int spacing, short[] m, float[] weights) {
        if (x % n != 0 || z % n != 0 || spacing != 32) throw new AssertionError("unaligned source");
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int dx = Math.abs(Math.floorMod(x + i + 256, 512) - 256);
            m[j * n + i] = (short) (120 + Math.floorDiv(240 - z - j, 3) + dx * 3);
        }
        Arrays.fill(weights, 1.2f);
    }

    private static StructureRiverView.Bank reference(SurfaceRiverBanks.Lookup source, int x, int z) {
        int best = 128 * 128 + 1, y = Integer.MIN_VALUE;
        for (int cz = (z - 128) >> 4; cz <= (z + 128) >> 4; cz++) {
            for (int cx = (x - 128) >> 4; cx <= (x + 128) >> 4; cx++) {
                int x0 = cx << 4, z0 = cz << 4;
                int dx = x - Math.clamp(x, x0, x0 + 15), dz = z - Math.clamp(z, z0, z0 + 15);
                if (dx * dx + dz * dz >= best) continue;
                var core = source.at(x0, z0);
                if (!core.touchesChunk(cx, cz)) continue;
                for (int j = z0; j < z0 + 16; j++) for (int i = x0; i < x0 + 16; i++) {
                    int d = (x - i) * (x - i) + (z - j) * (z - j);
                    if (d >= best) continue;
                    var c = core.column(i, j);
                    if (c.active() && c.waterY() > c.groundY()) {
                        best = d;
                        y = c.waterY();
                    }
                }
            }
        }
        return y == Integer.MIN_VALUE ? StructureRiverView.NO_BANK : new StructureRiverView.Bank(Math.sqrt(best), y);
    }

    static void compare(SurfaceRiverBanks.Lookup source, int x, int z) {
        var banks = new SurfaceRiverBanks(source);
        int n = 160, found = 0;
        var expected = new StructureRiverView.Bank[n];
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            expected[i] = reference(source, x + i * 31 % 241 - 120, z + i * 53 % 241 - 120);
            if (expected[i] != StructureRiverView.NO_BANK) found++;
        }
        long old = System.nanoTime() - start;
        start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            var actual = banks.nearest(x + i * 31 % 241 - 120, z + i * 53 % 241 - 120);
            if (!actual.equals(expected[i])) throw new AssertionError("nearest bank mismatch " + i);
        }
        System.out.printf("bank: %d identical, %d with water, reference %.2f ms, indexed %.2f ms%n",
                n, found, old / 1e6, (System.nanoTime() - start) / 1e6);
        assert found > 0;
    }

    private static void verify(Path root) throws Exception {
        assert SurfaceRiverTiles.requested();
        try {
            System.setProperty("td.rivers.spacing", "32");
            assert !SurfaceRiverTiles.requested();
            System.setProperty("td.rivers.mode", "infinite");
            try {
                SurfaceRiverTiles.requested();
                throw new AssertionError("Contradictory launch settings accepted");
            } catch (IllegalArgumentException expected) { }
            System.setProperty("td.rivers.mode", "finite");
            assert !SurfaceRiverTiles.requested();
        } finally {
            System.clearProperty("td.rivers.mode");
            System.clearProperty("td.rivers.spacing");
        }
        Path directory = root.resolve("world");
        List<RiverGeometry.Segment> original;
        var calls = new AtomicInteger();
        var store = new SurfaceRiverTiles(directory, SETTINGS, (x, z, n, spacing, m, weights) -> {
            calls.incrementAndGet();
            sample(x, z, n, spacing, m, weights);
        }, true);
        assert SurfaceRiverTiles.saved(directory);
        try (var atlas = new SurfaceRiverAtlas(store, HEIGHT)) {
            assert atlas.version() == 9;
            long key = atlas.key(-1, -1);
            assert key == atlas.key(-512, -512) && key != atlas.key(0, -1);
            CompletableFuture<?>[] futures = new CompletableFuture<?>[32];
            for (int i = 0; i < futures.length; i++) futures[i] = atlas.request(key);
            CompletableFuture.allOf(futures).get(30, TimeUnit.SECONDS);
            assert atlas.metrics().get("plansBuilt") == 1;
            for (var f : futures) assert f.getNow(null) == atlas.cached(key);
            original = atlas.cached(key).plan().segments();
            assert !original.isEmpty();
            long cold = calls.get();
            var map = new HashMap<Long, SurfaceRiverAtlas.Core>();
            for (int z : new int[]{-1, 0}) for (int x : new int[]{-1, 0}) {
                long k = atlas.key(x, z);
                map.put(k, atlas.request(k).get(30, TimeUnit.SECONDS));
            }
            assert calls.get() < cold * 4;
            compare((x, z) -> map.get(atlas.key(x, z)), 0, 0);
            assert atlas.metrics().get("residentTiles") <= SurfaceRiverTiles.CAPACITY;
            assert atlas.metrics().get("residentPlans") <= SurfaceRiverAtlas.PLAN_LIMIT;
            System.out.println(atlas.metrics());
        }
        var restored = new SurfaceRiverTiles(directory, SETTINGS, (x, z, n, spacing, m, weights) -> {
            throw new AssertionError("Unexpected new terrain request");
        }, false);
        try (var atlas = new SurfaceRiverAtlas(restored, HEIGHT)) {
            assert atlas.version() == 9;
            for (int z : new int[]{0, -1}) for (int x : new int[]{0, -1}) {
                var core = atlas.request(atlas.key(x, z)).get(30, TimeUnit.SECONDS);
                if (x < 0 && z < 0) assert core.plan().segments().equals(original);
            }
            assert atlas.metrics().get("tilesGenerated") == 0;
        }
        try {
            new SurfaceRiverTiles(directory, new SurfaceRiverTiles.Settings(33L, 1, 1, 30, 2),
                    SurfaceRiverAtlasTest::sample, false);
            throw new AssertionError("Wrong seed accepted");
        } catch (IOException expected) { }
        Path saved = directory.resolve("0_0/0_0/input.bin.gz");
        byte[] valid = Files.readAllBytes(saved);
        Files.write(saved, Arrays.copyOf(valid, valid.length - 4));
        try {
            new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, false).get(0, 0);
            throw new AssertionError("Truncated terrain accepted");
        } catch (IOException expected) { }
        Files.delete(saved);
        try {
            new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, false).get(0, 0);
            throw new AssertionError("Missing saved tile was silently regenerated");
        } catch (IOException expected) { }
        // Unbounded travel must evict old data. Re-reading it must not invoke the model.
        for (int i = 1; i <= SurfaceRiverTiles.CAPACITY + 1; i++) store.get(500 + i, -500);
        assert store.resident == SurfaceRiverTiles.CAPACITY;
        int count = calls.get();
        store.get(501, -500);
        assert calls.get() == count;
    }

    // V3 through V10 persist the same terrain inputs. Only the rule version differs.
    private static void changeVersion(Path path, int expected, int replacement) throws IOException {
        byte[] data;
        try (var in = new GZIPInputStream(Files.newInputStream(path))) {
            data = in.readAllBytes();
        }
        var header = ByteBuffer.wrap(data);
        assert header.getInt(4) == expected;
        header.putInt(4, replacement);
        try (var out = new GZIPOutputStream(Files.newOutputStream(path))) {
            out.write(data);
        }
    }

    private static void lakes(Path root) throws Exception {
        var directory = root.resolve("lakes");
        var settings = new SurfaceRiverTiles.Settings(SETTINGS.seed(), 1, 1, 30, 3);
        SurfaceRiverTiles.Source source = (x, z, n, spacing, m, weights) -> {
            for (int i = 0; i < m.length; i++)
                m[i] = (short) SurfaceLakesTest.BOWL.applyAsInt(x + i % n, z + i / n);
            Arrays.fill(weights, 1.32f);
        };
        for (boolean fresh : new boolean[]{true, false}) {
            var tiles = new SurfaceRiverTiles(directory, settings, fresh ? source : (x,z,n,s,m,r) -> {
                throw new AssertionError("Recomputed a saved tile");
            }, fresh);
            try (var atlas = new SurfaceRiverAtlas(tiles, HEIGHT)) {
                assert atlas.version() == 10;
                assert atlas.horizonGround().applyAsInt(-1, 0) == Integer.MIN_VALUE;
                for (int x : fresh ? new int[]{-1, 0} : new int[]{0, -1}) {
                    var core = atlas.request(atlas.key(x, 0)).get(30, TimeUnit.SECONDS);
                    var water = core.column(x, 0);
                    assert water.waterY() == 68 && water.groundY() < water.waterY() : water;
                    assert core.touchesChunk(x >> 4, 0);
                    assert atlas.horizonGround().applyAsInt(x, 0) == (0x40000000 | 69);
                    assert core.liner(x, 0, water.sealY()) <= water.groundY() - 2;
                    if (x == 0) {
                        var river = new RiverGeometry.Column(true, 62, 64, 68, 4, 60);
                        assert core.combine(7, 0, river).waterY() == 68;
                        assert core.combine(8, 0, river).waterY() == 67;
                        assert core.combine(18, 0, river) == river;
                    }
                }
                assert atlas.knownLakes().size() == 1;
            }
        }
        var newSettings = new SurfaceRiverTiles.Settings(SETTINGS.seed(), 1, 1, 30, 4);
        for (boolean fresh : new boolean[]{true, false}) {
            var tiles = new SurfaceRiverTiles(root.resolve("deltas"), newSettings, source, fresh);
            try (var atlas = new SurfaceRiverAtlas(tiles, HEIGHT)) {
                assert atlas.version() == 11;
                var core = atlas.request(atlas.key(-1, 0)).get(30, TimeUnit.SECONDS);
                assert core.column(-1, 0).waterY() == 68;
                assert fresh || tiles.generated == 0;
            }
        }
        // Same river format, different terrain. A profile 5 world must not open profile 4 tiles.
        var cliffs = new SurfaceRiverTiles.Settings(SETTINGS.seed(), 1, 1, 30, 5);
        Path cliffDirectory = root.resolve("cliffs");
        for (boolean fresh : new boolean[]{true, false}) {
            var tiles = new SurfaceRiverTiles(cliffDirectory, cliffs, source, fresh);
            try (var atlas = new SurfaceRiverAtlas(tiles, HEIGHT)) {
                assert atlas.version() == 11;
                var core = atlas.request(atlas.key(-1, 0)).get(30, TimeUnit.SECONDS);
                assert core.column(-1, 0).waterY() == 68;
                assert fresh || tiles.generated == 0;
            }
            try {
                new SurfaceRiverTiles(fresh ? root.resolve("deltas") : cliffDirectory,
                        fresh ? cliffs : newSettings, source, false);
                throw new AssertionError("Different terrain profiles accepted the same river cache");
            } catch (IOException expected) {
                assert expected.getMessage().contains("Mismatched infinite river data");
            }
        }
        var joined = new SurfaceRiverTiles.Settings(SETTINGS.seed(), 1, 1, 30, 6);
        Path connectedDirectory = root.resolve("connected");
        for (boolean fresh : new boolean[]{true, false}) {
            var tiles = new SurfaceRiverTiles(connectedDirectory, joined, source, fresh);
            assert tiles.version == 12;
            tiles.get(0, 0);
            assert fresh || tiles.generated == 0;
            try {
                new SurfaceRiverTiles(fresh ? cliffDirectory : connectedDirectory,
                        fresh ? joined : cliffs, source, false);
                throw new AssertionError("v11 and v12 cannot share a world");
            } catch (IOException expected) {
                assert expected.getMessage().contains("Mismatched infinite river data");
            }
        }
        // An existing profile-3 marker keeps its old drainage algorithm.
        var saved = root.resolve("p3-before-lakes");
        new SurfaceRiverTiles(saved, settings, source, true);
        changeVersion(saved.resolve("infinite.bin.gz"), 10, 9);
        try (var old = new SurfaceRiverAtlas(new SurfaceRiverTiles(saved, settings, source, false), HEIGHT)) {
            assert old.version() == 9;
            assert old.request(old.key(-1, 0)).get(30, TimeUnit.SECONDS).lakes() == SurfaceLakes.EMPTY;
        }
    }

    private static void legacy(Path root, int version) throws Exception {
        Path directory = root.resolve("legacy-" + version), marker = directory.resolve("infinite.bin.gz");
        new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, true);
        changeVersion(marker, SurfaceRiverTiles.VERSION, version);
        byte[] markerBefore = Files.readAllBytes(marker);
        var old = new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, false);
        List<RiverGeometry.Segment> original;
        try (var atlas = new SurfaceRiverAtlas(old, HEIGHT)) {
            assert atlas.version() == version;
            original = atlas.request(atlas.key(0, 0)).get(30, TimeUnit.SECONDS).plan().segments();
            assert !original.isEmpty();
        }
        var reopened = new SurfaceRiverTiles(directory, SETTINGS, (x, z, n, spacing, m, weights) -> {
            throw new AssertionError("Regenerated terrain in a legacy world");
        }, false);
        try (var atlas = new SurfaceRiverAtlas(reopened, HEIGHT)) {
            assert atlas.version() == version;
            assert original.equals(atlas.request(atlas.key(0, 0)).get(30, TimeUnit.SECONDS).plan().segments());
        }
        assert Arrays.equals(markerBefore, Files.readAllBytes(marker));
        changeVersion(directory.resolve("0_0/0_0/input.bin.gz"), version, SurfaceRiverTiles.VERSION);
        try {
            new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, false).get(0, 0);
            throw new AssertionError("Mixed v" + version + "/v" + SurfaceRiverTiles.VERSION + " terrain accepted");
        } catch (IOException expected) { }
        changeVersion(marker, version, SurfaceRiverTiles.LAKES + 1);
        try {
            new SurfaceRiverTiles(directory, SETTINGS, SurfaceRiverAtlasTest::sample, false);
            throw new AssertionError("Unknown river version accepted");
        } catch (IOException expected) { }
    }

    private static void shutdown(Path root) throws Exception {
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var store = new SurfaceRiverTiles(root.resolve("closing"), SETTINGS, (x, z, side, step, meters, weights) -> {
            started.countDown();
            try {
                if (!stopped.await(10, TimeUnit.SECONDS)) throw new AssertionError("Sampler was not interrupted");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                stopped.countDown();
                throw new CancellationException("Stopped sampler");
            }
        }, true);
        try (var atlas = new SurfaceRiverAtlas(store, HEIGHT)) {
            var sampling = atlas.request(atlas.key(0, 0));
            var queued = atlas.request(atlas.key(50000, -50000));
            if (!started.await(5, TimeUnit.SECONDS)) throw new AssertionError("Sampler did not start");
            atlas.close();
            if (!stopped.await(5, TimeUnit.SECONDS)) throw new AssertionError("Sampler did not stop");
            assert sampling.isCompletedExceptionally() && queued.isCompletedExceptionally();
            assert atlas.request(0).isCompletedExceptionally() && atlas.metrics().get("pendingPlans") == 0;
        }
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("td-surface-atlas-");
        try {
            verify(temp);
            lakes(temp);
            legacy(temp, 3);
            legacy(temp, 4);
            legacy(temp, 5);
            legacy(temp, 6);
            legacy(temp, 7);
            legacy(temp, 8);
            shutdown(temp);
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
        System.out.println("SurfaceRiverAtlasTest passed");
    }
}
