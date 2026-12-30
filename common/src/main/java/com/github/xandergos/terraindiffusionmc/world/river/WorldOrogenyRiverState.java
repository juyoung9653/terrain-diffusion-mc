package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Binds the native river rules to their first new overworld before any spawn generation. */
public final class WorldOrogenyRiverState {
    private static final Logger LOG = LoggerFactory.getLogger("TerrainDiffusion/OrogenyRivers");
    private static final String FILE = "terrain_diffusion_orogeny_rivers.dat";
    private static final int ORIGINAL_VERSION = 1;
    private static final int FITTED_BANKS_VERSION = 2;
    private static final int FITTED_PLAINS_VERSION = 3;
    private static final int CONTOURS_VERSION = 4;
    private static final int REGIONAL_VERSION = 5;
    private static volatile boolean streamsPresent;
    private static volatile Binding active;

    public record Settings(long seed, int scale, int terrainProfile, boolean lowerSources, int version,
                           boolean forestEcology) {
        public Settings(long seed, int scale, int terrainProfile, boolean lowerSources, int version) {
            this(seed, scale, terrainProfile, lowerSources, version, false);
        }

        public boolean fitsBanks() {
            return version == FITTED_BANKS_VERSION || fitsPlains();
        }

        public boolean fitsPlains() {
            return version == FITTED_PLAINS_VERSION || fitsContours();
        }

        public boolean fitsContours() {
            return version == CONTOURS_VERSION || regional();
        }

        public boolean regional() {
            return version == REGIONAL_VERSION;
        }
    }
    private record Binding(ServerLevel level, Settings settings) {}

    private WorldOrogenyRiverState() {}

    public static void setStreamsPresent(boolean present) {
        streamsPresent = present;
    }

    public static Settings settings() {
        Binding bound = active;
        return bound == null ? null : bound.settings();
    }

    public static boolean enabled(ServerLevel level) {
        Binding bound = active;
        return bound != null && bound.level() == level;
    }

    public static void initialize(ServerLevel level, boolean newWorld) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Orogeny rivers must bind on the server thread");
        if (!level.dimension().equals(Level.OVERWORLD) || TerrainDiffusionLifecycle.isPreviewServer(level.getServer())) return;
        var biomeSource = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
        if (biomeSource == null) return;
        Path path = level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE);
        boolean present = !Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
        boolean enabled = newWorld && !streamsPresent && !WorldRiverPreviewState.settings(level).enabled()
                && Boolean.parseBoolean(System.getProperty("td.rivers.orogeny", "true"));
        if (!present && !enabled) return;
        if (streamsPresent || WorldRiverPreviewState.settings(level).enabled()) {
            throw new IllegalStateException("This Orogeny river world requires Streams and river preview to be disabled");
        }
        int scale = WorldScaleManager.getCurrentScale();
        int terrainProfile = biomeSource.underground() ? biomeSource.undergroundProfileVersion() : 1;
        Settings current;
        try {
            if (present) {
                current = read(path);
            } else {
                boolean lowerSources = Boolean.getBoolean("td.rivers.orogeny.lowerSources");
                current = new Settings(level.getSeed(), scale, terrainProfile, lowerSources,
                        lowerSources ? ORIGINAL_VERSION : REGIONAL_VERSION,
                        !lowerSources && biomeSource.naturalBiomes() && biomeSource.ecologyShowcase().isEmpty());
                write(path, current);
                if (!read(path).equals(current)) throw new IOException("River settings readback mismatch");
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read or save the Orogeny river profile", failure);
        }
        if (current.seed() != level.getSeed() || current.scale() != scale || current.terrainProfile() != terrainProfile) {
            throw new IllegalStateException("Orogeny river profile does not match this world's seed, scale or terrain");
        }
        active = new Binding(level, current);
        LOG.info("Orogeny river profile v{}, scale {}, spill policy {}", current.version(), scale,
                switch (current.version()) {
                    case REGIONAL_VERSION -> "regional_rivers";
                    case CONTOURS_VERSION -> "contour_banks";
                    case FITTED_PLAINS_VERSION -> "fitted_plains";
                    case FITTED_BANKS_VERSION -> "fitted_banks";
                    default -> current.lowerSources() ? "lower_sources" : "original_bank_seal";
                });
    }

    public static void clear() {
        active = null;
    }

    private static Settings read(Path path) throws IOException {
        CompoundTag nbt = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        int version = nbt.getInt("version");
        boolean lowerSources = nbt.getBoolean("lowerSources");
        if (!nbt.contains("version", Tag.TAG_INT) || version < ORIGINAL_VERSION || version > REGIONAL_VERSION
                || !nbt.contains("seed", Tag.TAG_LONG) || !nbt.contains("scale", Tag.TAG_INT)
                || !nbt.contains("terrainProfile", Tag.TAG_INT) || !nbt.contains("lowerSources", Tag.TAG_BYTE)
                || (version != ORIGINAL_VERSION && lowerSources)) {
            throw new IOException("Unrecognized Orogeny river profile");
        }
        return new Settings(nbt.getLong("seed"), nbt.getInt("scale"),
                nbt.getInt("terrainProfile"), lowerSources, version,
                version == REGIONAL_VERSION && nbt.getBoolean("forestEcology"));
    }

    private static void write(Path path, Settings settings) throws IOException {
        CompoundTag nbt = new CompoundTag();
        nbt.putInt("version", settings.version());
        nbt.putLong("seed", settings.seed());
        nbt.putInt("scale", settings.scale());
        nbt.putInt("terrainProfile", settings.terrainProfile());
        nbt.putBoolean("lowerSources", settings.lowerSources());
        if (settings.forestEcology()) nbt.putBoolean("forestEcology", true);
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "td-orogeny-rivers-", ".tmp");
        try {
            NbtIo.writeCompressed(nbt, temporary);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException failure) { Files.move(temporary, path); }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
