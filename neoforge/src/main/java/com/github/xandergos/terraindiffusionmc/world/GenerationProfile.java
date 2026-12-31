package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.server.level.ServerLevel;

/** A missing or unknown profile chooses the interactive path. A local server
 * never inherits a dedicated server's aggressive scheduling by accident. */
public enum GenerationProfile {
    SINGLE, SERVER;

    private static final boolean DEDICATED =
            "server".equalsIgnoreCase(System.getProperty("td.engine.profile", "single"));
    private static final boolean GENERATOR =
            Boolean.parseBoolean(System.getProperty("td.generator.enabled", "true"));

    public static GenerationProfile forLevel(ServerLevel level) {
        return DEDICATED && level.getServer().isDedicatedServer() ? SERVER : SINGLE;
    }

    public static boolean useGenerator() {
        return GENERATOR;
    }

    public boolean batchCubes() {
        return this == SERVER && Boolean.parseBoolean(System.getProperty("td.batch.enabled", "true"));
    }
}
