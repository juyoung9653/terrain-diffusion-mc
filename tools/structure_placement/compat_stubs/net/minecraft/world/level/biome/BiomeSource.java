package net.minecraft.world.level.biome;

import java.util.List;
import net.minecraft.core.Holder;

public class BiomeSource {
    public final boolean td;
    public boolean natural = true;
    public boolean naturalBiomes() { return natural; }
    public java.util.Set<Holder<Biome>> outputs;
    public java.util.Set<Holder<Biome>> locatePalette(BiomeSource active) {
        return outputs == null ? java.util.Set.copyOf(biomes) : outputs;
    }
    private final List<Holder<Biome>> biomes;

    public BiomeSource(boolean td, List<Holder<Biome>> biomes) {
        this.td = td;
        this.biomes = biomes;
    }

    public List<Holder<Biome>> possibleBiomes() {
        return biomes;
    }
}
