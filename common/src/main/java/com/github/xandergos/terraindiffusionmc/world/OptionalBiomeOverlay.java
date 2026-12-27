package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

import java.util.Map;
import java.util.EnumMap;
import java.util.stream.Stream;

/** Optional tag entries resolve after dynamic registry loading, without creating missing biome holders. */
final class OptionalBiomeOverlay {
    private static final TagKey<Biome> AVAILABLE = TagKey.create(Registries.BIOME,
            ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "regional_overlay"));
    private static final ResourceKey<Biome> SEASONAL = key("biomesoplenty:seasonal_forest");
    private static final ResourceKey<Biome> LAVENDER = key("biomesoplenty:lavender_field");
    private static final ResourceKey<Biome> REDWOOD = key("biomesoplenty:redwood_forest");
    private static final ResourceKey<Biome> MAPLE = key("regions_unexplored:maple_forest");
    private static final Map<ResourceKey<Biome>, ResourceKey<Biome>> TARGETS = Map.of(
            key("terrain-diffusion-mc:ecology/temperate_forest"), SEASONAL,
            key("minecraft:forest"), SEASONAL,
            key("minecraft:birch_forest"), SEASONAL,
            key("terralith:lavender_forest"), SEASONAL,
            key("terrain-diffusion-mc:ecology/temperate_grassland"), LAVENDER,
            key("minecraft:meadow"), LAVENDER,
            key("terralith:lavender_valley"), LAVENDER,
            key("terrain-diffusion-mc:ecology/temperate_rainforest"), REDWOOD,
            key("terralith:yosemite_lowlands"), REDWOOD);
    private final HolderSet.Named<Biome> available;

    private final boolean realism;
    private final Map<RegionalHabitats, HolderSet.Named<Biome>> regions = new EnumMap<>(RegionalHabitats.class);

    OptionalBiomeOverlay(HolderGetter<Biome> lookup) { this(lookup, false); }

    OptionalBiomeOverlay(HolderGetter<Biome> lookup, boolean realism) {
        this.realism = realism;
        available = lookup.get(AVAILABLE).orElse(null);
        if (realism) for (var habitat : RegionalHabitats.values()) {
            var id = ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "regional/" + habitat.path);
            lookup.get(TagKey.create(Registries.BIOME, id)).ifPresent(tag -> regions.put(habitat, tag));
        }
    }

    Stream<Holder<Biome>> possible() {
        if (realism) return regions.values().stream().flatMap(HolderSet::stream).distinct();
        return available == null ? Stream.empty() : available.stream()
                .filter(holder -> holder.is(SEASONAL) || holder.is(LAVENDER) || holder.is(REDWOOD) || holder.is(MAPLE));
    }

    java.util.List<Holder<Biome>> outputsFor(java.util.Set<Holder<Biome>> bases) {
        if (realism) return possible().toList();
        var targets = bases.stream().map(base -> TARGETS.get(base.unwrapKey().orElseThrow()))
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (targets.contains(SEASONAL)) targets.add(MAPLE);
        return possible().filter(h -> targets.contains(h.unwrapKey().orElseThrow())).toList();
    }

    Holder<Biome> select(Holder<Biome> base, int x, int z) {
        if (realism || available == null || available.size() == 0 || base == null) return base;
        var key = base.unwrapKey().orElse(null);
        var target = key == null ? null : TARGETS.get(key);
        if (target == null) return base;
        float patch = FeatureEcologyMath.broadPatch(LocalTerrainProvider.getSeed() ^ 0x526567696F6EL, x, z,
                320 * WorldScaleManager.getCurrentScale());
        if (patch < .68f) return base;
        Holder<Biome> match = null, maple = null;
        for (var holder : available) {
            if (holder.is(target)) match = holder;
            else if (target == SEASONAL && holder.is(MAPLE)) maple = holder;
        }
        if (maple != null && (match == null || patch > .81f)) return maple;
        return match == null ? base : match;
    }

    /** Null sample is a locate ranking hint. Confirmations always use the full climate and exact column. */
    Holder<Biome> selectLand(Holder<Biome> base, int x, int z, int id, Sample sample, float metres) {
        if (!realism) return select(base, x, z);
        var habitat = RegionalHabitats.forBiome(id);
        if (base == null || habitat == null) return base;
        var candidates = regions.get(habitat);
        if (candidates == null || candidates.size() == 0) return base;
        float weight = sample == null ? 1 : habitat.suitability(sample, metres);
        int index = RegionalHabitats.index(LocalTerrainProvider.getSeed(), x, z, WorldScaleManager.getCurrentScale(),
                candidates.size(), weight);
        return index < 0 ? base : candidates.get(index);
    }

    private static ResourceKey<Biome> key(String id) {
        return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id));
    }
}
