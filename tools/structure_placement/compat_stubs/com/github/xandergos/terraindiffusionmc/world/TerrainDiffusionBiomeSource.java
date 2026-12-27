package com.github.xandergos.terraindiffusionmc.world;

import java.util.List;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;

/** TD can advertise biomes that its current world settings never generate. */
public final class TerrainDiffusionBiomeSource extends BiomeSource {
    private final Set<Holder<Biome>> outputs;
    private final boolean independent;

    public TerrainDiffusionBiomeSource(List<Holder<Biome>> advertised, Set<Holder<Biome>> outputs) {
        this(advertised, outputs, false);
    }

    public TerrainDiffusionBiomeSource(List<Holder<Biome>> advertised, Set<Holder<Biome>> outputs, boolean independent) {
        super(true, advertised);
        this.outputs = outputs;
        this.independent = independent;
    }

    public boolean independentBiomes() { return independent; }

    public Set<Holder<Biome>> locatePalette(BiomeSource active) {
        return outputs;
    }
}
