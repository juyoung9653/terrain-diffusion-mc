package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.*;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.*;
import net.minecraft.world.level.levelgen.structure.placement.*;

/** Dependency-free contract for TD-local structure biome replacements. */
public final class InstanceStructureCompatibilityTest {
    private static Holder<Biome> biome(String id, String... tags) { return new Holder<>(new Biome(id),
            ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id)),tags); }
    private static StructureSet set(Holder<Structure> structure, StructurePlacement placement) {
        return new StructureSet(List.of(new StructureSet.StructureSelectionEntry(structure)), placement);
    }
    private static void ok(boolean value, String message) { if (!value) throw new AssertionError(message); }

    private static void checkMapping(BiomeSource source, String id, List<Holder<Biome>> nativeBiomes,
                                     Set<Holder<Biome>> additions) {
        checkMapping(source,id,new Structure(nativeBiomes),additions);
    }

    private static void checkMapping(BiomeSource source, String id, Structure structure, Set<Holder<Biome>> additions) {
        var nativeBiomes=List.copyOf(structure.biomes());
        var target=new Holder<>(structure,ResourceKey.create("structure",ResourceLocation.parse(id)));
        var placement=new RandomSpreadStructurePlacement();
        var targetSet=set(target,placement);
        ok(InstanceStructureCompatibility.retainsSet(targetSet,source)==!additions.isEmpty(),id+" set retention");
        Map<Structure,List<StructurePlacement>> placements=new LinkedHashMap<>();
        var sets=List.of(new Holder<>(targetSet,null));
        InstanceStructureCompatibility.addPlacements(source,sets,placements);
        InstanceStructureCompatibility.addPlacements(source,sets,placements);
        ok(placements.equals(additions.isEmpty() ? Map.of() : Map.of(target.value(),List.of(placement))),
                id+" locate placement changes only once");

        Predicate<Holder<Biome>> original=nativeBiomes::contains;
        var adjusted=InstanceStructureCompatibility.validBiomes(source,id,target.value(),original);
        if (!source.td) ok(adjusted==original,id+" non-TD predicate unchanged");
        Set<Holder<Biome>> accepted=new LinkedHashSet<>(nativeBiomes);
        InstanceStructureCompatibility.addEligibleBiomes(source,id,target.value(),accepted);
        Set<Holder<Biome>> expected=new LinkedHashSet<>(nativeBiomes);
        expected.addAll(additions);
        ok(accepted.equals(expected),id+" fast locate expected "+expected+" got "+accepted);
        ok(expected.stream().allMatch(adjusted),id+" generation lost native or replacement biomes");
        for (var candidate : source.possibleBiomes())
            ok(adjusted.test(candidate)==expected.contains(candidate),id+" generation and locate disagree on "+candidate.value());
        ok(target.value().biomes().equals(nativeBiomes),id+" native biome list mutated");
    }

    private static void automaticMappings() {
        var desert=biome("minecraft:desert");
        var plains=biome("minecraft:plains");
        var dunes=biome("terrain-diffusion-mc:ecology/desert");
        var grass=biome("terrain-diffusion-mc:ecology/temperate_grassland");
        var steppe=biome("terrain-diffusion-mc:ecology/steppe");
        var ocean=biome("minecraft:ocean",BiomeTags.IS_OCEAN);
        var advertised=List.of(desert,plains,dunes,grass,steppe,ocean);
        var td=new TerrainDiffusionBiomeSource(advertised,Set.of(dunes,grass,steppe,ocean));
        checkMapping(td,"desert_ruins:big_desert_ruin",List.of(desert),Set.of(dunes));
        checkMapping(td,"giant_ruined_portals:giant_portal",List.of(plains,biome("minecraft:snowy_plains"),
                biome("minecraft:sunflower_plains"),biome("minecraft:forest"),biome("minecraft:sparse_jungle"),
                biome("minecraft:meadow"),biome("minecraft:birch_forest"),biome("minecraft:savanna")),Set.of(grass,steppe));
        String id="future_mod:ruins/tower";
        checkMapping(td,id,List.of(desert),Set.of(dunes));
        checkMapping(td,id,List.of(plains),Set.of(grass,steppe));
        checkMapping(td,id,List.of(plains,desert),Set.of(dunes,grass,steppe));
        checkMapping(td,id,List.of(desert,ocean),Set.of());
        checkMapping(td,id,List.of(biome("other:desert")),Set.of());
        checkMapping(td,id,List.of(),Set.of());
        checkMapping(td,id,new Structure(List.of(desert),GenerationStep.Decoration.UNDERGROUND_STRUCTURES),Set.of());
        checkMapping(td,"minecraft:village_desert",List.of(desert),Set.of());
        checkMapping(td,"terrain-diffusion-mc:basic_village_desert",List.of(desert),Set.of());
        checkMapping(new TerrainDiffusionBiomeSource(advertised,Set.of(desert,dunes)),id,List.of(desert),Set.of());
        checkMapping(new TerrainDiffusionBiomeSource(advertised,Set.of(grass)),id,List.of(desert),Set.of());
        checkMapping(new BiomeSource(false,advertised),id,List.of(desert),Set.of());

        var deep=biome("future_mod:deep",BiomeTags.IS_DEEP_OCEAN);
        var river=biome("future_mod:stream",BiomeTags.IS_RIVER);
        ok(InstanceStructureCompatibility.waterOnly(new Structure(List.of(ocean))),"ocean-only site");
        ok(InstanceStructureCompatibility.waterOnly(new Structure(List.of(deep,river))),"water-only modded biomes");
        ok(!InstanceStructureCompatibility.waterOnly(new Structure(List.of(ocean,plains))),"mixed land and water");
        ok(!InstanceStructureCompatibility.waterOnly(new Structure()),"missing biome information");
    }

    public static void main(String[] ignored) {
        Holder<Biome> jungle=biome("terralith:cave/underground_jungle");
        Holder<Biome> deep=biome("terralith:cave/deep_caves");
        Holder<Biome> fungal=biome("terralith:cave/fungal_caves");
        Holder<Biome> mangrove=biome("terrain-diffusion-mc:ecology/mangrove_swamp");
        Holder<Biome> vanilla=biome("minecraft:lush_caves");
        var biomes=List.of(jungle,deep,fungal,mangrove);
        BiomeSource td=new TerrainDiffusionBiomeSource(biomes,Set.copyOf(biomes));
        BiomeSource nonTd=new BiomeSource(false,biomes);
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
        for (var item : cases.entrySet()) {
            checkMapping(td,item.getKey(),List.of(vanilla),Set.of(item.getValue()));
            checkMapping(nonTd,item.getKey(),List.of(vanilla),Set.of());
        }
        var dripstone=biome("minecraft:dripstone_caves");
        var mushrooms=biome("terrain-diffusion-mc:cave/fungal");
        var coast=biome("minecraft:beach");
        var habitats=List.of(vanilla,dripstone,mushrooms,mangrove,coast);
        var independent=new TerrainDiffusionBiomeSource(habitats,Set.copyOf(habitats),true);
        for (var item : cases.entrySet()) {
            var match=item.getValue()==jungle ? vanilla : item.getValue()==deep ? dripstone :
                    item.getValue()==fungal ? mushrooms : mangrove;
            checkMapping(independent,item.getKey(),List.of(),Set.of(match));
        }
        checkMapping(independent,"minecraft:shipwreck_beached",List.of(coast),Set.of());
        checkMapping(independent,"minecraft:village_plains",List.of(biome("minecraft:plains")),Set.of());
        checkMapping(independent,"minecraft:mineshaft",
                new Structure(List.of(mushrooms),GenerationStep.Decoration.UNDERGROUND_STRUCTURES),Set.of());
        checkMapping(new TerrainDiffusionBiomeSource(habitats,Set.copyOf(habitats)),
                "bettermineshafts:mineshaft_mushroom",List.of(),Set.of());
        automaticMappings();
        System.out.println("InstanceStructureCompatibilityTest: PASS TD-only biome mappings and fast-locate eligibility");
    }
}
