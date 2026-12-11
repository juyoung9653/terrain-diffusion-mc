package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Existing FULL chunk evidence only. Never open RegionFileStorage for a missing region,
 * request chunk generation, or interpret membership of a section palette as a hit. */
public final class StoredBiomeSurvey {
    private StoredBiomeSurvey() { }
    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    public static Set<Holder<Biome>> riverCandidates(Registry<Biome> registry) throws IOException {
        var stream = registry.getHolder(ResourceKey.create(Registries.BIOME, ResourceLocation.parse("streamsreflowing:stream")));
        if (stream.isEmpty()) return Set.of();
        var properties = new Properties();
        var file = PlatformPaths.configDir().resolve("streamsreflowing.properties");
        if (Files.isRegularFile(file)) try (var in = Files.newBufferedReader(file)) { properties.load(in); }
        var modes = List.of(properties.getProperty("rebiomeStreams", "1").trim(), properties.getProperty("rebiomeLakes", "1").trim());
        var result = new HashSet<Holder<Biome>>();
        if (modes.contains("2")) result.add(stream.get());
        if (modes.contains("1")) {
            // Best matching river; not #streamsreflowing:stream_biomes (generation INPUTS).
            for (String ns : List.of("minecraft", "c", "forge")) registry.getTag(TagKey.create(Registries.BIOME,
                    ResourceLocation.fromNamespaceAndPath(ns, "is_river"))).ifPresent(tag -> tag.forEach(h -> {
                        if (!h.equals(stream.get())) result.add(h);
                    }));
        }
        return Set.copyOf(result);
    }

    /** Bounded read-only header inspection to find allocated chunks instead of probing
     * millions of absent chunk positions. Caller reads NBT via the world's own IO worker. */
    static List<ChunkPos> candidates(Path directory, int x, int z, int radius, long round, boolean spread,
                                     BooleanSupplier live) throws IOException {
        if (!Files.isDirectory(directory)) return List.of();
        var regions = new ArrayList<Path>();
        try (var stream = Files.newDirectoryStream(directory, "r.*.*.mca")) {
            int entries = 0;
            for (Path path : stream) {
                if ((!spread && ++entries > 4096) || !live.getAsBoolean()) break;
                var m = REGION.matcher(path.getFileName().toString());
                if (!m.matches()) continue;
                long rx = Long.parseLong(m.group(1)), rz = Long.parseLong(m.group(2));
                if (rx >= ((x-radius) >> 9) && rx <= ((x+radius) >> 9) && rz >= ((z-radius) >> 9) && rz <= ((z+radius) >> 9)) regions.add(path);
            }
        }
        regions.sort(Comparator.naturalOrder());
        var choices = new ArrayList<ChunkPos>();
        var samples = new ArrayList<List<ChunkPos>>();
        var random = new Random(31L * x + z + round);
        int regionLimit = Math.min(16, regions.size());
        for (int r = 0; r < regionLimit && live.getAsBoolean(); r++) {
            // Sample across the whole directory range on the first wide search, then
            // rotate the strata. One densely saved region cannot crowd out the others.
            long index = spread ? round + (long) r * regions.size() / regionLimit : round * 16 + r;
            Path path = regions.get(Math.floorMod(index, regions.size()));
            var m = REGION.matcher(path.getFileName().toString()); m.matches();
            int rx = Integer.parseInt(m.group(1)), rz = Integer.parseInt(m.group(2));
            var offsets = ByteBuffer.allocate(4096);
            try (var f = FileChannel.open(path)) { while (offsets.hasRemaining() && f.read(offsets) > 0) { } }
            if (offsets.hasRemaining()) continue;
            var allocated = spread ? new ArrayList<ChunkPos>() : choices;
            for (int i = 0; i < 1024; i++) {
                if (offsets.getInt(i * 4) == 0) continue;
                var cp = new ChunkPos(rx * 32 + (i & 31), rz * 32 + (i >> 5));
                if (cp.getMinBlockX() <= x + radius && cp.getMaxBlockX() >= x - radius && cp.getMinBlockZ() <= z + radius && cp.getMaxBlockZ() >= z - radius) allocated.add(cp);
            }
            if (spread && !allocated.isEmpty()) {
                Collections.shuffle(allocated, random);
                samples.add(allocated);
            }
        }
        if (spread) {
            for (int i = 0; choices.size() < 32; i++) {
                int before = choices.size();
                for (var sample : samples) {
                    if (i < sample.size()) choices.add(sample.get(i));
                    if (choices.size() == 32) break;
                }
                if (choices.size() == before) break;
            }
        } else {
            Collections.shuffle(choices, random);
        }
        return choices.subList(0, Math.min(32, choices.size()));
    }

    /** Decode the exact packed 4x4x4 indices; used for observation and for direct
     * point rechecks (radius zero and a one-block Y range). Reject malformed sections. */
    public static Map<ResourceLocation, BlockPos> read(CompoundTag tag, ChunkPos cp, int x, int z, int radius, int minY, int maxY) {
        var hits = new LinkedHashMap<ResourceLocation, BlockPos>();
        if (!"minecraft:full".equals(tag.getString("Status")) || !tag.contains("xPos", Tag.TAG_INT) || !tag.contains("zPos", Tag.TAG_INT)
                || tag.getInt("xPos") != cp.x || tag.getInt("zPos") != cp.z) return hits;
        for (var value : tag.getList("sections", Tag.TAG_COMPOUND)) {
            var s = (CompoundTag)value;
            if (!s.contains("Y", Tag.TAG_BYTE)) continue;
            int y0 = s.getByte("Y") << 4;
            if (y0 >= maxY || y0 + 16 <= minY) continue;
            var b = s.getCompound("biomes"); var ids = b.getList("palette", Tag.TAG_STRING);
            if (ids.isEmpty() || ids.size() > 64) continue;
            var palette = new ResourceLocation[ids.size()];
            for (int n = 0; n < palette.length; n++) palette[n] = ResourceLocation.tryParse(ids.getString(n));
            int bits = Mth.ceillog2(ids.size()); long[] data = b.getLongArray("data");
            if (data.length != (bits == 0 ? 0 : Math.ceilDiv(64, 64 / bits))) continue;
            var indices = bits == 0 ? null : new SimpleBitStorage(bits, 64, data);
            for (int i = 0; i < 64; i++) {
                int n = indices == null ? 0 : indices.get(i);
                if (n >= palette.length || palette[n] == null || hits.containsKey(palette[n])) continue;
                int px = cp.getMinBlockX() + (i & 3) * 4, pz = cp.getMinBlockZ() + ((i >> 2) & 3) * 4, py = y0 + (i >> 4) * 4;
                if (Math.abs(px-x) <= radius && Math.abs(pz-z) <= radius && py >= minY && py < maxY) hits.put(palette[n], new BlockPos(px, py, pz));
            }
        }
        return hits;
    }
}
