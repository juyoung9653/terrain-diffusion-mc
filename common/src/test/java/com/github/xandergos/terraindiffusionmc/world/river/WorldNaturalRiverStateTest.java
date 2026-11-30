package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WorldNaturalRiverStateTest {
    public static void main(String[] args) throws IOException {
        Path world = Files.createTempDirectory("natural-river-cache-");
        Path streams = world.resolve("streamsreflowing");
        Path cache = streams.resolve("minecraft_overworld");
        try {
            check(!WorldNaturalRiverState.hasVersionedCache(world), "absent root");
            Files.createDirectories(cache);
            for (String suffix : new String[]{"0", "01", "-1", "9.bak", "14-copy", ""}) {
                Path entry = Files.createDirectory(cache.resolve("td-natural-v" + suffix));
                check(!WorldNaturalRiverState.hasVersionedCache(world), suffix);
                Files.delete(entry);
            }
            Path regularFile = Files.createFile(cache.resolve("td-natural-v9"));
            check(!WorldNaturalRiverState.hasVersionedCache(world), "ordinary file");
            Files.delete(regularFile);
            for (String suffix : new String[]{"1", "8", "9", "10", "14", "15", "99999999999999999999"}) {
                Path entry = Files.createDirectory(cache.resolve("td-natural-v" + suffix));
                check(WorldNaturalRiverState.hasVersionedCache(world), suffix);
                Files.delete(entry);
            }
            Files.delete(cache);
            Files.createFile(cache);
            try {
                WorldNaturalRiverState.hasVersionedCache(world);
                throw new AssertionError("invalid cache root must fail closed");
            } catch (IllegalStateException expected) {
                check(expected.getCause() instanceof IOException, "underlying inspection error");
            }
        } finally {
            Files.deleteIfExists(cache);
            Files.deleteIfExists(streams);
            Files.deleteIfExists(world);
        }
        System.out.println("WorldNaturalRiverStateTest: PASS");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
