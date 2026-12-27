package com.github.xandergos.terraindiffusionmc.client;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Standalone JDK 21. No mod or world dependencies. */
public final class RiverOceanMeshTest {
    private static final int Y = -14;
    private static final int CELL = RiverOceanMesh.pack(Y, -91 / 127., 51 / 127.);
    private static final RiverOceanMesh.Surface WATER = new RiverOceanMesh.Surface() {
        public boolean terrainDiffusion$hasWater(int x, int z) { return x != 1 || z != 1; }
        public void terrainDiffusion$refresh(int x, int z) { throw new AssertionError(); }
    };

    public static void main(String[] args) {
        var mesh = new RiverOceanMesh();
        Map<Long, int[]> chunks = new HashMap<>();
        byte[] texture = new byte[25];
        Arrays.fill(texture, (byte) 128);
        require(!mesh.prepare(chunks, WATER, Y, texture, 5, 5, -2, -2), "old world");
        for (int z = -2; z <= 1; z++) for (int x = -2; x <= 1; x++) {
            long pos = ((x >> 4) & 0xffffffffL) | ((long) (z >> 4) << 32);
            chunks.computeIfAbsent(pos, ignored -> new int[256])[(x & 15) + 16 * (z & 15)] = CELL;
        }
        require(!mesh.prepare(chunks, WATER, Y + 1, texture, 5, 5, -2, -2), "other layer");
        require(mesh.prepare(chunks, WATER, Y, texture, 5, 5, -2, -2), "river");
        float encoded = mesh.vertex(.5f, 2, 2);
        require(decode(encoded) == (CELL & 65535), "shared corner at four negative/positive chunks");
        require(mesh.vertex(-1, 2, 2) == -1, "native flowing water");
        require(mesh.vertex(.5f, 3, 3) == .5f && texture[18] == (byte) 128, "replaced or logged water");
        require(mesh.vertex(.5f, 4, 2) == .5f && texture[14] == (byte) 128, "unmarked ocean");
        require(mesh.vertex(.5f, 0, 1) == .5f && texture[0] == (byte) 128, "outer edge");
        require(texture[12] == 0 && encoded > 0 && encoded < .001, "CPU quantization");
        require(mesh.prepare(chunks, WATER, Y, new byte[1], 5, 5, -2, -2), "flat CPU texture");
        require(mesh.vertex(0, 2, 2) == encoded, "flat water still carries current");
        chunks.remove(0L);
        require(mesh.prepare(chunks, WATER, Y, texture, 5, 5, -2, -2), "partial eviction");
        require(mesh.vertex(.5f, 2, 2) == .5f, "no stale corner");
        for (int x = -127; x <= 127; x++) for (int z = -127; z <= 127; z++) {
            int vector = ((x & 255) << 8) | (z & 255);
            float factor = RiverOceanMesh.factor(.625f, vector);
            if (x * x + z * z >= 196) require(decode(factor) == vector, "direction round trip");
            else require(factor == 0 || factor >= .001f, "estuary never imitates a marker");
        }
        for (int r = 1; r <= 127; r++) for (int i = 0; i <= r; i++) {
            float nativeFactor = 1 - (float) i / r;
            require(nativeFactor == 0 || nativeFactor > .001f, "native range");
        }
        require(RiverOceanMesh.factor(.625f, 2) == .625f, "mouth meets ocean");
        checkLifecycle();
        System.out.println("PASS RiverOceanMeshTest");
    }

    private static int decode(float marker) {
        require(marker >= 0x1p-11f && marker < 0x1p-10f, "marker band");
        return ((int) (marker * 0x1p27f) - 65536) ^ 0x8080;
    }

    private static void checkLifecycle() {
        var level = new FakeWorld();
        int[] data = {CELL};
        RiverOcean.publish(level, -1L, data);
        var worker = new FakeWorker();
        var river = RiverOcean.attach(level, worker);
        require(river.chunks.get(-1L) == data, "pre-start packet");
        RiverOcean.publish(level, -1L, null);
        require(river.chunks.isEmpty() && worker.notifications == 1, "eviction");
        RiverOcean.publish(level, -1L, data);
        require(worker.notifications == 2, "late packet remesh");
        require(RiverOcean.attach(new FakeWorld(), new FakeWorker()).chunks.isEmpty(), "level separation");
        require(RiverOcean.attach(new Object(), worker) == null, "unknown API");
    }

    public static final class FakeWorld {
        public Object getLevel() { return this; }
    }

    private static final class FakeWorker implements RiverOcean.Processor {
        int notifications;
        public void terrainDiffusion$changed(int x, int z, int[] cells) {
            require(x == -16 && z == -16, "chunk origin");
            notifications++;
        }
        public RiverOcean terrainDiffusion$riverOcean() { return null; }
        public RiverOceanMesh terrainDiffusion$riverMesh() { return null; }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
