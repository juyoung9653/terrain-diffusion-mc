package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

/**
 * World-local adapters for structures whose original biome is deliberately not
 * part of TD's natural biome palette.  These adapters never change a normal
 * world's predicate, placement, or registry data.
 */
public final class InstanceStructureCompatibility {
    private static final ResourceKey<Biome> UNDERGROUND_JUNGLE = biome("terralith", "cave/underground_jungle");
    private static final ResourceKey<Biome> DEEP_CAVES = biome("terralith", "cave/deep_caves");
    private static final ResourceKey<Biome> FUNGAL_CAVES = biome("terralith", "cave/fungal_caves");
    private static final ResourceKey<Biome> MANGROVE_SWAMP = biome("terrain-diffusion-mc", "ecology/mangrove_swamp");

    private static final Map<String, ResourceKey<Biome>> BIOMES = Map.ofEntries(
            Map.entry("hopo:portal/overworld/portal_lush", UNDERGROUND_JUNGLE),
            Map.entry("hopo:portal/overworld/portal_dripstone", DEEP_CAVES),
            Map.entry("cataclysm:amethyst_nest", UNDERGROUND_JUNGLE),
            Map.entry("structory:swamp_ruin", MANGROVE_SWAMP),
            Map.entry("terralith:underground/oak_cabin", UNDERGROUND_JUNGLE),
            Map.entry("terralith:underground_cabin", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_lush", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_dripstone", DEEP_CAVES),
            Map.entry("bettermineshafts:mineshaft_mushroom", FUNGAL_CAVES));

    private InstanceStructureCompatibility() { }

    // One ecological destination per native habitat. Do not substitute ordinary
    // desert for badlands, surface forests for caves, or shallow water for deep sea.
    private static final Map<ResourceKey<Biome>, ResourceKey<Biome>> HABITATS = habitats();

    private static Map<ResourceKey<Biome>, ResourceKey<Biome>> habitats() {
        Map<ResourceKey<Biome>, ResourceKey<Biome>> result = new HashMap<>();
        match(result, "desert", "desert");
        match(result, "temperate_grassland", "plains", "sunflower_plains", "meadow");
        match(result, "temperate_forest", "forest", "dark_forest", "old_growth_birch_forest");
        match(result, "temperate_woodland", "birch_forest", "flower_forest", "cherry_grove");
        match(result, "boreal_forest", "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga");
        match(result, "montane_forest", "windswept_forest");
        match(result, "dry_grassland", "savanna");
        match(result, "dry_woodland", "savanna_plateau", "windswept_savanna");
        match(result, "tropical_forest", "jungle", "bamboo_jungle");
        match(result, "tropical_woodland", "sparse_jungle");
        match(result, "snowy_boreal_forest", "snowy_taiga", "grove");
        match(result, "snowy_tundra", "snowy_plains");
        match(result, "alpine_tundra", "snowy_slopes", "jagged_peaks");
        match(result, "glacial_highlands", "frozen_peaks", "ice_spikes");
        match(result, "freshwater_swamp", "swamp");
        match(result, "mangrove_swamp", "mangrove_swamp");
        result.put(biome("minecraft", "lush_caves"), UNDERGROUND_JUNGLE);
        result.put(biome("minecraft", "dripstone_caves"), DEEP_CAVES);
        result.put(biome("terralith", "glacial_chasm"), biome("terrain-diffusion-mc", "ecology/glacial_highlands"));
        return Map.copyOf(result);
    }

    private static void match(Map<ResourceKey<Biome>, ResourceKey<Biome>> result, String destination, String... origins) {
        var target = biome("terrain-diffusion-mc", "ecology/" + destination);
        for (String origin : origins) result.put(biome("minecraft", origin), target);
    }

    /** Resolve once per structure state, after native tags and TD village sets are final. */
    public static Map<Structure, Set<Holder<Biome>>> assignments(BiomeSource source, List<Holder<StructureSet>> sets) {
        var td = TerrainDiffusionBiomeSources.find(source);
        if (td == null || !td.naturalBiomes()) return Map.of();
        var outputs = td.locatePalette(source);
        Map<Structure, Set<Holder<Biome>>> result = new HashMap<>();
        for (var set : sets) for (var entry : set.value().structures()) {
            var targets = destinations(entry.structure(), outputs);
            if (!targets.isEmpty()) result.put(entry.structure().value(), targets);
        }
        return Map.copyOf(result);
    }

    private static Set<Holder<Biome>> destinations(Holder<Structure> entry, Set<Holder<Biome>> outputs) {
        // A pack with any reachable habitat already owns the distribution. Empty
        // tags (including intentionally disabled entries) cannot produce matches.
        var nativeBiomes = entry.value().biomes();
        if (BIOMES.containsKey(id(entry)) || outputs.stream().anyMatch(nativeBiomes::contains)) return Set.of();
        Set<Holder<Biome>> targets = new HashSet<>();
        for (var origin : nativeBiomes) {
            var target = origin.unwrapKey().map(HABITATS::get).orElse(null);
            if (target != null) for (var output : outputs) if (output.is(target)) targets.add(output);
        }
        return Set.copyOf(targets);
    }

    private static ResourceKey<Biome> biome(String namespace, String path) {
        return ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    private static String id(Holder<Structure> structure) {
        return structure.unwrapKey().map(key -> key.location().toString()).orElse("");
    }

    private static boolean hasBiome(BiomeSource source, ResourceKey<Biome> target) {
        return TerrainDiffusionBiomeSources.isTerrainDiffusion(source)
                && source.possibleBiomes().stream().anyMatch(biome -> biome.is(target));
    }

    private static boolean applies(Holder<Structure> structure, BiomeSource source) {
        ResourceKey<Biome> target = BIOMES.get(id(structure));
        return target != null && hasBiome(source, target);
    }

    /** Preserve a set when TD supplies an explicit replacement biome for a member. */
    public static boolean retainsSet(StructureSet set, BiomeSource source) {
        var td = TerrainDiffusionBiomeSources.find(source);
        if (td == null) return false;
        if (set.structures().stream().anyMatch(entry -> applies(entry.structure(), source))) return true;
        if (!td.naturalBiomes()) return false;
        var outputs = td.locatePalette(source);
        return set.structures().stream().anyMatch(entry -> !destinations(entry.structure(), outputs).isEmpty());
    }

    /** Keep locate's placement map aligned with {@link #retainsSet}. */
    public static void addPlacements(BiomeSource source, List<Holder<StructureSet>> sets,
                                     Map<Structure, List<StructurePlacement>> placements,
                                     Map<Structure, Set<Holder<Biome>>> assignments) {
        if (!TerrainDiffusionBiomeSources.isTerrainDiffusion(source)) return;
        for (Holder<StructureSet> holder : sets) {
            for (var entry : holder.value().structures()) {
                if (!assignments.containsKey(entry.structure().value()) && !applies(entry.structure(), source)) continue;
                List<StructurePlacement> values = placements.computeIfAbsent(entry.structure().value(),
                        ignored -> new ArrayList<>());
                if (!values.contains(holder.value().placement())) values.add(holder.value().placement());
            }
        }
    }

    /** Add only the mapped TD biome while preserving the structure's original predicate. */
    public static Predicate<Holder<Biome>> validBiomes(BiomeSource source, String structureId,
                                                       Predicate<Holder<Biome>> original, Set<Holder<Biome>> targets) {
        if (targets.isEmpty() || !TerrainDiffusionBiomeSources.isTerrainDiffusion(source))
            return validBiomes(source, structureId, original);
        return targets::contains;
    }

    public static Predicate<Holder<Biome>> validBiomes(BiomeSource source, String structureId,
                                                        Predicate<Holder<Biome>> original) {
        ResourceKey<Biome> target = BIOMES.get(structureId);
        if (target == null || !hasBiome(source, target)) return original;
        return biome -> original.test(biome) || biome.is(target);
    }

    /** Keep fast locate's coarse candidate ranking on the same eligibility rule. */
    public static void addEligibleBiomes(BiomeSource source, String structureId,
                                         java.util.Set<Holder<Biome>> accepted) {
        ResourceKey<Biome> target = BIOMES.get(structureId);
        if (target == null || !TerrainDiffusionBiomeSources.isTerrainDiffusion(source)) return;
        source.possibleBiomes().stream().filter(biome -> biome.is(target)).forEach(accepted::add);
    }
}
