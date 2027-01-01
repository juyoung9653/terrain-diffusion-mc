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
        mapping(active,"morevillagers:village_badlands",badlands,Set.of(steppe));
        mapping(active,"towns_and_towers:village_badlands",List.of(),Set.of());
        mapping(active,"towns_and_towers:village_wooded_badlands",List.of(biome("minecraft:wooded_badlands")),Set.of(wooded));
        mapping(active,"villages_unbound:village_mushroom_fields",List.of(biome("minecraft:mushroom_fields")),Set.of(rain));
        mapping(active,"villages_unbound:village_nether",List.of(biome("minecraft:nether_wastes")),Set.of());
        String exclusive = "towns_and_towers:exclusives/";
        for (String prefix : List.of(exclusive+"village_", exclusive+"pillager_outpost_")) {
            mapping(active,prefix+"iberian",List.of(),Set.of(grass));
            mapping(active,prefix+"nilotic",List.of(),Set.of(swamp));
            mapping(active,prefix+"rustic",List.of(),Set.of(forest));
            mapping(active,prefix+"rustic",List.of(wooded),Set.of());
            mapping(active,prefix+"classic",List.of(),Set.of());
        }
        mapping(active,exclusive+"village_piglin",List.of(),Set.of(wooded));
        mapping(active,exclusive+"pillager_outpost_piglin",List.of(),Set.of());
        mapping(active,exclusive+"village_wandering_trader_camp",List.of(biome("terralith:desert_oasis")),Set.of(desert));
        mapping(active,"farmers_structures:sushis",List.of(biome("minecraft:river")),Set.of(river,reed));
        var originalSea = biome("minecraft:deep_ocean");
        mapping(active,"zens_better_mineshafts:mineshaft_mesa",badlands,Set.of(steppe));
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
        mapping(active,"terralith:spire",List.of(biome("minecraft:frozen_river")),Set.of(frozen,ice));
        Map.of("spring",spring,"summer",forest,"autumn",autumn,"winter",winter).forEach((season, target) ->
                mapping(active,"terralith:mage_tower_"+season,List.of(biome("terralith:skylands_"+season)),Set.of(target)));
        mapping(source(false,steppe),"morevillagers:village_badlands",badlands,Set.of());
        active.natural = false;
        mapping(active,exclusive+"village_piglin",List.of(),Set.of());
    }

    public static void main(String[] ignored) {
        installedSites();
        Holder<Biome> jungle=biome("terralith:cave/underground_jungle");
        Holder<Biome> deep=biome("terralith:cave/deep_caves");
        Holder<Biome> fungal=biome("terralith:cave/fungal_caves");
        Holder<Biome> mangrove=biome("terrain-diffusion-mc:ecology/mangrove_swamp");
        Holder<Biome> vanilla=biome("minecraft:lush_caves");
        BiomeSource td=source(true,jungle,deep,fungal,mangrove);
        BiomeSource nonTd=source(false,jungle,deep,fungal,mangrove);
        Map<String, Holder<Biome>> cases=Map.of(
                "hopo:portal/overworld/portal_lush", jungle,
                "hopo:portal/overworld/portal_dripstone", deep,
                "cataclysm:amethyst_nest", jungle,
                "structory:swamp_ruin", mangrove,
                "terralith:underground/oak_cabin", jungle,
                "terralith:underground_cabin", jungle,
                "bettermineshafts:mineshaft_lush", jungle,
                "bettermineshafts:mineshaft_dripstone", deep,
                "bettermineshafts:mineshaft_mushroom", fungal);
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
        ok(assigned.equals(Map.of(ruin, Set.of(desert), temple, Set.of(forest))), "strict TD habitat assignments");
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
