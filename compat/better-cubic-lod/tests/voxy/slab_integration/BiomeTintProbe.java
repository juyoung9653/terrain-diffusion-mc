package dev.juyoung.slabtest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import me.cortex.voxy.client.core.model.ModelStore;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.common.world.other.Mipper;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import org.lwjgl.opengl.GL45;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reads both the uploaded Voxy tint table and the biome IDs stored in its actual world sections. */
final class BiomeTintProbe {
    private static final ResourceLocation GRASS_SLAB = ResourceLocation.parse("terrain_slabs:grass_slab");
    private static final String[] CLIMATES = {
            "terrain-diffusion-mc:ecology/cold_grassland", "terrain-diffusion-mc:ecology/snowy_tundra",
            "terrain-diffusion-mc:ecology/temperate_grassland", "terrain-diffusion-mc:ecology/temperate_forest",
            "terrain-diffusion-mc:ecology/tropical_forest", "minecraft:swamp", "minecraft:warm_ocean",
            "minecraft:frozen_ocean", "minecraft:river", "minecraft:plains"
    };
    private static final int[][] DENSE_CONTROLS = {{345, -102}, {362, -130}, {347, -100}};

    private BiomeTintProbe() {}

    static JsonObject sample(Minecraft minecraft) throws Exception {
        var report = new JsonObject();
        var level = minecraft.level;
        var identifier = WorldIdentifier.of(level);
        var engine = identifier == null ? null : identifier.getNullable();
        var render = IGetVoxyRenderSystem.getNullable();
        if (engine == null || render == null || !engine.isLive()) {
            report.addProperty("status", "renderer_unavailable");
            return report;
        }
        var bakery = (ModelBakerySubsystem) field(render, "modelService");
        var reader = new Reader(engine, bakery);
        var observed = members(level, minecraft.player.blockPosition(), reader);
        var real = new JsonArray();
        for (var sample : observed.values()) real.add(realSample(minecraft, reader, sample));
        report.add("worldSamples", real);
        report.add("paletteSamples", palette(minecraft, reader, observed));
        report.addProperty("status", "sampled");
        return report;
    }

    private static Map<String, Sample> members(ClientLevel level, BlockPos origin, Reader reader) {
        var observed = new LinkedHashMap<String, Sample>();
        int centerX = origin.getX() >> 4;
        int centerZ = origin.getZ() >> 4;
        for (var control : DENSE_CONTROLS) {
            if (Math.abs(control[0] - centerX) > 8 || Math.abs(control[1] - centerZ) > 8) continue;
            var chunk = level.getChunkSource().getChunkNow(control[0], control[1]);
            if (chunk != null) scanChunk(level, reader, observed, chunk, 1);
        }
        for (int radius = 0; radius <= 8 && observed.size() < 28; radius++) {
            for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                var chunk = level.getChunkSource().getChunkNow(centerX + dx, centerZ + dz);
                if (chunk != null) scanChunk(level, reader, observed, chunk, 4);
            }
        }
        return observed;
    }

    private static void scanChunk(ClientLevel level, Reader reader, Map<String, Sample> observed,
                                  LevelChunk chunk, int stride) {
        var cursor = new BlockPos.MutableBlockPos();
        for (int z = stride / 2; z < 16; z += stride) for (int x = stride / 2; x < 16; x += stride) {
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            if (top <= level.getMinBuildHeight()) continue;
            for (int y = top; y >= top - 3; y--) {
                cursor.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
                var state = chunk.getBlockState(cursor);
                var group = group(state);
                if (group == null) continue;
                var biome = chunk.getNoiseBiome(cursor.getX() >> 2, y >> 2, cursor.getZ() >> 2).unwrapKey();
                if (biome.isEmpty()) continue;
                String name = biome.get().location().toString();
                String key = group + "/" + name;
                var previous = observed.get(key);
                if (previous != null && !Mapper.isAir(previous.voxel)) continue;
                long voxel = reader.read(cursor, 0);
                if (observed.size() < 28 || previous != null) {
                    observed.put(key, new Sample(group, cursor.immutable(), state, name, voxel));
                }
            }
        }
    }

    private static JsonObject realSample(Minecraft minecraft, Reader reader, Sample sample) throws Exception {
        var row = new JsonObject();
        row.addProperty("material", sample.group);
        row.addProperty("position", sample.pos.toShortString());
        row.addProperty("clientBiome", sample.biome);
        row.addProperty("clientResolvedBiome", minecraft.level.getBiome(sample.pos).unwrapKey().orElseThrow().location().toString());
        row.addProperty("blendRadius", minecraft.options.biomeBlendRadius().get());
        row.addProperty("clientState", sample.state.toString());
        row.addProperty("clientBlended", rgb(color(minecraft, sample.state, minecraft.level, sample.pos)));
        if (!Mapper.isAir(sample.voxel)) {
            int block = Mapper.getBlockId(sample.voxel);
            int biome = Mapper.getBiomeId(sample.voxel);
            var storedState = reader.mapper.getBlockStateFromBlockId(block);
            row.addProperty("voxyBiome", reader.biome(biome));
            row.addProperty("voxyState", storedState.toString());
            row.addProperty("biomeMatches", sample.biome.equals(reader.biome(biome)));
            row.addProperty("blockMatches", sample.state == storedState);
            row.add("gpu", reader.tint(block, biome));
        }
        var mips = new JsonArray();
        for (int lod = 1; lod <= 4; lod++) {
            var mip = new JsonObject();
            int x = sample.pos.getX() >> lod;
            int y = sample.pos.getY() >> lod;
            int z = sample.pos.getZ() >> lod;
            long voxel = reader.read(lod, x, y, z);
            mip.addProperty("lod", lod);
            mip.addProperty("sectionAvailable", reader.hasSection(lod, x, y, z));
            if (!Mapper.isAir(voxel)) {
                int block = Mapper.getBlockId(voxel);
                int biome = Mapper.getBiomeId(voxel);
                mip.addProperty("state", reader.mapper.getBlockStateFromBlockId(block).toString());
                mip.addProperty("biome", reader.biome(biome));
                mip.add("gpu", reader.tint(block, biome));
                int next = lod - 1;
                int a = x << 1, b = y << 1, c = z << 1;
                if (reader.hasSection(next, a, b, c)) {
                    long expected = Mipper.mip(lod,
                            reader.read(next, a, b, c), reader.read(next, a + 1, b, c),
                            reader.read(next, a, b, c + 1), reader.read(next, a + 1, b, c + 1),
                            reader.read(next, a, b + 1, c), reader.read(next, a + 1, b + 1, c),
                            reader.read(next, a, b + 1, c + 1), reader.read(next, a + 1, b + 1, c + 1), reader.mapper);
                    mip.addProperty("childBlockAndBiomeMatch", Mapper.withLight(expected, 0) == Mapper.withLight(voxel, 0));
                }
            }
            mips.add(mip);
        }
        row.add("mips", mips);
        return row;
    }

    private static JsonArray palette(Minecraft minecraft, Reader reader, Map<String, Sample> observed) throws Exception {
        var table = new JsonArray();
        var selected = new LinkedHashMap<String, Mapper.StateEntry>();
        for (var entry : reader.mapper.getStateEntries()) {
            String group = group(entry.state);
            if (group == null || !reader.bakery.factory.hasModelForBlockId(entry.id)) continue;
            var existing = selected.get(group);
            if (existing == null || preferred(entry.state) && !preferred(existing.state)) {
                selected.put(group, entry);
            }
        }
        var registry = minecraft.level.registryAccess().lookupOrThrow(Registries.BIOME);
        var selectedBiomes = new LinkedHashMap<String, Mapper.BiomeEntry>();
        var actualBiomes = new HashSet<String>();
        for (var sample : observed.values()) actualBiomes.add(sample.biome);
        for (var entry : reader.biomes) {
            if (entry != null && actualBiomes.contains(entry.biome)) selectedBiomes.put(entry.biome, entry);
        }
        for (String climate : CLIMATES) {
            Arrays.stream(reader.biomes).filter(entry -> entry != null && climate.equals(entry.biome))
                    .findFirst().ifPresent(entry -> selectedBiomes.putIfAbsent(climate, entry));
        }
        var waterColours = new HashSet<Integer>();
        for (var entry : reader.biomes) {
            if (entry == null || waterColours.size() >= 4) continue;
            var biome = registry.get(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(entry.biome)));
            if (biome.isPresent() && waterColours.add(biome.get().value().getWaterColor())) {
                selectedBiomes.putIfAbsent(entry.biome, entry);
            }
        }
        for (var model : selected.entrySet()) for (var location : selectedBiomes.values()) {
            var holder = registry.get(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(location.biome)));
            if (holder.isEmpty()) continue;
            var entry = model.getValue();
            int expected = color(minecraft, entry.state, new SingleBiome(entry.state, holder.get().value()), BlockPos.ZERO);
            var row = reader.tint(entry.id, location.id);
            row.addProperty("material", model.getKey());
            row.addProperty("block", entry.state.toString());
            row.addProperty("biome", location.biome);
            row.addProperty("clientUnblended", rgb(expected));
            row.addProperty("rgbMatches", expected == -1 ? !row.has("gpuRgb")
                    : row.has("gpuRgb") && rgb(expected).equals(row.get("gpuRgb").getAsString()));
            table.add(row);
        }
        return table;
    }

    private static Object field(Object instance, String name) throws ReflectiveOperationException {
        var field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static String group(BlockState state) {
        if (state.is(Blocks.GRASS_BLOCK)) return "grass_block";
        if (state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN)) return "grass_plant";
        if (state.getBlock() instanceof LeavesBlock) return "leaves";
        if (state.is(Blocks.WATER)) return "water";
        if (BuiltInRegistries.BLOCK.getKey(state.getBlock()).equals(GRASS_SLAB)) return "grass_slab";
        return null;
    }

    private static boolean preferred(BlockState state) {
        if (BuiltInRegistries.BLOCK.getKey(state.getBlock()).equals(GRASS_SLAB)) {
            return state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                    && !state.getValue(BlockStateProperties.SNOWY)
                    && state.getValues().entrySet().stream().anyMatch(entry ->
                    entry.getKey().getName().equals("generated") && Boolean.TRUE.equals(entry.getValue()));
        }
        return state.is(Blocks.OAK_LEAVES) || state.is(Blocks.SHORT_GRASS)
                || state == state.getBlock().defaultBlockState();
    }

    private static int color(Minecraft minecraft, BlockState state, BlockAndTintGetter view, BlockPos pos) {
        var colors = minecraft.getBlockColors();
        int color = colors.getColor(state, view, pos, 0);
        return color == -1 ? colors.getColor(state, view, pos, 1) : color;
    }

    private static String rgb(int value) {
        return value == -1 ? "none" : String.format("#%06x", value & 0xffffff);
    }

    private record Sample(String group, BlockPos pos, BlockState state, String biome, long voxel) {}

    private record SingleBiome(BlockState state, Biome biome) implements BlockAndTintGetter {
        @Override public float getShade(net.minecraft.core.Direction direction, boolean shade) { return 1; }
        @Override public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() { throw new UnsupportedOperationException(); }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return resolver.getColor(biome, pos.getX(), pos.getZ()); }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return state; }
        @Override public FluidState getFluidState(BlockPos pos) { return state.getFluidState(); }
        @Override public int getHeight() { return 384; }
        @Override public int getMinBuildHeight() { return -64; }
    }

    private static final class Reader {
        private final WorldEngine engine;
        private final Mapper mapper;
        private final Mapper.BiomeEntry[] biomes;
        private final ModelBakerySubsystem bakery;
        private final GlBuffer modelBuffer;
        private final int[] colourData = new int[1 << 16];
        private final Map<Integer, int[]> models = new HashMap<>();
        private final Map<SectionKey, long[]> sections = new HashMap<>();

        private Reader(WorldEngine engine, ModelBakerySubsystem bakery) throws Exception {
            this.engine = engine;
            this.mapper = engine.getMapper();
            this.biomes = mapper.getBiomeEntries();
            this.bakery = bakery;
            var store = bakery.getStore();
            this.modelBuffer = (GlBuffer) field(store, "modelBuffer");
            var colourBuffer = (GlBuffer) field(store, "modelColourBuffer");
            GL45.glGetNamedBufferSubData(colourBuffer.id, 0, colourData);
        }

        private String biome(int id) {
            return id >= 0 && id < biomes.length && biomes[id] != null ? biomes[id].biome : "unmapped:" + id;
        }

        private JsonObject tint(int block, int biome) {
            var result = new JsonObject();
            if (!bakery.factory.hasModelForBlockId(block)) {
                result.addProperty("baked", false);
                return result;
            }
            int id = bakery.factory.getModelId(block);
            var header = models.computeIfAbsent(id, model -> {
                var values = new int[8];
                GL45.glGetNamedBufferSubData(modelBuffer.id, (long) model * ModelStore.MODEL_SIZE, values);
                return values;
            });
            int flags = header[6];
            boolean hasTint = (flags & 1) != 0;
            boolean byBiome = (flags & 2) != 0;
            int faceMask = 0;
            for (int face = 0; face < 6; face++) {
                if (header[face] != -1 && ((header[face] >>> 24) & 3) != 0) faceMask |= 1 << face;
            }
            result.addProperty("baked", true);
            result.addProperty("modelId", id);
            result.addProperty("tintedFaces", faceMask);
            result.addProperty("usesBiomeTable", byBiome);
            long index = (long) header[7] + biome;
            if (hasTint && (!byBiome || index >= 0 && index < colourData.length)) {
                int color = byBiome ? colourData[(int) index] : header[7];
                result.addProperty("gpuRgb", String.format("#%06x", color & 0xffffff));
                result.addProperty("gpuAlpha", color >>> 24);
            }
            return result;
        }

        private long read(BlockPos pos, int lod) {
            return read(lod, pos.getX() >> lod, pos.getY() >> lod, pos.getZ() >> lod);
        }

        private boolean hasSection(int lod, int x, int y, int z) {
            return data(lod, x, y, z).length != 0;
        }

        private long read(int lod, int x, int y, int z) {
            var data = data(lod, x, y, z);
            return data.length == 0 ? 0 : data[WorldSection.getIndex(x & 31, y & 31, z & 31)];
        }

        private long[] data(int lod, int x, int y, int z) {
            return sections.computeIfAbsent(new SectionKey(lod, x >> 5, y >> 5, z >> 5), key -> {
                var section = engine.acquireIfExists(key.lod, key.x, key.y, key.z);
                if (section == null) return new long[0];
                try {
                    return section.copyData();
                } finally {
                    section.release();
                }
            });
        }
    }

    private record SectionKey(int lod, int x, int y, int z) {}
}
