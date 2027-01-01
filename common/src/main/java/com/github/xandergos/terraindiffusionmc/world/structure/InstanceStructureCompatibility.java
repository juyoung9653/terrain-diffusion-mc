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
 * Translate native habitat lists only for TD worlds. Registry tags and placement stay intact.
 */
public final class InstanceStructureCompatibility {
    private static final ResourceKey<Biome> UNDERGROUND_JUNGLE = biome("terralith", "cave/underground_jungle");
    private static final ResourceKey<Biome> DEEP_CAVES = biome("terralith", "cave/deep_caves");
    private static final ResourceKey<Biome> MANGROVE_SWAMP = biome("terrain-diffusion-mc", "ecology/mangrove_swamp");

    private static final Map<String, ResourceKey<Biome>> BIOMES = Map.ofEntries(
            Map.entry("hopo:portal/overworld/portal_lush", UNDERGROUND_JUNGLE),
            Map.entry("hopo:portal/overworld/portal_dripstone", DEEP_CAVES),
            Map.entry("cataclysm:amethyst_nest", UNDERGROUND_JUNGLE),
            Map.entry("structory:swamp_ruin", MANGROVE_SWAMP),
            Map.entry("terralith:underground/oak_cabin", UNDERGROUND_JUNGLE),
            Map.entry("terralith:underground_cabin", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_lush", UNDERGROUND_JUNGLE),
            Map.entry("bettermineshafts:mineshaft_dripstone", DEEP_CAVES));

    private InstanceStructureCompatibility() { }

    // One step from a native tag member to its compatible habitats. Never expand
    // a translated biome again: a river forest must not turn every forest into a swamp.
    private static final Map<ResourceKey<Biome>, Set<ResourceKey<Biome>>> HABITATS = habitats();

    private static Map<ResourceKey<Biome>, Set<ResourceKey<Biome>>> habitats() {
        Map<ResourceKey<Biome>, Set<ResourceKey<Biome>>> result = new HashMap<>();
        match(result, "desert", "desert");
        match(result, "temperate_grassland", "plains", "sunflower_plains", "meadow");
        match(result, "cold_grassland", "plains", "meadow", "windswept_hills", "windswept_gravelly_hills");
        match(result, "temperate_woodland", "plains", "sunflower_plains", "meadow",
                "forest", "birch_forest", "old_growth_birch_forest");
        match(result, "temperate_forest", "forest", "dark_forest", "birch_forest", "old_growth_birch_forest");
        match(result, "temperate_rainforest", "forest", "dark_forest", "old_growth_birch_forest");
        match(result, "riparian_forest", "forest", "birch_forest");
        match(result, "boreal_forest", "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga", "windswept_forest");
        match(result, "boreal_woodland", "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga", "windswept_forest");
        match(result, "montane_forest", "windswept_forest", "taiga", "old_growth_spruce_taiga", "windswept_hills");
        match(result, "dry_grassland", "savanna", "savanna_plateau", "windswept_savanna");
        match(result, "dry_woodland", "savanna", "savanna_plateau", "windswept_savanna");
        match(result, "tropical_forest", "jungle", "sparse_jungle");
        match(result, "tropical_woodland", "jungle", "sparse_jungle");
        match(result, "snowy_boreal_forest", "snowy_taiga", "grove");
        match(result, "snowy_boreal_woodland", "snowy_taiga", "grove", "snowy_plains");
        match(result, "snowy_tundra", "snowy_plains", "ice_spikes");
        match(result, "alpine_tundra", "snowy_slopes", "jagged_peaks", "frozen_peaks", "stony_peaks");
        match(result, "glacial_highlands", "frozen_peaks", "ice_spikes", "jagged_peaks");
        match(result, "freshwater_swamp", "swamp");
        match(result, "reed_marsh", "swamp");
        match(result, "mangrove_swamp", "mangrove_swamp");
        result.put(biome("terralith", "glacial_chasm"), Set.of(ecology("glacial_highlands")));
        return Map.copyOf(result);
    }

    private static void match(Map<ResourceKey<Biome>, Set<ResourceKey<Biome>>> result, String destination, String... origins) {
        var target = ecology(destination);
        for (String origin : origins)
            result.computeIfAbsent(biome("minecraft", origin), ignored -> new HashSet<>()).add(target);
    }

    private static ResourceKey<Biome> ecology(String path) {
        return biome("terrain-diffusion-mc", "ecology/" + path);
    }

    private static Set<ResourceKey<Biome>> land(String... paths) {
        Set<ResourceKey<Biome>> targets = new HashSet<>();
        for (String path : paths) targets.add(ecology(path));
        return Set.copyOf(targets);
    }

    // These designs have a narrower climate or a separate water check.
    private static Set<ResourceKey<Biome>> installedHabitats(String id) {
        return switch (id) {
            case "towns_and_towers:exclusives/village_mediterranean",
                 "towns_and_towers:exclusives/pillager_outpost_mediterranean" -> land("dry_woodland", "dry_grassland");
            case "terralith:valley_lodge" -> land("boreal_woodland", "montane_forest", "boreal_forest");
            case "towns_and_towers:exclusives/village_swedish",
                 "towns_and_towers:exclusives/pillager_outpost_swedish" -> land("boreal_forest", "boreal_woodland");
            case "towns_and_towers:exclusives/village_tudor",
                 "towns_and_towers:exclusives/pillager_outpost_tudor" -> land("cold_grassland");
            case "towns_and_towers:exclusives/village_wandering_trader_camp",
                 "towns_and_towers:exclusives/pillager_outpost_oriental" -> Set.of(ecology("desert"));
            case "minecraft:village_plains", "terrain-diffusion-mc:basic_village_plains", "zens_better_villages:village_plains" ->
                    land("temperate_grassland", "cold_grassland", "temperate_woodland", "riparian_forest");
            case "minecraft:village_snowy", "terrain-diffusion-mc:basic_village_snowy", "zens_better_villages:village_snowy" ->
                    land("snowy_tundra", "snowy_boreal_forest", "snowy_boreal_woodland");
            case "minecraft:village_savanna", "terrain-diffusion-mc:basic_village_savanna", "zens_better_villages:village_savanna" ->
                    land("dry_grassland", "dry_woodland", "tropical_woodland");
            case "farmers_structures:sushis" -> Set.of(ecology("riparian_forest"), ecology("reed_marsh"));
            case "hopo:underwater/underwater_city", "cataclysm:sunken_city", "towns_and_towers:village_ocean",
                 "towns_and_towers:pillager_outpost_ocean" -> Set.of(biome("minecraft", "ocean"), biome("minecraft", "cold_ocean"));
            default -> Set.of();
        };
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
        var nativeBiomes = entry.value().biomes();
        String id = id(entry);
        if (nativeBiomes.size() == 0 || id.isEmpty() || BIOMES.containsKey(id)) return Set.of();
        // Mountain tags also include meadows and plateaus. Their lowland equivalents
        // lose the terrain requirement, so keep the pack's explicit mountain sites.
        switch (id) {
            case "keeb_struc_lush:keeb_struc_lush", "minecraft:ruined_portal_mountain",
                 "zens_better_ruined_portals:ruined_portal_mountain",
                 "zens_better_ruined_portals:ruined_portal_buried_mountain" -> { return Set.of(); }
        }
        Set<Holder<Biome>> targets = new HashSet<>();
        for (var output : outputs) if (nativeBiomes.contains(output)) targets.add(output);
        boolean reachable = !targets.isEmpty();
        int originalCount = targets.size();

        // Preserve the native water checks and the separate depth-checked monument designs.
        var installed = installedHabitats(id);
        Set<ResourceKey<Biome>> additions = new HashSet<>();
        if (StructureSiteCompatibility.appliesTo(id)) {
            additions.add(biome("minecraft", "ocean"));
            additions.add(biome("minecraft", "cold_ocean"));
        } else if (id.equals("zens_better_ruined_portals:ruined_portal_frozen")) {
            additions.addAll(land("snowy_tundra", "snowy_boreal_forest", "snowy_boreal_woodland",
                    "glacial_highlands", "alpine_tundra"));
        } else if (!installed.isEmpty()) {
            // Do not switch an already reachable native site to a different water policy.
            if (reachable && StructureSiteCompatibility.needsWaterCheck(id)) return Set.of();
            additions.addAll(installed);
        } else {
            for (var origin : nativeBiomes) {
                var key = origin.unwrapKey().orElse(null);
                if (key == null) continue;
                additions.addAll(HABITATS.getOrDefault(key, Set.of()));
                if (!reachable && key.equals(biome("minecraft", "lush_caves"))) additions.add(UNDERGROUND_JUNGLE);
                if (!reachable && key.equals(biome("minecraft", "dripstone_caves"))) additions.add(DEEP_CAVES);
            }
        }
        for (var output : outputs) if (output.unwrapKey().filter(additions::contains).isPresent()) targets.add(output);
        // An assignment replaces the predicate in preflight, generation and locate.
        // Leave the original in charge when there is no new reachable destination.
        return targets.size() == originalCount ? Set.of() : Set.copyOf(targets);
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
