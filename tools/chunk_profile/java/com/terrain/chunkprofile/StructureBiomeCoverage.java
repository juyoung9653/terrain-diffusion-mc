package com.terrain.chunkprofile;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Server-thread eligibility snapshot, not evidence of structure starts or biome frequency. */
final class StructureBiomeCoverage {
    static final String FILE_NAME = "structure-biome-coverage.json";
    private static final String TD_WORLD = "com.github.xandergos.terraindiffusionmc.world.";

    private StructureBiomeCoverage() { }

    private record Coverage(List<String> originalOverlap, List<String> effectiveOverlap,
                            Set<String> possibleStructureSets, Set<String> registeredSets,
                            Set<String> dimensions, int nativeBiomes) { }

    private static Method adapter(String name) throws ReflectiveOperationException {
        return Class.forName(TD_WORLD + "structure." + name)
                .getMethod("validBiomes", BiomeSource.class, String.class, Predicate.class);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> snapshot(ServerLevel level) {
        var chunks = level.getChunkSource();
        BiomeSource active = chunks.getGenerator().getBiomeSource();
        try {
            Object root = Class.forName(TD_WORLD + "TerrainDiffusionBiomeSources")
                    .getMethod("find", BiomeSource.class).invoke(null, active);
            if (root == null) return Map.of("schema", 1, "status", "not_td", "seed", level.getSeed());
            // Pass the active wrapper so injected and replaced outputs follow TD's locate rules.
            var outputs = (Set<Holder<Biome>>) root.getClass().getMethod("locatePalette", BiomeSource.class)
                    .invoke(root, active);
            var palette = new TreeMap<String, Holder<Biome>>();
            for (var biome : outputs) palette.put(biome.unwrapKey().orElseThrow().location().toString(), biome);

            var memberships = new IdentityHashMap<Structure, Set<String>>();
            int index = 0;
            for (var set : chunks.getGeneratorState().possibleStructureSets()) {
                String setId = set.unwrapKey().map(key -> key.location().toString()).orElse("#inline:" + index++);
                for (var entry : set.value().structures()) {
                    memberships.computeIfAbsent(entry.structure().value(), ignored -> new TreeSet<>()).add(setId);
                }
            }

            var registered = new IdentityHashMap<Structure, Set<String>>();
            level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).entrySet().forEach(set -> {
                for (var entry : set.getValue().structures())
                    registered.computeIfAbsent(entry.structure().value(), ignored -> new TreeSet<>())
                            .add(set.getKey().location().toString());
            });
            var dimensions = new IdentityHashMap<Structure, Set<String>>();
            for (var world : level.getServer().getAllLevels())
                for (var set : world.getChunkSource().getGeneratorState().possibleStructureSets())
                    for (var entry : set.value().structures())
                        dimensions.computeIfAbsent(entry.structure().value(), ignored -> new TreeSet<>())
                                .add(world.dimension().location().toString());

            Method lush = adapter("LushCaveRuinsCompatibility");
            Method instance = adapter("InstanceStructureCompatibility");
            Method destinations = null;
            try {
                destinations = Class.forName(TD_WORLD + "structure.ScaledStructureState")
                        .getMethod("destinations", Object.class, Structure.class);
            } catch (NoSuchMethodException baseline) {
                // The pre-remapping build has only the three-argument adapter.
            }
            if (destinations != null)
                instance = Class.forName(TD_WORLD + "structure.InstanceStructureCompatibility")
                        .getMethod("validBiomes", BiomeSource.class, String.class, Predicate.class, Set.class);
            var structures = new TreeMap<String, Coverage>();
            // Iterate the entire registry, including structures filtered out of every placement set.
            for (var entry : level.registryAccess().registryOrThrow(Registries.STRUCTURE).entrySet()) {
                String id = entry.getKey().location().toString();
                Structure structure = entry.getValue();
                Predicate<Holder<Biome>> original = structure.biomes()::contains;
                var afterLush = (Predicate<Holder<Biome>>) lush.invoke(null, active, id, original);
                var effective = (Predicate<Holder<Biome>>) (destinations == null
                        ? instance.invoke(null, active, id, afterLush)
                        : instance.invoke(null, active, id, afterLush, destinations.invoke(null, chunks.getGeneratorState(), structure)));
                List<String> before = new ArrayList<>();
                List<String> after = new ArrayList<>();
                palette.forEach((name, biome) -> {
                    if (original.test(biome)) before.add(name);
                    if (effective.test(biome)) after.add(name);
                });
                structures.put(id, new Coverage(before, after, memberships.getOrDefault(structure, Set.of()),
                        registered.getOrDefault(structure,Set.of()), dimensions.getOrDefault(structure,Set.of()),
                        structure.biomes().size()));
            }
            return Map.of("schema", 1, "status", "ok", "seed", level.getSeed(),
                    "locatePalette", palette.keySet(), "structures", structures, "hasRemapping", destinations != null,
                    "firstDrawsBeforeBiomeAndTerrain", firstDraws(level));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot audit TD structure biome coverage", failure);
        }
    }

    // Exercise the installed order hook and vanilla's first weighted draw on the actual registry.
    // These are candidate counts. The chunk census separately measures accepted starts.
    @SuppressWarnings("unchecked")
    private static Map<String,Map<String,Integer>> firstDraws(ServerLevel level) throws ReflectiveOperationException {
        var result = new TreeMap<String,Map<String,Integer>>();
        Method order;
        try {
            order = Class.forName("tdfamilyorder.FamilyOrder").getMethod("arrange",List.class,long.class,
                    net.minecraft.world.level.ChunkPos.class);
        } catch (ClassNotFoundException absent) { return result; }
        var sets = level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET);
        for (String name : List.of("igloos","jungle_temples","ocean_ruins","woodland_mansions","swamp_huts",
                "desert_pyramids","strongholds","shipwrecks","nether_complexes","nether_fossils","end_cities",
                "mineshafts","pillager_outposts","ocean_monuments","ruined_portals","ancient_cities","trial_chambers")) {
            var set = sets.get(net.minecraft.resources.ResourceLocation.withDefaultNamespace(name));
            if (set==null || set.structures().size()<2) continue;
            var counts = new TreeMap<String,Integer>();
            var random = new net.minecraft.world.level.levelgen.WorldgenRandom(
                    new net.minecraft.world.level.levelgen.LegacyRandomSource(0L));
            for (int index=0;index<4096;index++) {
                var pos = new net.minecraft.world.level.ChunkPos(index%64-32,index/64-32);
                var entries = (List<net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry>)
                        order.invoke(null,set.structures(),level.getSeed(),pos);
                random.setLargeFeatureSeed(level.getSeed(),pos.x,pos.z);
                int draw=random.nextInt(entries.stream().mapToInt(e -> e.weight()).sum());
                for (var entry : entries) if ((draw-=entry.weight())<0) {
                    counts.merge(entry.structure().unwrapKey().orElseThrow().location().toString(),1,Integer::sum);
                    break;
                }
            }
            result.put(name,counts);
        }
        return result;
    }
}
