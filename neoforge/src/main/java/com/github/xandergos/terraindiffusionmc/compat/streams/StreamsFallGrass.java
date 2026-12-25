package com.github.xandergos.terraindiffusionmc.compat.streams;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FlowingFluid;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** One check of exposed grass beside a fresh cascade after its first fluid ticks. */
public final class StreamsFallGrass {
    private static final ResourceLocation STREAM = ResourceLocation.fromNamespaceAndPath("streamsreflowing", "stream");
    private final Map<LevelChunk, Check> pending = new WeakHashMap<>();
    private final Consumer<ServerTickEvent.Post> tick = this::afterTick;
    private boolean listening;

    public StreamsFallGrass() {
        NeoForge.EVENT_BUS.addListener(ChunkEvent.Load.class, this::loaded);
        NeoForge.EVENT_BUS.addListener(ChunkEvent.Unload.class, this::unloaded);
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, this::stopping);
    }

    private void loaded(ChunkEvent.Load event) {
        if (!event.isNewChunk() || !(event.getLevel() instanceof ServerLevel level)
                || level.dimension() != Level.OVERWORLD || !level.getServer().isSameThread()
                || !(event.getChunk() instanceof LevelChunk chunk)
                || chunk.getAllReferences().values().stream().anyMatch(references -> !references.isEmpty())
                || chunk.getAllStarts().values().stream().anyMatch(start -> start.isValid())) return;
        var source = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
        if (source == null || !source.naturalBiomes() || !source.ecologyShowcase().isEmpty()) return;
        var stream = BuiltInRegistries.BLOCK.getOptional(STREAM).orElse(null);
        if (stream == null || !containsStream(chunk, stream)) return;

        // ChunkEvent.Load can precede FULL. Read blocks from the supplied chunk only.
        List<BlockPos> grass = new ArrayList<>();
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = x0 + 1; x < x0 + 15; x++) for (int z = z0 + 1; z < z0 + 15; z++) {
            int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            if (chunk.getBlockState(cursor.set(x, y, z)) != Blocks.GRASS_BLOCK.defaultBlockState()
                    || !chunk.getBlockState(cursor.set(x, y - 1, z)).is(Blocks.DIRT)) continue;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                boolean found = false;
                for (int step = 1; step <= 2; step++) {
                    cursor.set(x, y + step + 1, z).move(side, step);
                    if (ChunkPos.asLong(cursor) != chunk.getPos().toLong()) break;
                    if (chunk.getBlockState(cursor).is(stream)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    grass.add(new BlockPos(x, y, z));
                    break;
                }
            }
        }
        if (grass.isEmpty()) return;
        pending.put(chunk, new Check(grass, stream));
        if (!listening) {
            NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, tick);
            listening = true;
        }
    }

    private static boolean containsStream(LevelChunk chunk, Block stream) {
        for (var section : chunk.getSections())
            if (!section.hasOnlyAir() && section.maybeHas(state -> state.is(stream))) return true;
        return false;
    }

    private void unloaded(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level && level.getServer().isSameThread()
                && event.getChunk() instanceof LevelChunk chunk) {
            pending.remove(chunk);
            stopWhenIdle();
        }
    }

    private void stopping(ServerStoppingEvent event) {
        pending.clear();
        stopWhenIdle();
    }

    private void afterTick(ServerTickEvent.Post event) {
        if (!event.getServer().tickRateManager().runsNormally()) return;
        pending.entrySet().removeIf(entry -> entry.getValue().finished(entry.getKey(), event));
        stopWhenIdle();
    }

    private void stopWhenIdle() {
        if (listening && pending.isEmpty()) {
            NeoForge.EVENT_BUS.unregister(tick);
            listening = false;
        }
    }

    private static final class Check {
        private final List<BlockPos> grass;
        private final Block stream;
        private int age, active;

        Check(List<BlockPos> grass, Block stream) {
            this.grass = grass;
            this.stream = stream;
        }

        boolean finished(LevelChunk chunk, ServerTickEvent.Post event) {
            if (++age > 1200 || !(chunk.getLevel() instanceof ServerLevel level)
                    || level.getServer() != event.getServer()) return true;
            var pos = chunk.getPos();
            var source = level.getChunkSource();
            if (!source.isPositionTicking(pos.toLong()) || !level.areEntitiesLoaded(pos.toLong())) return false;
            if (source.getChunkNow(pos.x, pos.z) != chunk) return true;
            // Discard a candidate as soon as a player can reach it or its original turf changes.
            grass.removeIf(p -> chunk.getBlockState(p) != Blocks.GRASS_BLOCK.defaultBlockState()
                    || !chunk.getBlockState(p.below()).is(Blocks.DIRT)
                    || level.players().stream().anyMatch(player -> !player.isSpectator()
                    && player.distanceToSqr(p.getX() + .5, p.getY() + .5, p.getZ() + .5) < 100));
            if (grass.isEmpty()) return true;
            if (++active < 25) return false;
            for (BlockPos p : grass) {
                var water = chunk.getBlockState(p.above());
                if (water.is(stream) && water.getFluidState().getAmount() == 8
                        && water.getFluidState().getOptionalValue(FlowingFluid.FALLING).orElse(false)
                        && chunk.getBlockState(p.above(2)).is(stream))
                    level.setBlock(p, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            return true;
        }
    }
}
