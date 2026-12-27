package net.minecraft.world.level.levelgen.structure;

import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;

public class Structure {
    private final List<Holder<Biome>> biomes;
    private final GenerationStep.Decoration step;

    public Structure() {
        this(List.of());
    }

    public Structure(List<Holder<Biome>> biomes) {
        this(biomes, GenerationStep.Decoration.SURFACE_STRUCTURES);
    }

    public Structure(List<Holder<Biome>> biomes, GenerationStep.Decoration step) {
        this.biomes = List.copyOf(biomes);
        this.step = step;
    }

    public GenerationStep.Decoration step() {
        return step;
    }

    public List<Holder<Biome>> biomes() {
        return biomes;
    }
}
