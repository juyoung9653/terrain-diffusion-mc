package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.world.river.InfiniteRiverPlanner;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

/** A one-cell ocean tile identifies the coordinate returned by each model request. */
final class LocalTerrainProvider {
    record Tile(int x, int z) {
        short marker() { return (short) (-10000 + 128 * (z / 256) + x / 256); }
    }
    record PreviewRiverTile(RealisticTerrain.Input terrain, BroadEcologyClimate climate) {}
    final Set<Tile> requests = new HashSet<>();
    boolean fail;

    Future<PreviewRiverTile> requestPreviewRiverTile(int x, int z, int side) {
        var tile = new Tile(x, z);
        if (!requests.add(tile)) throw new AssertionError("Duplicate " + tile);
        if (fail) return CompletableFuture.failedFuture(new IllegalStateException("input failure"));
        int width = 1 + 2 * RealisticTerrain.HALO;
        float[] bed = new float[width * width], climate = new float[bed.length];
        Arrays.fill(bed, tile.marker());
        var input = new RealisticTerrain.Input(7, x, z, 1, 1, 30, bed, climate, climate, true, true);
        return CompletableFuture.completedFuture(new PreviewRiverTile(input, null));
    }

    static void copyRiverHeights(float[] elevation, short[] meters) { meters[0] = (short) elevation[0]; }
}

public final class PreviewRiverInputsCheck {
    private static final int CORE = 512, SIDE = 256;

    private static void check(int x, int z, int size, boolean ocean) {
        var provider = new LocalTerrainProvider();
        var inputs = new PreviewRiverInputs(provider, x, z, size, CORE, SIDE);
        Set<LocalTerrainProvider.Tile> reads = new HashSet<>();
        int left = Math.floorDiv(x, CORE) * CORE, top = Math.floorDiv(z, CORE) * CORE;
        var terrain = new InfiniteRiverPlanner.Terrain() {
            public int meters(int u, int v) {
                // Detect a new spill margin even when rounding still selects the same tiles.
                if (reads.isEmpty() && (u != left - InfiniteRiverPlanner.HALO + 384
                        || v != top - InfiniteRiverPlanner.HALO + 384))
                    throw new AssertionError("Check the preview flood margin");
                var tile = new LocalTerrainProvider.Tile(Math.floorDiv(u, SIDE) * SIDE, Math.floorDiv(v, SIDE) * SIDE);
                if (reads.add(tile)) {
                    short[] result = new short[1];
                    inputs.sample(tile.x(), tile.z(), result);
                    if (result[0] != tile.marker()) throw new AssertionError("Wrong tile " + tile);
                }
                return ocean ? -100 : 100 + Math.floorMod(u + v, 300);
            }
            public double runoff(int u, int v) { meters(u, v); return 1; }
        };
        for (int cz = top; cz < z + size; cz += CORE)
            for (int cx = left; cx < x + size; cx += CORE)
                InfiniteRiverPlanner.build(cx, cz, CORE, 32, 1, terrain, 12, 7);
        if (!reads.equals(provider.requests)) throw new AssertionError("Unused or missing inputs");
        if (ocean && inputs.reused() != reads.size() - 1) throw new AssertionError("Incomplete lookahead");
    }

    public static void main(String[] args) {
        for (boolean ocean : new boolean[]{true, false}) {
            check(64, 64, 64, ocean);
            check(-544, 120, 160, ocean);
            check(-32, -32, 288, ocean);
            // A 512-block view with vegetation neighbours can touch nine cores.
            check(-16, -528, 544, ocean);
        }
        var provider = new LocalTerrainProvider();
        provider.fail = true;
        try {
            new PreviewRiverInputs(provider, 0, 0, 64, CORE, SIDE).sample(0, 0, new short[1]);
            throw new AssertionError("Lost input failure");
        } catch (IllegalStateException expected) {
            if (!"input failure".equals(expected.getCause().getMessage())) throw expected;
        }
    }
}
