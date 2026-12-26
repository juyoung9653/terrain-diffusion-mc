package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** V1 contains block Y at every world column. V2 freezes metres at native model resolution. */
final class SurfaceRiverTerrain {
    static final int VERSION = 2;
    private static final int MAGIC = 0x54445352; // TDSR
    private static final String FILE = "terrain.bin.gz";
    final Settings settings;
    private final short[] ground;
    private final int startX, startZ, side;
    private final Height height;
    private final float[] weights;

    record Settings(long seed, int scale, int profile, int originX, int originZ, int size, int spacing, int version) {
        Settings {
            if (version < 1 || version > VERSION) throw new IllegalArgumentException("Unknown surface river version");
            if (scale < 1 || scale > 6 || profile < 1 || profile > 2)
                throw new IllegalArgumentException("Invalid surface river terrain profile or scale");
            if (size != 2048 && size != 4096 && size != 8192)
                throw new IllegalArgumentException("td.rivers.size must be 2048, 4096 or 8192");
            if (spacing != 16 && spacing != 32 && spacing != 64)
                throw new IllegalArgumentException("td.rivers.spacing must be 16, 32 or 64");
            int span = version == 1 ? size : size * scale;
            if (originX < -29999984 || originZ < -29999984 || originX > 29999984 - span || originZ > 29999984 - span)
                throw new IllegalArgumentException("Surface rivers outside world bounds");
        }

        static Settings requested(long seed, int scale, int profile) {
            int size = option("size", 2048);
            return new Settings(seed, scale, profile, option("originX", -size * scale / 2),
                    option("originZ", -size * scale / 2), size, option("spacing", 32), VERSION);
        }

        private static int option(String key, int fallback) {
            return Integer.parseInt(System.getProperty("td.rivers." + key, Integer.toString(fallback)));
        }

        boolean contains(int x, int z) {
            return x >= originX && z >= originZ && x <= originX + span() && z <= originZ + span();
        }

        int span() { return version == 1 ? size : size * scale; }
        int gridSide() { return size / spacing + 1; }
        int modelX() { return Math.floorDiv(originX, scale); }
        int modelZ() { return Math.floorDiv(originZ, scale); }
    }

    @FunctionalInterface
    interface Height {
        int boundary(short meters, int scale, int profile);
    }

    private SurfaceRiverTerrain(Settings s, Height height) {
        this.settings = s;
        this.height = height;
        int stride = s.version == 1 ? 1 : s.scale;
        // Include the second interpolation neighbour even at a non-aligned high edge.
        startX = firstPixel(s.originX, stride);
        startZ = firstPixel(s.originZ, stride);
        side = s.size + (stride == 1 ? 1 : 2);
        ground = new short[side * side];
        weights = s.version == 1 ? null : new float[s.gridSide() * s.gridSide()];
    }

    private static int firstPixel(int coordinate, int stride) {
        return Math.floorDiv(2 * coordinate + 1 - stride, 2 * stride);
    }

    int version() { return settings.version; }

    @FunctionalInterface
    interface TileSource {
        short[][] meters(int x, int z);
    }

    @FunctionalInterface
    interface Runoff {
        float at(int x, int z);
    }

    static float weight(float precipitation, float temperature) {
        float moisture = Math.clamp(precipitation / (500f + 20f * Math.max(0, temperature)), 0f, 2f);
        return (float) (0.6 + 0.4 * moisture);
    }

    /** Fetch each aligned TD tile only once. Do not retain the inference tile objects. */
    static SurfaceRiverTerrain sample(Settings s, int tile, TileSource source, Height height, Runoff runoff) {
        if (s.version != VERSION || tile <= 0) throw new IllegalArgumentException("Invalid surface sampling settings");
        SurfaceRiverTerrain result = new SurfaceRiverTerrain(s, height);
        int n = s.gridSide();
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            float weight = runoff.at(s.modelX() + x * s.spacing, s.modelZ() + z * s.spacing);
            if (!(weight >= .6f && weight <= 1.4f)) throw new IllegalArgumentException("Invalid surface river runoff");
            result.weights[z * n + x] = weight;
        }
        int endX = result.startX + result.side, endZ = result.startZ + result.side;
        for (int z0 = Math.floorDiv(result.startZ, tile) * tile; z0 < endZ; z0 += tile) {
            for (int x0 = Math.floorDiv(result.startX, tile) * tile; x0 < endX; x0 += tile) {
                short[][] heights = source.meters(x0, z0);
                int x = Math.max(result.startX, x0), width = Math.min(x0 + tile, endX) - x;
                for (int z = Math.max(result.startZ, z0); z < Math.min(z0 + tile, endZ); z++) {
                    int row = (z - result.startZ) * result.side;
                    System.arraycopy(heights[z - z0], x - x0, result.ground, row + x - result.startX, width);
                }
            }
        }
        return result;
    }

    int unitGround(int x, int z) {
        return unitGround(x, z, settings.scale);
    }

    private void checkBounds(int x, int z, int scale) {
        if (scale == settings.scale) {
            if (settings.contains(x, z)) return;
        } else if (version() == VERSION && scale >= 1 && scale <= 6) {
            int dx = x - settings.modelX() * scale, dz = z - settings.modelZ() * scale;
            if (dx >= 0 && dz >= 0 && dx <= settings.size * scale && dz <= settings.size * scale) return;
        }
        throw new IndexOutOfBoundsException("Outside frozen surface terrain");
    }

    int unitGround(int x, int z, int scale) {
        checkBounds(x, z, scale);
        if (version() == 1) return ground[(z - startZ) * side + x - startX];
        int i = (Math.floorDiv(z, scale) - startZ) * side + Math.floorDiv(x, scale) - startX;
        return height.boundary(ground[i], 1, settings.profile) - 1;
    }

    /** Planning estimate at a block centre. Live banks use the chunk's own floor in V2. */
    int ground(int x, int z) {
        return ground(x, z, settings.scale);
    }

    int ground(int x, int z, int scale) {
        if (version() == 1 || scale == 1) return unitGround(x, z, scale);
        checkBounds(x, z, scale);
        short meters = interpolate(ground, startX, startZ, side, x, z, scale);
        return height.boundary(meters, scale, settings.profile) - 1;
    }

    static short interpolate(short[] ground, int startX, int startZ, int side, int x, int z, int scale) {
        // (block + 0.5) / scale - 0.5, as in ExactTerrainSampling. Integer weights
        // retain subpixel precision near negative coordinates and the world border.
        int d = 2 * scale;
        int wx = Math.floorMod(2 * x + 1 - scale, d), wz = Math.floorMod(2 * z + 1 - scale, d);
        int row = firstPixel(z, scale) - startZ, col = firstPixel(x, scale) - startX;
        if (row < 0 || col < 0 || row + 1 >= side || col + 1 >= side)
            throw new IndexOutOfBoundsException("This scale needs an additional native pixel at the edge");
        int i = row * side + col;
        int a = (d - wx) * ground[i] + wx * ground[i + 1];
        int b = (d - wx) * ground[i + side] + wx * ground[i + side + 1];
        return (short) Math.floorDiv((d - wz) * a + wz * b, d * d);
    }

    double[] routingGrid() {
        int n = settings.gridSide(), step = settings.span() / (n - 1);
        double[] grid = new double[n * n];
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            grid[z * n + x] = unitGround(settings.originX + x * step, settings.originZ + z * step);
        }
        return grid;
    }

    /** A dry coastal block can round to sea level. Only submerged pixels can be outlets. */
    boolean[] oceanMask() {
        if (version() == 1) return null;
        int n = settings.gridSide();
        double[] levels = new double[n * n];
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            int col = settings.modelX() + x * settings.spacing - startX;
            int row = settings.modelZ() + z * settings.spacing - startZ;
            levels[z * n + x] = ground[row * side + col] < 0 ? 61 : 63;
        }
        return SurfaceRiverPlan.openWater(levels, n);
    }

    double[] runoff() {
        if (weights == null) return null;
        double[] result = new double[weights.length];
        for (int i = 0; i < weights.length; i++) result[i] = weights[i];
        return result;
    }

    // The directory is the opt-in marker. A missing or truncated file must fail closed
    // on restart, never generate a second drainage network beside saved chunks.
    void writeNew(Path directory) throws IOException {
        Files.createDirectories(directory.getParent());
        Files.createDirectory(directory);
        Path path = directory.resolve(FILE + ".tmp");
        try {
            writeFile(path);
            Files.move(path, directory.resolve(FILE), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(path);
        }
    }

    private void writeFile(Path path) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                Files.newOutputStream(path, StandardOpenOption.CREATE_NEW), 65536), 65536))) {
            out.writeInt(MAGIC);
            out.writeInt(version());
            out.writeLong(settings.seed);
            out.writeInt(settings.scale);
            out.writeInt(settings.profile);
            out.writeInt(settings.originX);
            out.writeInt(settings.originZ);
            out.writeInt(settings.size);
            out.writeInt(settings.spacing);
            for (short y : ground) out.writeShort(y);
            if (weights != null) for (float weight : weights) out.writeFloat(weight);
        }
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    static SurfaceRiverTerrain read(Path directory, long seed, int scale, int profile, Height height) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                Files.newInputStream(directory.resolve(FILE)), 65536), 65536))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid surface river data");
            int version = in.readInt();
            if (version < 1 || version > VERSION) throw new IOException("Unsupported surface river version");
            if (in.readLong() != seed || in.readInt() != scale || in.readInt() != profile)
                throw new IOException("Surface river terrain belongs to another seed, scale or profile");
            var s = new Settings(seed, scale, profile, in.readInt(), in.readInt(), in.readInt(), in.readInt(), version);
            var terrain = new SurfaceRiverTerrain(s, height);
            for (int i = 0; i < terrain.ground.length; i++) terrain.ground[i] = in.readShort();
            if (terrain.weights != null) for (int i = 0; i < terrain.weights.length; i++) {
                float weight = in.readFloat();
                if (!(weight >= .6f && weight <= 1.4f)) throw new IOException("Invalid stored surface river runoff");
                terrain.weights[i] = weight;
            }
            if (in.read() != -1) throw new IOException("Trailing data in surface river terrain");
            return terrain;
        }
    }
}
