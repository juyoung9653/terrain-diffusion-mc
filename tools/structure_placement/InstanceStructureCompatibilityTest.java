package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.placement.*;

/** Dependency-free contract for TD-local structure biome replacements. */
public final class InstanceStructureCompatibilityTest {
    private static Holder<Biome> biome(String id) { return new Holder<>(new Biome(id),
            ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id))); }
    private static Holder<Structure> structure(String id) { return new Holder<>(new Structure(),
            ResourceKey.create("structure", ResourceLocation.parse(id))); }
    private static StructureSet set(Holder<Structure> structure, StructurePlacement placement) {
        return new StructureSet(List.of(new StructureSet.StructureSelectionEntry(structure)), placement);
    }
    private static BiomeSource source(boolean td, Holder<Biome>... biomes) { return new BiomeSource(td, List.of(biomes)); }
    private static void ok(boolean value, String message) { if (!value) throw new AssertionError(message); }

    private static void mapping(BiomeSource active, String id, List<Holder<Biome>> nativeBiomes, Set<Holder<Biome>> expected) {
        var structure = new Structure(nativeBiomes);
        var key = id == null ? null : ResourceKey.<Structure>create("structure", ResourceLocation.parse(id));
        var site = set(new Holder<>(structure, key), new RandomSpreadStructurePlacement());
        var assignments = InstanceStructureCompatibility.assignments(active, List.of(new Holder<>(site, null)));
        ok(assignments.getOrDefault(structure, Set.of()).equals(expected), id + " TD habitat");
        ok(InstanceStructureCompatibility.retainsSet(site, active) == !expected.isEmpty(), id + " set retention");
    }

    private static void installedSites() {
        String td = "terrain-diffusion-mc:ecology/";
        var steppe = biome(td+"steppe");
        var wooded = biome(td+"dry_woodland");
        var rain = biome(td+"temperate_rainforest");
        var grass = biome(td+"dry_grassland");
        var swamp = biome(td+"freshwater_swamp");
        var forest = biome(td+"temperate_forest");
        var ocean = biome("minecraft:ocean");
        var cold = biome("minecraft:cold_ocean");
        var frozen = biome("minecraft:frozen_ocean");
        var ice = biome(td+"glacial_highlands");
        var river = biome(td+"riparian_forest");
        var reed = biome(td+"reed_marsh");
        var desert = biome(td+"desert");
        var spring = biome(td+"temperate_woodland");
        var autumn = biome(td+"boreal_forest");
        var winter = biome(td+"snowy_boreal_forest");
        var active = source(true,steppe,wooded,rain,grass,swamp,forest,ocean,cold,frozen,ice,river,reed,
                desert,spring,autumn,winter,biome("minecraft:warm_ocean"));
        var badlands = List.of(biome("minecraft:badlands"));
        mapping(active,"test:badlands",badlands,Set.of());
        mapping(active,null,List.of(biome("minecraft:desert")),Set.of());
        mapping(active,"morevillagers:village_badlands",badlands,Set.of());
        mapping(active,"towns_and_towers:village_badlands",List.of(),Set.of());
        mapping(active,"towns_and_towers:village_wooded_badlands",List.of(biome("minecraft:wooded_badlands")),Set.of());
        mapping(active,"villages_unbound:village_nether",List.of(biome("minecraft:nether_wastes")),Set.of());
        String exclusive = "towns_and_towers:exclusives/";
        for (String prefix : List.of(exclusive+"village_", exclusive+"pillager_outpost_")) {
            mapping(active,prefix+"iberian",List.of(),Set.of());
            mapping(active,prefix+"nilotic",List.of(),Set.of());
            mapping(active,prefix+"rustic",List.of(),Set.of());
            mapping(active,prefix+"rustic",List.of(wooded),Set.of());
            mapping(active,prefix+"classic",List.of(),Set.of());
        }
        mapping(active,exclusive+"village_piglin",List.of(),Set.of());
        mapping(active,exclusive+"pillager_outpost_piglin",List.of(),Set.of());
        mapping(active,exclusive+"village_wandering_trader_camp",List.of(biome("terralith:desert_oasis")),Set.of(desert));
        mapping(active,"farmers_structures:sushis",List.of(biome("minecraft:river")),Set.of(river,reed));
        var originalSea = biome("minecraft:deep_ocean");
        mapping(active,"zens_better_mineshafts:mineshaft_mesa",badlands,Set.of());
        mapping(active,"zens_better_ocean_monuments:monument",List.of(originalSea),Set.of(ocean,cold));
        mapping(active,"zens_better_ruined_portals:ruined_portal_frozen",List.of(biome("minecraft:grove")),Set.of(winter,ice));
        mapping(active,"zens_better_end_cities:end_city",List.of(biome("minecraft:end_highlands")),Set.of());
        mapping(active,"zens_better_nether_fossils:nether_fossil",List.of(biome("minecraft:soul_sand_valley")),Set.of());
        for (String id : List.of("hopo:underwater/underwater_city","cataclysm:sunken_city",
                "towns_and_towers:pillager_outpost_ocean","towns_and_towers:village_ocean")) {
            mapping(active,id,List.of(originalSea),Set.of(ocean,cold));
            mapping(active,id,List.of(originalSea,frozen),Set.of());
            mapping(source(true,frozen),id,List.of(originalSea),Set.of());
            mapping(source(true,cold),id,List.of(originalSea),Set.of(cold));
        }
        mapping(active,"terralith:spire",List.of(biome("minecraft:frozen_river")),Set.of());
        for (String season : List.of("spring", "summer", "autumn", "winter"))
            mapping(active,"terralith:mage_tower_"+season,List.of(biome("terralith:skylands_"+season)),Set.of());
        mapping(active,"minecraft:village_plains",List.of(biome("minecraft:plains")),Set.of(spring,river));
        mapping(active,"minecraft:village_plains",List.of(),Set.of());
        mapping(active,"test:forest",List.of(biome("minecraft:forest")),Set.of(forest,spring,river,rain));
        mapping(active,"test:flower",List.of(biome("minecraft:flower_forest")),Set.of());
        mapping(source(false,forest),"test:forest",List.of(biome("minecraft:forest")),Set.of());
        active.natural = false;
        mapping(active,"test:forest",List.of(biome("minecraft:forest")),Set.of());
    }

    private static void expandedSites() {
        Holder<Biome> temperateForest = biome("terrain-diffusion-mc:ecology/temperate_forest");
        Holder<Biome> riparianForest = biome("terrain-diffusion-mc:ecology/riparian_forest");
        Holder<Biome> temperateRainforest = biome("terrain-diffusion-mc:ecology/temperate_rainforest");
        Holder<Biome> freshwaterSwamp = biome("terrain-diffusion-mc:ecology/freshwater_swamp");
        Holder<Biome> reedMarsh = biome("terrain-diffusion-mc:ecology/reed_marsh");
        Holder<Biome> desert = biome("terrain-diffusion-mc:ecology/desert");
        BiomeSource active = source(true, temperateForest, riparianForest, temperateRainforest,
                freshwaterSwamp, reedMarsh, desert);
        Holder<Biome> swamp = biome("minecraft:swamp");
        Set<Holder<Biome>> swampSites = Set.of(freshwaterSwamp, reedMarsh);

        mapping(active, "minecraft:mansion",
                List.of(biome("minecraft:dark_forest"), temperateForest),
                Set.of(temperateForest, temperateRainforest));
        mapping(active, "mmv:village_swamp", List.of(swamp), swampSites);
        mapping(active, "minecraft:swamp_hut", List.of(freshwaterSwamp, swamp), swampSites);
        mapping(active, "minecraft:desert_pyramid", List.of(desert, biome("minecraft:desert")), Set.of());
        mapping(active, "example:custom_forest", List.of(temperateForest), Set.of());
    }

    private static void nativeOnlySites() {
        var mushroom = biome("minecraft:mushroom_fields");
        var fungalCaves = biome("terralith:cave/fungal_caves");
        var rainforest = biome("terrain-diffusion-mc:ecology/temperate_rainforest");
        var tundra = biome("terrain-diffusion-mc:ecology/alpine_tundra");
        var active = source(true,
                biome("terrain-diffusion-mc:ecology/temperate_forest"),
                rainforest,
                biome("terrain-diffusion-mc:ecology/riparian_forest"),
                tundra,
                biome("terrain-diffusion-mc:ecology/snowy_tundra"),
                biome("terrain-diffusion-mc:ecology/snowy_boreal_woodland"),
                biome("terrain-diffusion-mc:ecology/temperate_grassland"),
                biome("terrain-diffusion-mc:ecology/dry_grassland"),
                biome("terrain-diffusion-mc:ecology/steppe"),
                mushroom,
                fungalCaves);

        for (String id : List.of(
                "towns_and_towers:village_mushroom_fields",
                "towns_and_towers:pillager_outpost_mushroom_fields",
                "villages_unbound:village_mushroom_fields",
                "bettermineshafts:mineshaft_mushroom",
                "mmr:mushroom_mineshaft")) {
            mapping(active, id, List.of(mushroom), Set.of());
            var valid = InstanceStructureCompatibility.validBiomes(active, id, List.of(mushroom)::contains);
            if (!valid.test(mushroom) || valid.test(rainforest) || valid.test(fungalCaves)) {
                throw new AssertionError(id + " must accept mushroom fields and reject rainforest and fungal caves");
            }
        }

        var validMineshaftBiomes = InstanceStructureCompatibility.validBiomes(
                active, "mmr:mushroom_mineshaft", List.of(mushroom, fungalCaves)::contains);
        if (!validMineshaftBiomes.test(fungalCaves)) {
            throw new AssertionError("mmr:mushroom_mineshaft must accept fungal caves when native");
        }

        mapping(active, "towns_and_towers:village_snowy_slopes",
                List.of(biome("minecraft:snowy_slopes")), Set.of(tundra));
        var mountainBiomes = List.of(tundra, biome("minecraft:meadow"), biome("minecraft:savanna_plateau"));
        for (String id : List.of(
                "minecraft:ruined_portal_mountain",
                "zens_better_ruined_portals:ruined_portal_mountain",
                "zens_better_ruined_portals:ruined_portal_buried_mountain")) {
            mapping(active, id, mountainBiomes, Set.of());
        }
        mapping(active, "minecraft:abandoned_camp_cherry_grove", List.of(biome("minecraft:cherry_grove")), Set.of());
    }

    public static void main(String[] ignored) {
        installedSites();
        nativeOnlySites();
        expandedSites();
        Holder<Biome> jungle=biome("terralith:cave/underground_jungle");
        Holder<Biome> deep=biome("terralith:cave/deep_caves");
        Holder<Biome> mangrove=biome("terrain-diffusion-mc:ecology/mangrove_swamp");
        Holder<Biome> vanilla=biome("minecraft:lush_caves");
        BiomeSource td=source(true,jungle,deep,mangrove);
        BiomeSource nonTd=source(false,jungle,deep,mangrove);
        for (String id : List.of("mmr:deep_dark_mineshaft_underground", "minecraft:ancient_city",
                "zens_better_ancient_cities:ancient_city"))
            mapping(td, id, List.of(biome("minecraft:deep_dark")), Set.of());
        Map<String, Holder<Biome>> cases=Map.of(
                "hopo:portal/overworld/portal_lush", jungle,
                "hopo:portal/overworld/portal_dripstone", deep,
                "cataclysm:amethyst_nest", jungle,
                "structory:swamp_ruin", mangrove,
                "terralith:underground/oak_cabin", jungle,
                "terralith:underground_cabin", jungle,
                "bettermineshafts:mineshaft_lush", jungle,
                "bettermineshafts:mineshaft_dripstone", deep);
        RandomSpreadStructurePlacement random=new RandomSpreadStructurePlacement();
        for (var item : cases.entrySet()) {
            Holder<Structure> target=structure(item.getKey());
            StructureSet targetSet=set(target, random);
            ok(InstanceStructureCompatibility.retainsSet(targetSet,td), item.getKey()+" retains TD set");
            Map<Structure,List<StructurePlacement>> placements=new LinkedHashMap<>();
            InstanceStructureCompatibility.addPlacements(td,List.of(new Holder<>(targetSet,null)),placements, Map.of());
            ok(placements.get(target.value()).equals(List.of(random)), item.getKey()+" retains exact placement");
            Predicate<Holder<Biome>> original=b -> b==vanilla;
            Predicate<Holder<Biome>> adjusted=InstanceStructureCompatibility.validBiomes(td,item.getKey(),original);
            ok(adjusted.test(vanilla) && adjusted.test(item.getValue()), item.getKey()+" retains original and mapped biome");
            ok(InstanceStructureCompatibility.validBiomes(nonTd,item.getKey(),original)==original,
                    item.getKey()+" has no non-TD change");
        }
        Set<Holder<Biome>> accepted=new LinkedHashSet<>();
        InstanceStructureCompatibility.addEligibleBiomes(td, "structory:swamp_ruin", accepted);
        ok(accepted.equals(Set.of(mangrove)), "fast locate receives mapped mangrove biome");
        InstanceStructureCompatibility.addEligibleBiomes(nonTd, "structory:swamp_ruin", accepted);
        ok(accepted.equals(Set.of(mangrove)), "fast locate has no non-TD additions");
        InstanceStructureCompatibility.addEligibleBiomes(td, "example:other", accepted);
        ok(accepted.equals(Set.of(mangrove)), "unknown structures are not broadened");
        var desert = biome("terrain-diffusion-mc:ecology/desert");
        var forest = biome("terrain-diffusion-mc:ecology/tropical_forest");
        var nativeDesert = biome("minecraft:desert");
        var nativeJungle = biome("minecraft:jungle");
        var nativeBadlands = biome("minecraft:badlands");
        var active = source(true, desert, forest, nativeDesert, nativeJungle);
        active.outputs = Set.of(desert, forest); // advertised vanilla land never emitted
        mapping(active, "minecraft:abandoned_camp_bamboo_jungle", List.of(biome("minecraft:bamboo_jungle")), Set.of());
        var ruin = new Structure(List.of(nativeDesert));
        var temple = new Structure(List.of(nativeJungle));
        var covered = new Structure(List.of(forest, nativeDesert));
        var badlands = new Structure(List.of(nativeBadlands));
        var disabled = new Structure();
        List<Holder<StructureSet>> sets = new ArrayList<>();
        int ordinal = 0;
        for (var structure : List.of(ruin, temple, covered, badlands, disabled)) {
            var key = ResourceKey.<Structure>create("structure",ResourceLocation.parse("test:site_"+ordinal++));
            sets.add(new Holder<>(set(new Holder<>(structure, key), random),null));
        }
        var assigned = InstanceStructureCompatibility.assignments(active,sets);
        ok(assigned.equals(Map.of(ruin, Set.of(desert), temple, Set.of(forest), covered, Set.of(forest,desert))), "strict TD habitat assignments");
        ok(InstanceStructureCompatibility.retainsSet(sets.getFirst().value(),active), "retains mapped set");
        ok(!InstanceStructureCompatibility.retainsSet(sets.getLast().value(),active), "disabled set stays absent");
        var permits = InstanceStructureCompatibility.validBiomes(active, "test:site_0", ruin.biomes()::contains, assigned.get(ruin));
        ok(permits.test(desert) && !permits.test(forest) && !permits.test(nativeDesert), "replace only with TD desert");
        var placements = new HashMap<Structure,List<StructurePlacement>>();
        InstanceStructureCompatibility.addPlacements(active,sets,placements,assigned);
        ok(placements.keySet().equals(assigned.keySet()), "native locate matches assignments");
        ok(InstanceStructureCompatibility.assignments(source(false, desert, forest),sets).isEmpty(), "non TD world");
        active.natural = false;
        ok(InstanceStructureCompatibility.assignments(active,sets).isEmpty(), "classic TD world");
        System.out.println("InstanceStructureCompatibilityTest: PASS TD-only biome mappings and fast-locate eligibility");
    }
}
