package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.geology.CaveEcology;
import com.github.xandergos.terraindiffusionmc.world.geology.CaveEcology.Habitat;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

import java.util.EnumMap;
import java.util.stream.Stream;

/** Registry-bound palette for independent natural worlds. Legacy worlds never resolve these keys. */
public final class IndependentCaves {
    private final EnumMap<Habitat, Holder<Biome>> biomes = new EnumMap<>(Habitat.class);
    private static final ThreadLocal<CaveEcology> ECOLOGY = ThreadLocal.withInitial(
            () -> new CaveEcology(WorldPipelineModelConfig.nativeResolution()));
    private static final ThreadLocal<CaveEcology> REGIONAL = ThreadLocal.withInitial(
            () -> new CaveEcology(WorldPipelineModelConfig.nativeResolution(), true));
    private static final ThreadLocal<CaveEcology> DRY_BASEMENT = ThreadLocal.withInitial(
            () -> new CaveEcology(WorldPipelineModelConfig.nativeResolution(), true, true));
    private final ThreadLocal<CaveEcology> ecology;

    public IndependentCaves(HolderGetter<Biome> lookup, boolean regionalStrata) {
        this(lookup, regionalStrata ? 5 : 4);
    }

    public IndependentCaves(HolderGetter<Biome> lookup, int naturalProfile) {
        ecology = naturalProfile == 6 ? DRY_BASEMENT : naturalProfile == 5 ? REGIONAL : ECOLOGY;
        for (Habitat h : Habitat.values()) {
            ResourceKey<Biome> key = switch (h) {
                case LUSH -> Biomes.LUSH_CAVES;
                case DRIPSTONE -> Biomes.DRIPSTONE_CAVES;
                case DEEP_DARK -> Biomes.DEEP_DARK;
                case STONE -> key("stone_gallery");
                case ICE -> key("ice");
                case EVAPORITE -> key("evaporite");
                case SULFUR -> key("sulfur");
                case FUNGAL -> key("fungal");
                case AQUIFER -> key("aquifer");
            };
            biomes.put(h, lookup.getOrThrow(key));
        }
    }

    private static ResourceKey<Biome> key(String path) {
        return ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(
                "terrain-diffusion-mc", "cave/" + path));
    }

    public Stream<Holder<Biome>> possible() { return biomes.values().stream(); }

    public boolean contains(Holder<Biome> biome) { return biomes.containsValue(biome); }

    public Holder<Biome> select(long seed, int x, int y, int z, int scale, int minY, int groundY,
                                float temperature, float moisture, float slope, short metres) {
        var kind = ecology.get().select(seed, x, y, z, scale, minY, groundY, temperature, moisture, slope, metres);
        return kind == null ? null : biomes.get(kind);
    }
}
