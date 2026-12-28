package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Persist the world planning rules with the terrain shared across region boundaries. */
final class SurfaceRiverTiles {
    static final int FIRST_INFINITE = 3, VERSION = 9, LAKES = 10, DELTAS = 11, CONNECTED = 12;
    static final int SIDE = 256, SPACING = 32, CORE = 512;
    static final int CAPACITY = 128, WEIGHT_SIDE = SIDE / SPACING;
    static final int TILE_BYTES = 2 * SIDE * SIDE + 4 * WEIGHT_SIDE * WEIGHT_SIDE;
    private static final String MARKER = "infinite.bin.gz";
    private static final int MAGIC = 0x54445349;
    private final LinkedHashMap<Long, Tile> tiles = new LinkedHashMap<>(CAPACITY, .75f, true);
    private final Path directory;
    final Settings settings;
    final int version;
    private final Source source;
    volatile long generated, loaded, resident;

    record Settings(long seed, int scale, int profile, int resolution, int naturalProfile) {
        Settings {
            if (scale < 1 || scale > 6 || profile < 1 || profile > 2 || resolution <= 0)
                throw new IllegalArgumentException("Invalid infinite surface river settings");
        }
    }

    @FunctionalInterface
    interface Source {
        void sample(int x, int z, int side, int spacing, short[] meters, float[] runoff);
    }

    record Tile(short[] meters, float[] runoff) {
        Tile() { this(new short[SIDE * SIDE], new float[WEIGHT_SIDE * WEIGHT_SIDE]); }
        void validate() throws IOException {
            for (float weight : runoff)
                if (!(weight >= .6f && weight <= 1.4f)) throw new IOException("Invalid infinite river runoff");
        }
    }

    /** Legacy finite launchers explicitly set their bounds. No JVM choice overrides a saved world. */
    static boolean requested() {
        boolean bounds = System.getProperty("td.rivers.size") != null || System.getProperty("td.rivers.spacing") != null
                || System.getProperty("td.rivers.originX") != null || System.getProperty("td.rivers.originZ") != null;
        return switch (System.getProperty("td.rivers.mode", bounds ? "finite" : "infinite")) {
            case "finite" -> false;
            case "infinite" -> {
                if (bounds) throw new IllegalArgumentException(
                        "Remove td.rivers.size/originX/originZ/spacing or choose -Dtd.rivers.mode=finite");
                yield true;
            }
            default -> throw new IllegalArgumentException("td.rivers.mode must be infinite or finite");
        };
    }

    static boolean saved(Path directory) throws IOException {
        boolean infinite = !Files.notExists(directory.resolve(MARKER), LinkOption.NOFOLLOW_LINKS);
        boolean finite = !Files.notExists(directory.resolve("terrain.bin.gz"), LinkOption.NOFOLLOW_LINKS);
        if (finite == infinite) throw new IOException("Missing or ambiguous TD river world marker");
        return infinite;
    }

    SurfaceRiverTiles(Path directory, Settings settings, Source source, boolean fresh) throws IOException {
        this.directory = directory;
        this.settings = settings;
        this.source = source;
        if (fresh) {
            // Profiles 4 and 5 share the river algorithm. The marker and every tile
            // store the exact terrain profile, so their terrain inputs cannot mix.
            version = settings.naturalProfile >= 6 ? CONNECTED
                    : settings.naturalProfile >= 4 ? DELTAS : settings.naturalProfile == 3 ? LAKES : VERSION;
            Files.createDirectories(directory.getParent());
            Files.createDirectory(directory);
            write(directory.resolve(MARKER), 0, 0, null);
        } else {
            // Existing chunks and saved currents must continue to use their original
            // geometry, including on the unseen side of a partly generated region.
            version = read(directory.resolve(MARKER), 0, 0, null);
        }
    }

    /** Only the dedicated atlas worker touches this cache or calls the terrain provider. */
    Tile get(int tx, int tz) throws IOException {
        long key = ((long) tx << 32) ^ (tz & 0xffffffffL);
        Tile tile = tiles.get(key);
        if (tile != null) return tile;
        Path group = directory.resolve(Math.floorDiv(tx, 32) + "_" + Math.floorDiv(tz, 32));
        Path marker = group.resolve(tx + "_" + tz);
        Path file = marker.resolve("input.bin.gz");
        tile = new Tile();
        if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            source.sample(tx * SIDE, tz * SIDE, SIDE, SPACING, tile.meters, tile.runoff);
            tile.validate();
            Files.createDirectories(group);
            // Publish the input and its directory together. An interrupted first
            // write is uncommitted, a subsequently missing input is a hard error.
            Path staging = Files.createTempDirectory(group, "td-input-");
            Path payload = staging.resolve("input.bin.gz");
            try {
                write(payload, tx, tz, tile);
                Files.move(staging, marker, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(payload);
                Files.deleteIfExists(staging);
            }
            generated++;
        } else {
            read(file, tx, tz, tile);
            tile.validate();
            loaded++;
        }
        tiles.put(key, tile);
        if (tiles.size() > CAPACITY) tiles.pollFirstEntry();
        resident = tiles.size();
        return tile;
    }

    private void write(Path path, int tx, int tz, Tile tile) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), "td-river-", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                    Files.newOutputStream(temporary), 65536), 65536))) {
                out.writeInt(MAGIC);
                out.writeInt(version);
                out.writeLong(settings.seed);
                out.writeInt(settings.scale);
                out.writeInt(settings.profile);
                out.writeInt(settings.resolution);
                out.writeInt(settings.naturalProfile);
                out.writeInt(SIDE);
                out.writeInt(SPACING);
                out.writeInt(CORE);
                out.writeInt(InfiniteRiverPlanner.HALO);
                out.writeInt(tx);
                out.writeInt(tz);
                if (tile != null) {
                    for (short m : tile.meters) out.writeShort(m);
                    for (float weight : tile.runoff) out.writeFloat(weight);
                }
            }
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private int read(Path path, int tx, int tz, Tile tile) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                Files.newInputStream(path), 65536), 65536))) {
            int magic = in.readInt(), saved = in.readInt();
            if (magic != MAGIC || saved < FIRST_INFINITE || saved > CONNECTED
                    || (saved == CONNECTED) != (settings.naturalProfile >= 6)
                    || (saved == DELTAS) != (settings.naturalProfile == 4 || settings.naturalProfile == 5)
                    || (saved == LAKES && settings.naturalProfile != 3)
                    || (tile != null && saved != version) || in.readLong() != settings.seed
                    || in.readInt() != settings.scale || in.readInt() != settings.profile
                    || in.readInt() != settings.resolution || in.readInt() != settings.naturalProfile
                    || in.readInt() != SIDE || in.readInt() != SPACING || in.readInt() != CORE
                    || in.readInt() != InfiniteRiverPlanner.HALO || in.readInt() != tx || in.readInt() != tz)
                throw new IOException("Mismatched infinite river data at " + path);
            if (tile != null) {
                for (int i = 0; i < tile.meters.length; i++) tile.meters[i] = in.readShort();
                for (int i = 0; i < tile.runoff.length; i++) tile.runoff[i] = in.readFloat();
            }
            if (in.read() != -1) throw new IOException("Trailing data in " + path);
            return saved;
        }
    }
}
