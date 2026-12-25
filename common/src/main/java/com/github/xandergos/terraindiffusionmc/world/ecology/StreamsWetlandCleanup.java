package com.github.xandergos.terraindiffusionmc.world.ecology;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.material.Fluids;

import java.lang.reflect.Method;
import java.util.List;

import static com.github.xandergos.terraindiffusionmc.world.ecology.WetlandRemnantPolicy.Cell;

/** Streams 3.0.0-pre218 can carve the bottom out of a perched TD wetland without clearing its top. */
public final class StreamsWetlandCleanup implements WetlandRemnantPolicy.Grid {
    private static volatile boolean enabled;
    private static final ResourceLocation STREAM = ResourceLocation.fromNamespaceAndPath("streamsreflowing", "stream");
    private static final ResourceLocation MUD_SLAB = ResourceLocation.fromNamespaceAndPath("terrain_slabs", "mud_slab");
    private final WorldGenLevel level;
    private final NaturalEcology.PlannedWaterLevels water;
    private final List<EcoSurfaceFeature.StructureProtection> pieces;
    private final Block stream;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

    public static void enable() {
        enabled = true;
    }

    static boolean clean(WorldGenLevel level, ChunkGenerator generator, int x, int z,
                         List<EcoSurfaceFeature.StructureProtection> pieces) {
        if (!enabled || level.getLevel().dimension() != Level.OVERWORLD) return false;
        var water = NaturalEcology.plannedWaterLevels(generator);
        Block stream = BuiltInRegistries.BLOCK.getOptional(STREAM).orElse(null);
        if (water == null || stream == null) return false;
        return WetlandRemnantPolicy.clean(new StreamsWetlandCleanup(level, water, pieces, stream),
                x, z, generator.getSeaLevel());
    }

    private StreamsWetlandCleanup(WorldGenLevel level, NaturalEcology.PlannedWaterLevels water,
                                   List<EcoSurfaceFeature.StructureProtection> pieces, Block stream) {
        this.level = level;
        this.water = water;
        this.pieces = pieces;
        this.stream = stream;
    }

    public int waterLevel(int x, int z) {
        return water.levelAt(x, z);
    }

    public Cell cell(int x, int y, int z) {
        var state = level.getBlockState(cursor.set(x, y, z));
        if (state.isAir()) return Cell.AIR;
        if (state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)) return Cell.SOIL;
        if (state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS) || state.is(Blocks.FERN)
                || state.is(Blocks.LARGE_FERN)) return Cell.PLANT;
        if (state.is(Blocks.SUGAR_CANE)) return Cell.CANE;
        if (state.is(Blocks.WATER)) {
            var fluid = state.getFluidState();
            if (fluid.isSource()) return Cell.SOURCE;
            return fluid.getValue(net.minecraft.world.level.material.FlowingFluid.FALLING) ? Cell.FALLING : Cell.FLOW;
        }
        // Includes native currents, slabs, waterlogged supports and all unrecognised materials.
        return Cell.SOLID;
    }

    public boolean protectedAt(int x, int y, int z) {
        return EcoSurfaceFeature.intersectsStructureEnvelope(pieces, cursor.set(x, y, z));
    }

    public boolean mud(int x, int y, int z) {
        return level.getBlockState(cursor.set(x, y, z)).is(Blocks.MUD);
    }

    public boolean generatedWetMudSlab(int x, int y, int z) {
        var state = level.getBlockState(cursor.set(x, y, z));
        if (!MUD_SLAB.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) return false;
        var generated = state.getBlock().getStateDefinition().getProperty("generated");
        return generated != null && Boolean.TRUE.equals(state.getValues().get(generated))
                && state.hasProperty(BlockStateProperties.SLAB_TYPE)
                && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                && state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED);
    }

    public void drainSlab(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        var state = level.getBlockState(pos);
        if (generatedWetMudSlab(x, y, z))
            level.setBlock(pos, state.setValue(BlockStateProperties.WATERLOGGED, false), Block.UPDATE_CLIENTS);
    }

    public boolean clear(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        boolean removed = level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        if (removed && level.getBlockState(pos.below()).is(Blocks.WATER))
            level.scheduleTick(pos.below(), Fluids.WATER, Fluids.WATER.getTickDelay(level));
        return removed;
    }

    public boolean lowerRiver(int x, int y, int z, int maxDrop) {
        // Check only the owner, after proving the whole group unsupported. A cut can reach
        // into a bank-only chunk, where the current itself is across the boundary.
        for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) {
            if (dx * dx + dz * dz > 100 || (x + dx >> 4) != (x >> 4) || (z + dz >> 4) != (z >> 4)) continue;
            for (int drop = 2; drop <= maxDrop; drop++)
                if (level.getBlockState(cursor.set(x + dx, y - drop, z + dz)).is(stream)) return true;
        }
        return Plans.lower(level.getLevel(), x, y, z, 10, maxDrop);
    }

    public boolean lowerBank(int x, int y, int z) {
        return Plans.lower(level.getLevel(), x, y, z, 0, 8);
    }

    /** Optional, read-only Reflowing v1 API. planWithin never builds or waits for missing plates. */
    private static final class Plans {
        private static final Object API;
        private static final Method CARVED, WATERS, STREAMS, PLATES, TOUCHING, PLAN, CHANNEL, BANK, SURFACE;

        static {
            try {
                API = api("Reflowing").getMethod("api").invoke(null);
                CARVED = api("ReflowingApi").getMethod("streamsCarved");
                WATERS = api("ReflowingApi").getMethod("waters", ServerLevel.class);
                STREAMS = api("Waters").getMethod("streams");
                PLATES = api("Waters").getMethod("plates");
                TOUCHING = api("Plates").getMethod("touchingBox", int.class, int.class, int.class, int.class);
                PLAN = api("Streams").getMethod("planWithin", api("PlateRef"), int.class, int.class);
                CHANNEL = api("StreamPlan").getMethod("inChannel");
                BANK = api("StreamPlan").getMethod("inCorridor");
                SURFACE = api("StreamPlan").getMethod("waterSurfaceY");
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot bind Reflowing v1 wetland queries", error);
            }
        }

        private static Class<?> api(String type) throws ClassNotFoundException {
            return Class.forName("dev.reflowing.api.v1." + type);
        }

        static boolean lower(ServerLevel level, int x, int y, int z, int radius, int maxDrop) {
            try {
                if (!(boolean) CARVED.invoke(API)) return false;
                Object waters = WATERS.invoke(API, level);
                if (waters == null) return false;
                Object streams = STREAMS.invoke(waters);
                Object[] plates = (Object[]) TOUCHING.invoke(PLATES.invoke(waters), x - radius, z - radius,
                        x + radius, z + radius);
                for (Object plate : plates) {
                    for (int dx = -radius; dx <= radius; dx += 5) for (int dz = -radius; dz <= radius; dz += 5) {
                        if (dx * dx + dz * dz > radius * radius) continue;
                        Object plan = PLAN.invoke(streams, plate, x + dx, z + dz);
                        if (plan == null || !(boolean) CHANNEL.invoke(plan)
                                && (radius != 0 || !(boolean) BANK.invoke(plan))) continue;
                        int drop = y - (int) SURFACE.invoke(plan);
                        if (drop >= 2 && drop <= maxDrop) return true;
                    }
                }
                return false;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read Reflowing v1 wetland plans", error);
            }
        }
    }
}
