package net.minecraft.world.level.levelgen.structure;

import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

public record Structure(List<Holder<Biome>> biomes) {
    public Structure() { this(List.of()); }
}
