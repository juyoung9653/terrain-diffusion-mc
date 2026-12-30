package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.geology.RiverChannelData;
import com.github.xandergos.terraindiffusionmc.world.geology.RiverChannelDataHolder;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.Map;

@Mixin(ChunkAccess.class)
public abstract class ChunkAccessRiverChannelDataMixin implements RiverChannelDataHolder, SurfaceRiverCurrents.Holder {
    @Unique
    private final Map<Integer, RiverChannelData.Entry> terrainDiffusion$riverChannelEntries = RiverChannelData.newStorage();

    @Unique
    private volatile SurfaceRiverCurrents.Storage terrainDiffusion$surfaceCurrents;

    @Override
    public Map<Integer, RiverChannelData.Entry> terrainDiffusion$riverChannelEntries() {
        return terrainDiffusion$riverChannelEntries;
    }

    @Override
    public SurfaceRiverCurrents.Storage terrainDiffusion$surfaceCurrents() {
        return terrainDiffusion$surfaceCurrents;
    }

    @Override
    public void terrainDiffusion$setSurfaceCurrents(SurfaceRiverCurrents.Storage storage) {
        terrainDiffusion$surfaceCurrents = storage;
    }
}
