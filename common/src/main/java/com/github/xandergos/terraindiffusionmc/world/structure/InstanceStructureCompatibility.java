package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.GenerationStep;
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
    private static final Map<ResourceKey<Biome>, ResourceKey<Biome>> INDEPENDENT_CAVES = Map.of(
            UNDERGROUND_JUNGLE, biome("minecraft", "lush_caves"),
            DEEP_CAVES, biome("minecraft", "dripstone_caves"),
            FUNGAL_CAVES, biome("terrain-diffusion-mc", "cave/fungal"));

    private static final Map<String, ResourceKey<Biome>> EXPLICIT = Map.ofEntries(
            Map.entry("hopo:portal/overworld/portal_lush", UNDERGROUND_JUNGLE),
            Map.entry("hopo:portal/overworld/portal_dripstone", DEEP_CAVES),
            Map.entry("cataclysm:amethyst_nest", UNDERGROUND_JUNGLE),
            Map.entry("structory:swamp_ruin", MANGROVE_SWAMP),
            Map.entry("terralith:underground/oak_cabin", UNDERGROUND_JUNGLE),
            Map.entry("terralith:underground_cabin", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_lush", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_dripstone", DEEP_CAVES),
            Map.entry("bettermineshafts:mineshaft_mushroom", FUNGAL_CAVES));

    // The land tag sources in tools/ecology/generate_biomes.py. Wetlands have their
    // own placement rules. A biome name fragment or a general climate is not a match.
    private static final Map<ResourceKey<Biome>, ResourceKey<Biome>> LAND = landSources();

    private static Map<ResourceKey<Biome>, ResourceKey<Biome>> landSources() {
        Map<ResourceKey<Biome>, ResourceKey<Biome>> result = new HashMap<>();
        Map.ofEntries(
                Map.entry("plains", List.of("temperate_grassland", "cold_grassland", "steppe")),
                Map.entry("forest", List.of("temperate_forest", "temperate_woodland", "temperate_rainforest")),
                Map.entry("taiga", List.of("boreal_forest", "boreal_woodland", "montane_forest")),
                Map.entry("snowy_taiga", List.of("snowy_boreal_forest", "snowy_boreal_woodland")),
                Map.entry("savanna", List.of("dry_woodland", "dry_grassland")),
                Map.entry("jungle", List.of("tropical_forest", "tropical_woodland")),
                Map.entry("desert", List.of("desert")),
                Map.entry("snowy_plains", List.of("snowy_tundra")),
                Map.entry("snowy_slopes", List.of("alpine_tundra")),
                Map.entry("frozen_peaks", List.of("glacial_highlands"))
        ).forEach((vanilla, targets) -> targets.forEach(target ->
                result.put(biome("terrain-diffusion-mc", "ecology/" + target), biome("minecraft", vanilla))));
        return Map.copyOf(result);
    }

    // possibleBiomes advertises dormant vanilla land as well. Resolve the actual
    // producer palette (including any injector layers) once per active source,
    // outside the per-candidate native biome predicate.
    private record Palette(Set<Holder<Biome>> outputs, Map<Holder<Biome>, ResourceKey<Biome>> land) {
        static Palette of(BiomeSource source) {
            var outputs = TerrainDiffusionBiomeSources.find(source).locatePalette(source);
            Map<Holder<Biome>, ResourceKey<Biome>> land = new HashMap<>();
            for (var holder : outputs)
                holder.unwrapKey().map(LAND::get).ifPresent(key -> land.put(holder, key));
            return new Palette(outputs, Map.copyOf(land));
        }
    }
    private static final Map<BiomeSource, Palette> PALETTES = Collections.synchronizedMap(new WeakHashMap<>());

    static void clear() { PALETTES.clear(); }

    private InstanceStructureCompatibility() { }

    private static ResourceKey<Biome> biome(String namespace, String path) {
        return ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    private static String id(Holder<Structure> structure) {
        return structure.unwrapKey().map(key -> key.location().toString()).orElse("");
    }

    /** A projection onto the water surface is not permission to terraform the seabed. */
    public static boolean waterOnly(Structure structure) {
        return structure.biomes().size() > 0 && structure.biomes().stream().allMatch(b -> b.is(BiomeTags.IS_OCEAN)
                || b.is(BiomeTags.IS_DEEP_OCEAN) || b.is(BiomeTags.IS_RIVER));
    }

    private static Set<Holder<Biome>> additions(BiomeSource source, String id, Structure structure) {
        var td = TerrainDiffusionBiomeSources.find(source);
        if (td == null) return Set.of();
        ResourceKey<Biome> explicit = EXPLICIT.get(id);
        if (explicit != null) {
            // Resolve the habitat this source actually emits. Standard lush ruins already
            // match minecraft:lush_caves and keep their own native placement/exclusions.
            var key = td.independentBiomes() ? INDEPENDENT_CAVES.getOrDefault(explicit, explicit) : explicit;
            return source.possibleBiomes().stream().filter(b -> b.is(key)).findFirst()
                    .map(Set::of).orElse(Set.of());
        }
        if (id.isEmpty() || id.startsWith("minecraft:") || id.startsWith("terrain-diffusion-mc:")
                || structure.step() != GenerationStep.Decoration.SURFACE_STRUCTURES) return Set.of();
        Palette palette = PALETTES.computeIfAbsent(source, Palette::of);
        if (palette.land().isEmpty()) return Set.of();
        for (var biome : structure.biomes()) if (palette.outputs().contains(biome)) return Set.of();
        var matches = new HashSet<Holder<Biome>>();
        for (var biome : structure.biomes()) {
            var key = biome.unwrapKey().orElse(null);
            palette.land().forEach((target, vanilla) -> {
                if (vanilla.equals(key)) matches.add(target);
            });
        }
        return Set.copyOf(matches);
    }

    private static boolean applies(Holder<Structure> structure, BiomeSource source) {
        return !additions(source, id(structure), structure.value()).isEmpty();
    }

    /** Preserve a set when TD supplies a replacement biome for a member. */
    public static boolean retainsSet(StructureSet set, BiomeSource source) {
        return TerrainDiffusionBiomeSources.isTerrainDiffusion(source)
                && set.structures().stream().anyMatch(structure -> applies(structure.structure(), source));
    }

    /** Keep locate's placement map aligned with {@link #retainsSet}. */
    public static void addPlacements(BiomeSource source, List<Holder<StructureSet>> sets,
                                     Map<Structure, List<StructurePlacement>> placements) {
        if (!TerrainDiffusionBiomeSources.isTerrainDiffusion(source)) return;
        for (Holder<StructureSet> holder : sets) {
            for (var entry : holder.value().structures()) {
                if (!applies(entry.structure(), source)) continue;
                List<StructurePlacement> values = placements.computeIfAbsent(entry.structure().value(),
                        ignored -> new ArrayList<>());
                if (!values.contains(holder.value().placement())) values.add(holder.value().placement());
            }
        }
    }

    /** Preserve the original predicate, including any additional native eligibility. */
    public static Predicate<Holder<Biome>> validBiomes(BiomeSource source, String structureId,
                                                        Structure structure, Predicate<Holder<Biome>> original) {
        var extra = additions(source, structureId, structure);
        return extra.isEmpty() ? original : biome -> original.test(biome) || extra.contains(biome);
    }

    /** Keep fast locate's coarse candidate ranking on the same eligibility rule. */
    public static void addEligibleBiomes(BiomeSource source, String structureId,
                                         Structure structure, Set<Holder<Biome>> accepted) {
        accepted.addAll(additions(source, structureId, structure));
    }
}
