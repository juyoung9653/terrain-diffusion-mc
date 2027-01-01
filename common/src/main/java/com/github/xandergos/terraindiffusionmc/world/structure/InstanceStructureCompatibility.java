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

    // General habitat conversions never broaden all badlands, mushroom or deep-sea tags.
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
        var target = ecology(destination);
        for (String origin : origins) result.put(biome("minecraft", origin), target);
    }

    private static ResourceKey<Biome> ecology(String path) {
        return biome("terrain-diffusion-mc", "ecology/" + path);
    }

    /** Only these seven installed tags consist entirely of absent optional biome providers. */
    private static Set<ResourceKey<Biome>> installedHabitats(String id, boolean empty) {
        var optional = switch (id) {
            case "towns_and_towers:exclusives/village_iberian",
                 "towns_and_towers:exclusives/pillager_outpost_iberian" -> ecology("dry_grassland");
            case "towns_and_towers:exclusives/village_nilotic",
                 "towns_and_towers:exclusives/pillager_outpost_nilotic" -> ecology("freshwater_swamp");
            case "towns_and_towers:exclusives/village_rustic",
                 "towns_and_towers:exclusives/pillager_outpost_rustic" -> ecology("temperate_forest");
            case "towns_and_towers:exclusives/village_piglin" -> ecology("dry_woodland");
            default -> null;
        };
        if (optional != null) return Set.of(optional);
        if (empty) return Set.of();
        return switch (id) {
            case "betterarcheology:archeologist_camp_redsand", "betterarcheology:mesa_ruins",
                 "bettermineshafts:mineshaft_mesa", "bettermineshafts:mineshaft_red_desert",
                 "illagerinvasion:firecaller_hut", "minecraft:mineshaft_mesa", "zens_better_mineshafts:mineshaft_mesa",
                 "mmr:mesa_mineshaft", "mmr:mesa_mineshaft_underground", "morevillagers:village_badlands",
                 "mtr:badlands_temple", "terralith:rubble_mesa", "towns_and_towers:village_badlands",
                 "towns_and_towers:pillager_outpost_badlands" -> Set.of(ecology("steppe"));
            case "minecraft:abandoned_camp_wooded_badlands", "towns_and_towers:village_wooded_badlands",
                 "towns_and_towers:pillager_outpost_wooded_badlands", "towns_and_towers:exclusives/village_mediterranean",
                 "towns_and_towers:exclusives/pillager_outpost_mediterranean" -> Set.of(ecology("dry_woodland"));
            case "towns_and_towers:village_mushroom_fields", "towns_and_towers:pillager_outpost_mushroom_fields",
                 "villages_unbound:village_mushroom_fields", "terralith:mage_complex" -> Set.of(ecology("temperate_rainforest"));
            case "mmr:deep_dark_mineshaft_underground", "zens_better_ancient_cities:ancient_city",
                 "minecraft:ancient_city" -> Set.of(DEEP_CAVES);
            case "minecraft:abandoned_camp_dappled_forest", "terralith:mage_tower",
                 "terralith:mage_tower_spring" -> Set.of(ecology("temperate_woodland"));
            case "minecraft:abandoned_camp_pale_garden", "terralith:mage_tower_summer" -> Set.of(ecology("temperate_forest"));
            case "terralith:mage_tower_autumn" -> Set.of(ecology("boreal_forest"));
            case "terralith:mage_tower_winter", "terralith:igloo" -> Set.of(ecology("snowy_boreal_forest"));
            case "terralith:valley_lodge" -> Set.of(ecology("boreal_woodland"));
            case "towns_and_towers:exclusives/village_classic",
                 "towns_and_towers:exclusives/pillager_outpost_classic" -> Set.of(ecology("temperate_grassland"));
            case "towns_and_towers:exclusives/village_swedish",
                 "towns_and_towers:exclusives/pillager_outpost_swedish" -> Set.of(ecology("boreal_forest"));
            case "towns_and_towers:exclusives/village_tudor",
                 "towns_and_towers:exclusives/pillager_outpost_tudor" -> Set.of(ecology("cold_grassland"));
            case "towns_and_towers:exclusives/village_wandering_trader_camp",
                 "towns_and_towers:exclusives/pillager_outpost_oriental" -> Set.of(ecology("desert"));
            case "farmers_structures:sushis" -> Set.of(ecology("riparian_forest"), ecology("reed_marsh"));
            case "hopo:underwater/underwater_city", "cataclysm:sunken_city", "towns_and_towers:village_ocean",
                 "towns_and_towers:pillager_outpost_ocean" -> Set.of(biome("minecraft", "ocean"), biome("minecraft", "cold_ocean"));
            case "terralith:spire" -> Set.of(biome("minecraft", "frozen_ocean"), ecology("glacial_highlands"));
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
        // A pack with any reachable habitat already owns the distribution.
        var nativeBiomes = entry.value().biomes();
        String id = id(entry);
        if (id.isEmpty() || BIOMES.containsKey(id) || nativeBiomes.size()==0 && id.startsWith("zens_better_")) return Set.of();
        Set<Holder<Biome>> targets = new HashSet<>();
        // The native tags can intersect only a beach or one rare warm ocean. Preserve those
        // matches and include TD's equivalent habitats when an independent site check exists.
        if (id.equals("zens_better_ocean_monuments:monument") || id.equals("zens_better_ruined_portals:ruined_portal_frozen")) {
            for (var output : outputs) {
                if (nativeBiomes.contains(output) || (id.endsWith(":monument")
                        ? output.is(biome("minecraft","ocean")) || output.is(biome("minecraft","cold_ocean"))
                        : output.is(ecology("snowy_tundra")) || output.is(ecology("snowy_boreal_forest"))
                          || output.is(ecology("snowy_boreal_woodland")) || output.is(ecology("glacial_highlands"))
                          || output.is(ecology("alpine_tundra")))) targets.add(output);
            }
            return Set.copyOf(targets);
        }
        if (outputs.stream().anyMatch(nativeBiomes::contains)) return Set.of();
        var installed = installedHabitats(id, nativeBiomes.size() == 0);
        if (!installed.isEmpty()) {
            for (var output : outputs) if (output.unwrapKey().filter(installed::contains).isPresent()) targets.add(output);
            return Set.copyOf(targets);
        }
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
