package dev.juyoung.asyncmaps;

import net.mehvahdjukaar.supplementaries.common.entities.trades.AdventurerMapsHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Resolve the 128² preview samples without loading live chunks or touching saved map data. */
public final class MapPreview {
    private static final ThreadLocal<MapPreview> ACTIVE = new ThreadLocal<>();
    private final int step;
    private final CompoundTag request;

    private final BiomeManager biomes;
    private final int left;
    private final int top;
    private final List<Holder<Biome>> samples = new ArrayList<>(128 * 128);
    private volatile boolean cancelled;
    private volatile int rows;

    MapPreview(ServerLevel level, BlockPos target, CompoundTag request) {
        this.request = request;
        step = 1 << request.getInt("zoom");
        int width = 128 * step;
        var source = level.getChunkSource().getGenerator().getBiomeSource();
        var sampler = level.getChunkSource().randomState().sampler();
        biomes = level.getBiomeManager().withDifferentSource((x, y, z) -> source.getNoiseBiome(x, y, z, sampler));
        // Same grid origin as MapItemSavedData.createFresh and MapItem.renderBiomePreviewMap.
        left = Math.floorDiv(target.getX() + 64, width) * width - 64;
        top = Math.floorDiv(target.getZ() + 64, width) * width - 64;
    }

    void cancel() {
        cancelled = true;
    }

    int rows() {
        return rows;
    }

    void sample() {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                if (cancelled || Thread.currentThread().isInterrupted()) throw new CancellationException();
                samples.add(biomes.getBiome(pos.set(left + x * step, 0, top + z * step)));
            }
            rows = z + 1;
        }
    }

    public static MapPreview current() {
        return ACTIVE.get();
    }

    public Holder<Biome> at(BlockPos pos) {
        int x = (pos.getX() - left) / step;
        int z = (pos.getZ() - top) / step;
        return samples.get(z * 128 + x);
    }

    ItemStack create(ServerLevel level, BlockPos pos, Holder<Structure> structure) {
        ACTIVE.set(this);
        try {
            return AdventurerMapsHandler.createStructureMap(level, pos, structure, request.getInt("zoom"),
                    request.contains("icon") ? ResourceLocation.parse(request.getString("icon")) : null,
                    request.contains("name") ? request.getString("name") : null, request.getInt("tint"));
        } finally {
            ACTIVE.remove();
        }
    }
}
