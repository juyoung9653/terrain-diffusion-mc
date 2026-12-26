package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.zip.GZIPOutputStream;

/** Standalone checks for input registration, scale and saved version compatibility. */
public final class SurfaceRiverTerrainTest {
    private static final long SEED = 8984794872968810960L;
    private static final int X = -512, Z = -1536, TILE = 256;
    private static final SurfaceRiverTerrain.Height HEIGHT =
            (meters, scale, profile) -> 63 + Math.floorDiv(meters * scale, 32);

    private static short meters(int x, int z) {
        if (x < X + 32) return -2; // connected sea
        if (x == X + 128 && z == Z + 128) return -2; // inland hollow
        return (short) (2 * (x - X - 32) + (z - Z));
    }

    private static SurfaceRiverTerrain sample(int scale, int offset) {
        var settings = new SurfaceRiverTerrain.Settings(SEED, scale, 1,
                X * scale + offset, Z * scale + offset, 2048, 32, 2);
        var tiles = new HashSet<String>();
        var result = SurfaceRiverTerrain.sample(settings, TILE, (x, z) -> {
            if (x % TILE != 0 || z % TILE != 0 || !tiles.add(x + "," + z))
                throw new AssertionError("Repeated or misaligned model tile");
            short[][] data = new short[TILE][TILE];
            for (int j = 0; j < TILE; j++) for (int i = 0; i < TILE; i++)
                data[j][i] = meters(x + i, z + j);
            return data;
        }, HEIGHT, (x, z) -> SurfaceRiverTerrain.weight(x - X, (z - Z) / 40f));
        assert tiles.size() <= 100; // includes both interpolation neighbours, independent of scale
        assert settings.contains(settings.originX() + 2048 * scale, settings.originZ() + 2048 * scale);
        assert !settings.contains(settings.originX() + 2048 * scale + 1, settings.originZ());
        result.ground(settings.originX(), settings.originZ());
        result.ground(settings.originX() + settings.span(), settings.originZ() + settings.span());
        return result;
    }

    private static void verifyLegacy(Path directory) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                Files.newOutputStream(directory.resolve("terrain.bin.gz")))))) {
            out.writeInt(0x54445352);
            out.writeInt(1);
            out.writeLong(SEED);
            for (int n : new int[]{6, 1, X, Z, 2048, 32}) out.writeInt(n);
            for (int i = 0; i < 2049 * 2049; i++) out.writeShort(i % 311);
        }
        var old = SurfaceRiverTerrain.read(directory, SEED, 6, 1, (m, s, p) -> {
            throw new AssertionError("Legacy ground Y must never be rescaled");
        });
        assert old.version() == 1 && old.settings.span() == 2048;
        assert old.runoff() == null && old.oceanMask() == null;
        assert old.ground(X + 10, Z + 20) == (20 * 2049 + 10) % 311;
        assert old.routingGrid()[66] == (32 * 2049 + 32) % 311;
    }

    public static void main(String[] args) throws IOException {
        assert SurfaceRiverTerrain.weight(-1, -15) == .6f;
        assert SurfaceRiverTerrain.weight(700, 10) == 1f;
        assert SurfaceRiverTerrain.weight(5000, -20) == 1.4f;
        var nativeTerrain = sample(1, 0);
        var scaled = sample(6, 0);
        var unaligned = sample(6, 5);
        assert Arrays.equals(nativeTerrain.routingGrid(), scaled.routingGrid());
        assert Arrays.equals(nativeTerrain.routingGrid(), unaligned.routingGrid());
        assert Arrays.equals(nativeTerrain.runoff(), scaled.runoff());
        assert Arrays.equals(nativeTerrain.oceanMask(), scaled.oceanMask());
        boolean[] sea = scaled.oceanMask();
        assert sea[0] && !sea[1] && !sea[4 * 65 + 4];
        for (int scale = 1; scale <= 6; scale++) {
            int x = (X + 400) * scale, z = (Z + 140) * scale;
            assert scaled.unitGround(x, z, scale) == nativeTerrain.ground(X + 400, Z + 140);
            // Independent planar interpolation at the block centre.
            int m = (int) Math.floor(meters(X + 400, Z + 140) + 3 * (.5 / scale - .5));
            assert scaled.ground(x, z, scale) == 62 + Math.floorDiv(m * scale, 32);
        }
        Path root = Files.createTempDirectory("td-river-test-"), directory = root.resolve("terrain");
        try {
            scaled.writeNew(directory);
            var saved = SurfaceRiverTerrain.read(directory, SEED, 6, 1, HEIGHT);
            assert saved.version() == 2 && saved.settings.equals(scaled.settings);
            assert Arrays.equals(scaled.routingGrid(), saved.routingGrid());
            assert Arrays.equals(scaled.runoff(), saved.runoff());
            assert Arrays.equals(scaled.oceanMask(), saved.oceanMask());
            try {
                SurfaceRiverTerrain.read(directory, SEED + 1, 6, 1, HEIGHT);
                throw new AssertionError("Seed mismatch accepted");
            } catch (IOException expected) { }
            verifyLegacy(directory);
        } finally {
            Files.deleteIfExists(directory.resolve("terrain.bin.gz"));
            Files.deleteIfExists(directory);
            Files.deleteIfExists(root);
        }
        System.out.println("SurfaceRiverTerrainTest passed");
    }
}
