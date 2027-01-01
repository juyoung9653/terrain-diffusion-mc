import com.finndog.moogs_structures.world.structures.placements.AdvancedRandomSpread;
import com.finndog.moogs_structures.world.structures.placements.ConditionalConcentricRings;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureReservations;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.io.InputStreamReader;
import java.util.List;
import java.util.zip.ZipFile;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;

/** The structure is a stand-in. Only the placement and TD reservations are under test. */
public final class MoogSpreadTest {
    private static final StructureReservations.Preflight NO_ASSEMBLY = (s, p) -> {
        throw new AssertionError("speculative assembly");
    };

    public static void main(String[] args) throws Exception {
        // td_family_order 1.0 requires this exact mixin target, even with no Moog sets loaded.
        StructureReservations.class.getDeclaredMethod("lambda$preflight$2",
                Class.forName(StructureReservations.class.getName() + "$SetPlan"),
                ChunkPos.class, StructureReservations.Preflight.class);
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var id = ResourceLocation.parse("mtr:badlands_temple");
        AdvancedRandomSpread placement, rival, distant;
        try (var pack = new ZipFile(args[0])) {
            var file = pack.getEntry("data/mtr/worldgen/structure_set/badlands_temple.json");
            var data = JsonParser.parseReader(new InputStreamReader(pack.getInputStream(file))).getAsJsonObject();
            assert data.getAsJsonObject("placement").get("type").getAsString().equals("moogs_structures:advanced_random_spread");
            placement = AdvancedRandomSpread.CODEC.codec().parse(JsonOps.INSTANCE, data.get("placement")).getOrThrow();
            rival = AdvancedRandomSpread.CODEC.codec().parse(JsonOps.INSTANCE, data.get("placement")).getOrThrow();
            data.getAsJsonObject("placement").addProperty("min_distance_from_world_origin",1000);
            distant = AdvancedRandomSpread.CODEC.codec().parse(JsonOps.INSTANCE, data.get("placement")).getOrThrow();
            assert distant.minDistanceFromWorldOrigin().orElseThrow()==1000;
        }
        placement.setOwningSetId(id);
        assert placement.spacing() == 53 && placement.separation() == 13;
        var structures = new MappedRegistry<Structure>(Registries.STRUCTURE, Lifecycle.stable());
        var temple = new DesertPyramidStructure(new Structure.StructureSettings.Builder(HolderSet.direct()).build());
        var holder = structures.register(ResourceKey.create(Registries.STRUCTURE, id), temple, RegistrationInfo.BUILT_IN);
        structures.freeze();
        var sets = new MappedRegistry<StructureSet>(Registries.STRUCTURE_SET, Lifecycle.stable());
        var set = new StructureSet(holder, placement);
        var ref = sets.register(ResourceKey.create(Registries.STRUCTURE_SET, id), set, RegistrationInfo.BUILT_IN);
        var otherId = ResourceLocation.parse("test:other");
        rival.setOwningSetId(otherId);
        var other = new StructureSet(holder, rival);
        var otherRef = sets.register(ResourceKey.create(Registries.STRUCTURE_SET, otherId), other, RegistrationInfo.BUILT_IN);
        var unknown = new StructureSet(holder, new RandomSpreadStructurePlacement(53, 13, RandomSpreadType.LINEAR, 269752772) {});
        var unknownRef = sets.register(ResourceKey.create(Registries.STRUCTURE_SET, ResourceLocation.parse("test:unknown")),
                unknown, RegistrationInfo.BUILT_IN);
        var ringId = ResourceLocation.parse("mtr:stronghold");
        var rings = new ConditionalConcentricRings(net.minecraft.core.Vec3i.ZERO,
                net.minecraft.world.level.levelgen.structure.placement.StructurePlacement.FrequencyReductionMethod.DEFAULT,
                1f, 170159968, java.util.Optional.empty(), 48, 3, HolderSet.direct(), "mtr", "stronghold",
                128, 26, java.util.Optional.of("mtr:stronghold"), java.util.Optional.of(36));
        var ringSet = new StructureSet(holder, rings);
        var ringRef = sets.register(ResourceKey.create(Registries.STRUCTURE_SET, ringId), ringSet, RegistrationInfo.BUILT_IN);
        var farId = ResourceLocation.parse("test:distant");
        distant.setOwningSetId(farId);
        var farSet = new StructureSet(holder,distant);
        var farRef = sets.register(ResourceKey.create(Registries.STRUCTURE_SET, farId), farSet, RegistrationInfo.BUILT_IN);
        sets.freeze();
        var constructor = ChunkGeneratorStructureState.class.getDeclaredConstructor(
                RandomState.class, BiomeSource.class, long.class, long.class, List.class);
        constructor.setAccessible(true);
        long seed = 42;
        var state = constructor.newInstance(null, null, seed, seed, List.of(ref, unknownRef));
        var config = StructurePlacementConfig.validate(new StructurePlacementConfig.Document());
        // Supply a completed native ring, without a biome search or any chunk generation.
        var ringState = constructor.newInstance(null, null, seed, seed, List.of(ringRef));
        var generated = ChunkGeneratorStructureState.class.getDeclaredField("hasGeneratedPositions");
        generated.setAccessible(true);
        generated.setBoolean(ringState, true);
        var positions = ChunkGeneratorStructureState.class.getDeclaredField("ringPositions");
        positions.setAccessible(true);
        @SuppressWarnings("unchecked")
        var loaded = (java.util.Map<Object, java.util.concurrent.CompletableFuture<List<ChunkPos>>>) positions.get(ringState);
        var ringPos = new ChunkPos(-97, 64);
        loaded.put(rings, java.util.concurrent.CompletableFuture.completedFuture(List.of(ringPos)));
        var ringPlanner = new StructureReservations(ringState, structures, config);
        assert ringPlanner.winner(temple, ringPos, ringSet, NO_ASSEMBLY) != null;
        assert ringPlanner.winner(temple, new ChunkPos(-96, 64), ringSet, NO_ASSEMBLY) == null;
        assert ringPlanner.nearbyWinners(ringPos, 1).size() == 1;
        loaded.put(rings, java.util.concurrent.CompletableFuture.completedFuture(List.of()));
        assert ringPlanner.winner(temple, ringPos, ringSet, NO_ASSEMBLY) == null;
        var planner = new StructureReservations(state, structures, config);
        var farState = constructor.newInstance(null,null,seed,seed,List.of(farRef));
        var farPlanner = new StructureReservations(farState,structures,config);
        for (int region : List.of(0,-3)) {
            var candidate = distant.getPotentialStructureChunk(seed,region*distant.spacing(),0);
            boolean eligible = distant.isStructureChunk(farState,candidate.x,candidate.z);
            assert eligible == (region!=0);
            assert (farPlanner.winner(temple,candidate,farSet,NO_ASSEMBLY)!=null) == eligible;
            assert !farPlanner.nearbyWinners(candidate,0).isEmpty() == eligible;
        }
        var pos = placement.getPotentialStructureChunk(seed, -1, 1);
        assert pos.x < 0 && pos.z >= 0 && placement.isStructureChunk(state, pos.x, pos.z);
        assert planner.winner(temple, pos, unknown, NO_ASSEMBLY) == null;
        var result = planner.winner(temple, pos, set, NO_ASSEMBLY);
        assert result != null && result.descriptor().conservative() && result.candidate().gap() == 100;
        assert planner.winner(temple, new ChunkPos(pos.x + 1, pos.z), set, NO_ASSEMBLY) == null;
        assert planner.nearbyWinners(pos, 0).size() == 1;

        // Collide two sets on the very same effective grid. Disabling the winner must
        // also remove it from the rival search, including after a cached preflight.
        var pair = constructor.newInstance(null, null, seed, seed, List.of(ref, otherRef));
        var competing = new StructureReservations(pair, structures, config);
        boolean firstWins = competing.winner(temple, pos, set, NO_ASSEMBLY) != null;
        assert firstWins != (competing.winner(temple, pos, other, NO_ASSEMBLY) != null);
        (firstWins ? placement : rival).setNoStructureOnThisVersion(true);
        assert competing.winner(temple, pos, firstWins ? set : other, NO_ASSEMBLY) == null;
        assert competing.winner(temple, pos, firstWins ? other : set, NO_ASSEMBLY) != null;
        System.out.println("MoogSpreadTest: PASS seed=" + seed + " origin=" + pos + " spacing=53 separation=13");
    }
}
