package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig.Snapshot;
import com.mojang.logging.LogUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.*;
import java.util.*;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.structures.*;
import com.github.xandergos.terraindiffusionmc.mixin.StructurePlacementAccess;

/** Bounded, chunk-free preflight arbitration; never requests neighboring STARTS. */
public final class StructureReservations {
    // Audited installed implementations retain exactly one seed-only grid origin per cell.
    // Their biome/ring/exclusion predicates only remove origins; those predicates remain
    // in vanilla createStructures, never in this terrain-free reservation enumeration.
    private static final Set<String> VERIFIED_SPREAD_SUBCLASSES=Set.of(
            "com.github.L_Ender.cataclysm.world.structures.placements.CataclysmRandomSpread",
            "net.mehvahdjukaar.supplementaries.common.worldgen.RandomSpreadStructurePlacementWithExclusion",
            "com.yungnickyoung.minecraft.betterdeserttemples.world.placement.BetterDesertTemplePlacement",
            "com.yungnickyoung.minecraft.betterjungletemples.world.placement.BetterJungleTemplePlacement",
            "com.yungnickyoung.minecraft.betterstrongholds.world.placement.BetterStrongholdsPlacement");
    // Moog's Structure Lib 4.1.1 overrides the grid itself. Both spacing() and
    // getPotentialStructureChunk() read the same effective spacing from Memo.
    // applyAdditionalChunkRestrictions() excludes disabled/replaced sets.
    private static final String MOOG_SPREAD="com.finndog.moogs_structures.world.structures.placements.AdvancedRandomSpread";
    // 4.1.1 changes count and distance. The generator state still owns the actual ring positions.
    private static final String MOOG_RINGS="com.finndog.moogs_structures.world.structures.placements.ConditionalConcentricRings";
    private static final Map<String,String> MOOG_RING_BYTES=Map.of(
            MOOG_RINGS.replace('.','/')+".class","4845652cd634e40ee8c6ca9d866a217f1fe22fa2c73697727a883bb951c0eaa4");
    private static final Map<String,String> MOOG_GRID_BYTES=Map.of(
            MOOG_SPREAD.replace('.','/')+".class","a7242f77c575fe969b86a47f37b850ea827d8fd00c1434e726157ebfb5b66308",
            MOOG_SPREAD.replace('.','/')+"$Memo.class","1bc7576ce686fd5594c3981a96af952e39966ff85aa9a2d5678dd2ce397b83c5");
    // Reviewed native assembly paths use only seeded local builders, templates and generator
    // height/biome queries. Stronghold is excluded because its piece selection mutates statics.
    private static final Set<Class<?>> PREFLIGHT_STRUCTURES=Set.of(JigsawStructure.class,
            BuriedTreasureStructure.class,DesertPyramidStructure.class,IglooStructure.class,
            JungleTempleStructure.class,OceanRuinStructure.class,ShipwreckStructure.class,
            SwampHutStructure.class,RuinedPortalStructure.class,OceanMonumentStructure.class,
            MineshaftStructure.class,WoodlandMansionStructure.class);
    // Only reviewed, seed-local assembly paths may reserve their actual footprint.
    private static final String MOOG_GENERIC = "com.finndog.moogs_structures.world.structures.GenericJigsawStructure";
    private static final Map<String,Map<String,String>> MODDED_PREFLIGHT=Map.of(
            MOOG_GENERIC,Map.of(
                    "com/finndog/moogs_structures/world/structures/GenericJigsawStructure.class","b3848521d3b3fdeeb60510da5750bc33c0c942bc664b19442e915643e4cdc2a7",
                    "com/finndog/moogs_structures/world/structures/pieces/PieceLimitedJigsawManager.class","be0acdb729081b7678fa9d4296ad16ea248247cab04efadbbc5e3a2df42ff2dc",
                    "com/finndog/moogs_structures/world/structures/pieces/PieceLimitedJigsawManager$Assembler.class","82e015aebf64b0f865f501ee1ee530d11b1c56dd2bc19f0963fe34437bbdc66c",
                    "com/finndog/moogs_structures/utils/GeneralUtils.class","884ef76b1a60cdf67195759974dd22de05fb75938486a964741f92ee4e48819c",
                    "com/finndog/moogs_structures/misc/structurepiececounter/StructurePieceCountsManager.class","660b43364f0a4f651188f3ae7e9d69e3eb01f8ce1c1aa7d2c95077a8e2285b57",
                    "com/finndog/moogs_structures/utils/BoxOctree.class","c7e7dd428fe95a4336a827d433656b01d6b48498c5f6b6aec519ab753ea6cb88",
                    "com/finndog/moogs_structures/world/structures/pieces/VersionAwareSinglePoolElement.class","5f95921b2bad1899d05e5387aeb2fc6002da62b05a8f9d9f9361e822ed2f1663",
                    "com/finndog/moogs_structures/world/structures/terrainadaptation/EnhancedTerrainAdaptation.class","31c74d224e2475d63b1cca7b09dddc87258f994086231166643e99d38e267552"),
            // Better Dungeons 5.1.4 builds the tunnel tree locally from the context random.
            "com.yungnickyoung.minecraft.betterdungeons.world.structure.spider_dungeon.SpiderDungeonStructure",Map.of(
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/piece/SpiderDungeonBigTunnelPiece.class","762c8cd673e01f7040f0d947f6121b834f221eee42c478c4e20c5912574c8152",
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/piece/SpiderDungeonEggRoomPiece.class","cd512043638c952388e06334545e2bd605af443fb02350abe765355e074d3f9e",
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/piece/SpiderDungeonNestPiece.class","6382f85090d1f86ba659821044bbc2ec795f65f112899c9c174cb7d78fcbf9a8",
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/piece/SpiderDungeonPiece.class","03ae6cf738134945d275a2e5c9cc9cb491ebdc5695840e21610bb992b9e519d5",
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/piece/SpiderDungeonSmallTunnelPiece.class","cbc563504109e97c536a6527c8af586aeab0ba01e81412d455a5ec647719c6aa",
                    "com/yungnickyoung/minecraft/betterdungeons/world/structure/spider_dungeon/SpiderDungeonStructure.class","6930ccd5802443b71d12dcdb6d7b7fe2ea17970c3eca545d81130fe6354828c9"),
            // Better Archeology 1.3.9 checks the local height and assembles a seeded vanilla jigsaw.
            "net.Pandarix.world.structure.ArcheologyStructures",Map.of(
                    "net/Pandarix/world/structure/ArcheologyStructures.class","188f23dcda2f655ea36129d542ba6b7af9f7b5e48283e9c3630247098e618865"),
            "com.yungnickyoung.minecraft.yungsapi.world.structure.YungJigsawStructure",Map.of(
                    "com/yungnickyoung/minecraft/yungsapi/world/structure/YungJigsawStructure.class","debd4d27d15afdb45dbacdf001529766bb63298a75610e83b1ec303c02f1cccd",
                    "com/yungnickyoung/minecraft/yungsapi/world/structure/jigsaw/JigsawManager.class","76073a9f443070a47a98c23401c82afb9dae3e1f43b4e96ef80c3f2e8226a8fd",
                    "com/yungnickyoung/minecraft/yungsapi/world/structure/jigsaw/assembler/JigsawStructureAssembler.class","3ec95fd31842f25683e28666ca898f4e5943436dbe24f08fa8ed7a3dc6519814"),
            "com.yungnickyoung.minecraft.bettermineshafts.world.BetterMineshaftStructure",Map.of(
                    "com/yungnickyoung/minecraft/bettermineshafts/world/BetterMineshaftStructure.class","dcd0e012a4a0abf8e9809411cf18dd6170dcc73975bdca6d9c81ace1193dab05",
                    "com/yungnickyoung/minecraft/bettermineshafts/world/generator/BetterMineshaftGenerator.class","75fc2ffa030910e142eabdab2e1cdc22f8736eed3cf63f8126ee14d31abac7f6"));
    private final Map<Class<?>,Boolean> verifiedModdedClasses=new java.util.concurrent.ConcurrentHashMap<>();
    public record Descriptor(Structure structure, int attempt, PlacementGeometry.Rect bounds,
            PlacementGeometry.Rect influence, List<String> pieces, String terrainFingerprint, int gap, boolean surface, boolean conservative) {}
    public record Reservation(PlacementGeometry.Candidate candidate, Descriptor descriptor) {}
    @FunctionalInterface public interface Preflight {
        Descriptor assemble(Structure structure, ChunkPos owner);
        default StructurePlacementAudit.Context audit() { return null; }
        default Descriptor assemble(Structure structure, ChunkPos owner, StructureHeightCache heights) {
            return assemble(structure,owner);
        }
    }
    private record Key(String set, int x, int z) {}
    private final PlacementGeometry.PreflightCache<Key,Optional<Descriptor>> preflights=new PlacementGeometry.PreflightCache<>(8192);
    private record VillageChoice(ChunkPos owner,Descriptor descriptor) {}
    private final PlacementGeometry.PreflightCache<Key,Optional<VillageChoice>> villageCells=new PlacementGeometry.PreflightCache<>(2048);
    private final PlacementGeometry.AcceptedIndex<Key,Descriptor> accepted=new PlacementGeometry.AcceptedIndex<>();
    private record SetPlan(String id, StructureSet set, int radius, int gap, double multiplier,
                           Set<String> memberIds, boolean hasDesertVillage, PlacementGeometry.Gap unselectedGap,
                           int minOriginDistance) {
        boolean allowedOrigin(ChunkPos pos, long seed) {
            if (!set.placement().applyAdditionalChunkRestrictions(pos.x,pos.z,seed)) return false;
            if (minOriginDistance < 0) return true;
            // Match AdvancedRandomSpread 4.1.1 exactly, including its int arithmetic
            // and chunk corner. Never enter its recursive exclusion search here.
            int x = pos.getMinBlockX(), z = pos.getMinBlockZ();
            return x*x + z*z >= minOriginDistance*minOriginDistance;
        }
        int searchGap(PlacementGeometry.Gap selected) {
            return selected.searchGap(gap,memberIds,hasDesertVillage);
        }
    }
    private final ChunkGeneratorStructureState state;
    private final List<SetPlan> sets;
    private final Set<String> preflightFailures=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Registry<Structure> registry;
    private final Snapshot config;
    private final boolean censusBothGroups = Boolean.getBoolean("td.villages.censusBothGroups");
    private final boolean auditVillageWork = Boolean.getBoolean("td.villages.auditWork");
    public record VillageWork(long members, long threadCpuNanos, long attempts) {}
    private final Map<String, VillageWork> villageWork = new java.util.concurrent.ConcurrentHashMap<>();

    public Map<String, VillageWork> villageWork() { return Map.copyOf(villageWork); }

    public StructureReservations(ChunkGeneratorStructureState state, Registry<Structure> registry, Snapshot config) {
        this.state = state;
        this.registry=registry;
        this.config=config;
        List<SetPlan> plans = new ArrayList<>();
        for (Holder<StructureSet> holder : state.possibleStructureSets()) {
            if (LushCaveRuinsCompatibility.isNativeOnlySet(holder.value())) continue;
            String id = holder.unwrapKey().map(k -> k.location().toString())
                    .orElseGet(() -> UnifiedVillageSets.syntheticId(holder.value()));
            if (id == null) { LogUtils.getLogger().warn("TD structure reservation rejects unregistered structure set"); continue; }
            StructurePlacement placement = holder.value().placement();
            boolean supportedSpread=placement instanceof RandomSpreadStructurePlacement
                    && (placement.getClass()==RandomSpreadStructurePlacement.class
                    || placement.getClass()==UnifiedVillagePlacement.class || VERIFIED_SPREAD_SUBCLASSES.contains(placement.getClass().getName())
                    || (MOOG_SPREAD.equals(placement.getClass().getName())
                        && verifiedModdedClasses.computeIfAbsent(placement.getClass(),StructureReservations::verifiedMoogGrid)));
            boolean supportedRings=placement.getClass()==ConcentricRingsStructurePlacement.class
                    || (placement instanceof ConcentricRingsStructurePlacement && MOOG_RINGS.equals(placement.getClass().getName())
                        && verifiedModdedClasses.computeIfAbsent(placement.getClass(),StructureReservations::verifiedMoogGrid));
            if (!supportedSpread && !supportedRings) {
                LogUtils.getLogger().warn("TD structure reservation rejects unsupported placement {} for {}", placement.getClass().getName(), id);
                continue;
            }
            int radius = 0, gap = 100;
            double multiplier = 1;
            boolean hasDesertVillage = false;
            Set<String> memberIds = new HashSet<>();
            for (StructureSet.StructureSelectionEntry entry : holder.value().structures()) {
                String memberId = String.valueOf(registry.getKey(entry.structure().value()));
                memberIds.add(memberId);
                hasDesertVillage |= VillageDistributionGeometry.isDesertVillage(memberId);
                var policy = config.resolve(memberId);
                radius = Math.max(radius, policy.reservationRadiusBlocks());
                gap = Math.max(gap, policy.minGapBlocks());
                multiplier = Math.max(multiplier, policy.spacingMultiplier());
            }
            // A conservative mixed set has no known member. Never use a possible member's
            // extra distance to veto an unrelated start; the actual commit checks both IDs.
            var unselectedGap = memberIds.size()==1 ? config.gap(memberIds.iterator().next(),gap) : new PlacementGeometry.Gap(gap);
            plans.add(new SetPlan(id, holder.value(), radius, gap, multiplier, Set.copyOf(memberIds), hasDesertVillage,
                    unselectedGap, minOriginDistance(placement)));
        }
        plans.sort(Comparator.comparing(SetPlan::id));
        sets = List.copyOf(plans);
    }

    private PlacementGeometry.Candidate candidate(SetPlan set, ChunkPos pos) {
        return new PlacementGeometry.Candidate(set.id, pos.x, pos.z, set.radius, set.gap,
                PlacementGeometry.priority(state.getLevelSeed(), set.id, pos.x, pos.z));
    }

    /** Final actual-start reservation; this planner belongs to exactly one structure state/dimension. */
    public boolean accept(ChunkPos owner,Descriptor descriptor) {
        String id=String.valueOf(registry.getKey(descriptor.structure()));
        return accepted.accept(new Key(id,owner.x,owner.z),descriptor,descriptor.bounds(),descriptor.influence(),
                config.gap(id,descriptor.gap()));
    }

    /** Exact vanilla weighted draw/removal order, including fallback after local policy failure. */
    private Descriptor preflight(SetPlan set, ChunkPos owner, Preflight assembly) {
        return StructurePlacementAudit.cached(preflights,new Key(set.id,owner.x,owner.z),assembly.audit(),() -> {
            try {
                var placement=set.set.placement();
                if (placement instanceof UnifiedVillagePlacement villages) {
                    VillageChoice choice=villageChoice(set,villages,owner,assembly);
                    if (assembly.audit()!=null && choice!=null && !choice.owner().equals(owner)) {
                        var audit=assembly.audit();
                        audit.trace=audit.trace.alternate(String.valueOf(registry.getKey(choice.descriptor().structure())),choice.owner());
                    }
                    return choice!=null && choice.owner().equals(owner) ? Optional.of(choice.descriptor()) : Optional.empty();
                }
                // The custom placement grid origins are audited, but their full biome/ring searches
                // are deliberately not invoked from speculative worldgen. Preserve a conservative
                // envelope for these and for unaudited structure implementations.
                if (auditedPlacement(placement,Collections.newSetFromMap(new IdentityHashMap<>()))) {
                    if (!placement.isStructureChunk(state,owner.x,owner.z)) return rejected(assembly,"policy_placement");
                } else if (!vanillaCataclysmSite(set)) {
                    return densityEligible(set,owner) ? Optional.of(conservative(set,owner)) : rejected(assembly,"policy_density");
                }
                List<StructureSet.StructureSelectionEntry> entries=new ArrayList<>(set.set.structures());
                WorldgenRandom random=new WorldgenRandom(new LegacyRandomSource(0L));
                random.setLargeFeatureSeed(state.getLevelSeed(),owner.x,owner.z);
                int weight=entries.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
                while (!entries.isEmpty()) {
                    int index=0;
                    if (entries.size()>1) {
                        int draw=random.nextInt(weight);
                        for (;index<entries.size()-1;index++) {
                            draw-=entries.get(index).weight();
                            if (draw<0) break;
                        }
                    } else if (set.set.structures().size()>1) {
                        // Vanilla still consumes the weighted draw for the final fallback.
                        random.nextInt(weight);
                    }
                    var entry=entries.remove(index);
                    weight-=entry.weight();
                    Structure selected=entry.structure().value();
                    if (!auditedStructure(selected))
                        return densityEligible(set,owner) ? Optional.of(conservative(set,owner)) : rejected(assembly,"policy_density");
                    Descriptor result=assembly.assemble(selected,owner);
                    if (result!=null) {
                        String selectedId=String.valueOf(registry.getKey(selected));
                        double multiplier=config.resolve(selectedId).spacingMultiplier();
                        if (PlacementGeometry.densityFraction(state.getLevelSeed(),set.id,owner.x,owner.z)
                                < 1.0/(multiplier*multiplier)) return Optional.of(result);
                        if (assembly.audit()!=null) assembly.audit().trace.policy(selectedId,owner,"policy_density");
                        return Optional.empty();
                    }
                }
                return Optional.empty();
            } catch (RuntimeException failure) {
                // Streams' trial pass uses this as asynchronous control flow. Its outer
                // ChunkStepDefer awaits the river plates and retries STRUCTURE_STARTS.
                // Caching an empty/conservative result here permanently loses candidates.
                if (StructurePreflightControl.isDeferred(failure)) throw failure;
                // Speculative failures cannot crash an unrelated owner. The actual native
                // assembly below arbitration still propagates its own failure normally.
                // The maximum set density/gap and envelope are deliberately conservative.
                if (preflightFailures.add(set.id)) LogUtils.getLogger().warn(
                        "TD speculative structure preflight failed for {}; retaining conservative reservation",set.id,failure);
                if (set.set.placement() instanceof UnifiedVillagePlacement) return rejected(assembly,"preflight_error");
                return densityEligible(set,owner) ? Optional.of(conservative(set,owner)) : rejected(assembly,"policy_density");
            }
        }).orElse(null);
    }

    private static Optional<Descriptor> rejected(Preflight assembly,String reason) {
        if (assembly.audit()!=null) assembly.audit().trace.rejection=reason;
        return Optional.empty();
    }

    /** Group quotas apply to viable local choices, never to a weighted native fallback. */
    private VillageChoice villageChoice(SetPlan set,UnifiedVillagePlacement placement,ChunkPos owner,Preflight assembly) {
        int cellX=placement.cellX(owner),cellZ=placement.cellZ(owner);
        return StructurePlacementAudit.cached(villageCells,new Key(set.id,cellX,cellZ),assembly.audit(),() -> {
            // Only this synchronous choice shares raw heights. Cached descriptors and
            // concurrent/deferred attempts never retain or share this mutable cache.
            var heights=new StructureHeightCache();
            int[] members = auditVillageWork ? new int[1] : null;
            var cpu = auditVillageWork ? java.lang.management.ManagementFactory.getThreadMXBean() : null;
            long began = cpu != null && cpu.isCurrentThreadCpuTimeSupported() ? cpu.getCurrentThreadCpuTime() : -1;
            try {
                if (!censusBothGroups) {
                    int share = placement.settings().basicSharePercent();
                    var preferred = VillageDistributionGeometry.choose(state.getLevelSeed(), cellX, cellZ, share, true, true);
                    var choice = firstVillage(set, placement, owner, preferred, assembly, heights, members);
                    if (choice == null && share > 0 && share < 100) {
                        StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID, "availability fallback");
                        preferred = preferred == VillageDistributionGeometry.Group.BASIC
                                ? VillageDistributionGeometry.Group.DISTINCTIVE : VillageDistributionGeometry.Group.BASIC;
                        choice = firstVillage(set, placement, owner, preferred, assembly, heights, members);
                    }
                    if (choice != null) StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,
                            "selected " + preferred.name().toLowerCase(java.util.Locale.ROOT));
                    return Optional.ofNullable(choice);
                }
                var basic=firstVillage(set,placement,owner,VillageDistributionGeometry.Group.BASIC,assembly,heights,members);
                var distinctive=firstVillage(set,placement,owner,VillageDistributionGeometry.Group.DISTINCTIVE,assembly,heights,members);
                String availability=basic!=null && distinctive!=null ? "both groups eligible"
                        : basic!=null ? "basic only eligible" : distinctive!=null ? "distinctive only eligible" : "no group eligible";
                StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,availability);
                var chosen=VillageDistributionGeometry.choose(state.getLevelSeed(),cellX,cellZ,
                        placement.settings().basicSharePercent(),basic!=null,distinctive!=null);
                if (chosen==null) return Optional.empty();
                if (basic==null || distinctive==null) StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,"availability fallback");
                StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,"selected "+chosen.name().toLowerCase(java.util.Locale.ROOT));
                return Optional.of(chosen==VillageDistributionGeometry.Group.BASIC ? basic : distinctive);
            } finally {
                if (members != null) {
                    long elapsed = began < 0 ? -1 : cpu.getCurrentThreadCpuTime() - began;
                    villageWork.merge(cellX + "," + cellZ, new VillageWork(members[0], elapsed, 1),
                            (a, b) -> new VillageWork(a.members + b.members,
                                    a.threadCpuNanos < 0 || b.threadCpuNanos < 0 ? -1 : a.threadCpuNanos + b.threadCpuNanos,
                                    a.attempts + b.attempts));
                }
                StructurePlacementRuntime.recordHeightCache(heights.snapshot());
            }
        }).orElse(null);
    }

    private VillageChoice firstVillage(SetPlan set,UnifiedVillagePlacement placement,ChunkPos owner,
            VillageDistributionGeometry.Group group,Preflight assembly,StructureHeightCache heights,int[] work) {
        List<StructureSet.StructureSelectionEntry> members=set.set.structures().stream().filter(entry ->
                VillageDistributionGeometry.group(String.valueOf(registry.getKey(entry.structure().value())),placement.epicLoaded())==group).toList();
        if (members.isEmpty()) return null;
        var hops = placement.candidates(state.getLevelSeed(), owner);
        var rivers = ((ScaledStructureState) (Object) state).terrainDiffusion$riverPlan();
        if (rivers != SettlementRiverPlan.EMPTY && hops.stream()
                .allMatch(pos -> rivers.covers(pos.getMiddleBlockX(), pos.getMiddleBlockZ()))) {
            // List.sort is stable. Equal bands retain the original seeded hop priority.
            hops = new ArrayList<>(hops);
            hops.sort(Comparator.comparingInt(pos -> rivers.band(pos.getMiddleBlockX(), pos.getMiddleBlockZ())));
        }
        for (ChunkPos hop:hops) {
            var ordered=new ArrayList<>(members);
            ordered.sort(Comparator.comparingLong(entry -> PlacementGeometry.priority(state.getLevelSeed(),
                    String.valueOf(registry.getKey(entry.structure().value())),hop.x,hop.z)));
            for (var entry:ordered) {
                Structure structure=entry.structure().value();
                if (!auditedStructure(structure)) {
                    if (assembly.audit()!=null) assembly.audit().trace.policy(String.valueOf(registry.getKey(structure)),hop,"policy_unaudited_member");
                    continue;
                }
                String id=String.valueOf(registry.getKey(structure));
                if (!VillageDistributionGeometry.densityEligible(state.getLevelSeed(),id,hop.x,hop.z,
                        config.resolve(id).spacingMultiplier())) {
                    StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,"member density rejected");
                    if (assembly.audit()!=null) assembly.audit().trace.policy(id,hop,"policy_density");
                    continue;
                }
                StructurePlacementRuntime.count(VillageDistributionGeometry.SET_ID,"member preflights");
                if (work != null) work[0]++;
                Descriptor descriptor=assembly.assemble(structure,hop,heights);
                if (descriptor!=null) return new VillageChoice(hop,descriptor);
            }
        }
        return null;
    }

    // A raw origin is an upper bound on this custom grid. Its exclusion search
    // remains native-only. Eliminate impossible reservations by checking the
    // actual vanilla jigsaws at that origin without invoking the custom search.
    private static boolean vanillaCataclysmSite(SetPlan plan) {
        if (!plan.id.equals("cataclysm:abandoned_structures") && !plan.id.equals("cataclysm:desert_structures"))
            return false;
        for (var entry : plan.set.structures())
            if (entry.structure().value().getClass()!=JigsawStructure.class) return false;
        return true;
    }

    private boolean auditedStructure(Structure structure) {
        Class<?> type=structure.getClass();
        if (PREFLIGHT_STRUCTURES.contains(type)) return true;
        if (MOOG_GENERIC.equals(type.getName())) {
            var key=registry.getKey(structure);
            if (key==null || !key.getNamespace().equals("mmr")) return false;
        }
        var expected=MODDED_PREFLIGHT.get(type.getName());
        if (expected==null) return false;
        return verifiedModdedClasses.computeIfAbsent(type,key -> {
            boolean verified=matchesBytes(key,expected);
            if (!verified) LogUtils.getLogger().warn("TD structure preflight audit does not match {}; retaining conservative reservation",key.getName());
            return verified;
        });
    }

    // A new lambda before preflight renumbers td_family_order 1.0's lambda$preflight$2 target.
    private static boolean verifiedMoogGrid(Class<?> type) {
        return matchesBytes(type,MOOG_RINGS.equals(type.getName()) ? MOOG_RING_BYTES : MOOG_GRID_BYTES);
    }
    private static int minOriginDistance(StructurePlacement placement) {
        if (!MOOG_SPREAD.equals(placement.getClass().getName())) return -1;
        try {
            Object value = placement.getClass().getMethod("minDistanceFromWorldOrigin").invoke(placement);
            if (value instanceof Optional<?> distance && distance.orElse(null) instanceof Integer blocks)
                return blocks;
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            LogUtils.getLogger().warn("Moog origin restriction unavailable, retaining conservative reservations", unavailable);
        }
        return -1;
    }

    private static boolean matchesBytes(Class<?> type,Map<String,String> expected) {
        try {
            for (var entry:expected.entrySet()) {
                try (var input=type.getResourceAsStream("/"+entry.getKey())) {
                    if (input==null || !HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                            .digest(input.readAllBytes())).equals(entry.getValue())) return false;
                }
            }
            return true;
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException unavailable) { return false; }
    }

    private boolean auditedPlacement(StructurePlacement placement,Set<StructurePlacement> seen) {
        if (placement.getClass()!=RandomSpreadStructurePlacement.class
                && placement.getClass()!=ConcentricRingsStructurePlacement.class) return false;
        if (!seen.add(placement)) return false;
        var exclusion=((StructurePlacementAccess)(Object)placement).terrainDiffusion$exclusionZone();
        return exclusion.isEmpty() || auditedPlacement(exclusion.get().otherSet().value().placement(),seen);
    }

    private boolean densityEligible(SetPlan set,ChunkPos owner) {
        return PlacementGeometry.densityFraction(state.getLevelSeed(),set.id,owner.x,owner.z)
                < 1.0/(set.multiplier*set.multiplier);
    }
    private Descriptor conservative(SetPlan set,ChunkPos owner) {
        var bounds=candidate(set,owner).envelope();
        var dependency=new PlacementGeometry.Rect(owner.getMinBlockX()-128,owner.getMinBlockZ()-128,
                owner.getMaxBlockX()+128,owner.getMaxBlockZ()+128);
        return new Descriptor(null,-1,bounds,bounds.union(dependency),List.of(),"",set.gap,false,true);
    }
    private PlacementGeometry.Viable viable(SetPlan set,ChunkPos owner,Descriptor descriptor) {
        var raw=candidate(set,owner);
        var actual=new PlacementGeometry.Candidate(raw.id(),raw.chunkX(),raw.chunkZ(),raw.radius(),descriptor.gap(),raw.priority(),
                !descriptor.conservative() && descriptor.surface() ? 0 : 1);
        var gap=descriptor.structure()==null ? set.unselectedGap
                : config.gap(String.valueOf(registry.getKey(descriptor.structure())),descriptor.gap());
        return new PlacementGeometry.Viable(actual,descriptor.bounds(),descriptor.influence(),gap);
    }

    public Reservation winner(Structure structure,ChunkPos owner,StructureSet generatingSet,Preflight assembly) {
        var audit=assembly.audit();
        var visit=audit==null ? null : audit.visit;
        if (visit!=null) visit.reason="policy_unsupported_set";
        for (SetPlan own:sets) {
            if (own.set!=generatingSet) continue;
            if (!rawOrigin(own,owner)) {
                if (visit!=null) visit.reason="policy_not_raw_origin";
                continue;
            }
            Descriptor selected=preflight(own,owner,assembly);
            if (visit!=null) {
                var trace=audit.trace;
                if (selected==null) visit.selection(own.id,trace,trace.rejection,trace.selectedId,trace.selectedOwner,false);
                else visit.selection(own.id,trace,selected.conservative() || selected.structure()==structure
                                ? "selected" : "member_not_selected",
                        selected.conservative() ? null : String.valueOf(registry.getKey(selected.structure())),owner,selected.conservative());
            }
            // Never let native fallback replace a selected entry rejected by arbitration.
            if (selected==null || (!selected.conservative() && selected.structure()!=structure)) return null;
            var candidate=viable(own,owner,selected);
            for (SetPlan other:sets) {
                // Both broad-phase filters must allow any matching member through to preflight.
                int gap=other.searchGap(candidate.gap());
                int range=(Math.max(own.radius,136)+Math.max(other.radius,136)+gap+31)/16;
                for (ChunkPos origin:origins(other,owner,range)) {
                    var rival=candidate(other,origin);
                    // Optimistic surface tier is essential: a raw seed rank cannot prune a
                    // viable surface candidate that outranks an underground/conservative one.
                    var optimistic=rival.withTier(0);
                    if (optimistic.comparePriority(candidate.candidate())>=0) continue;
                    if (!rival.envelope().conflicts(candidate.bounds(),gap)
                            && !conservative(other,origin).influence().conflicts(candidate.influence(),0)) continue;
                    Descriptor descriptor=preflight(other,origin,assembly);
                    if (descriptor!=null) {
                        var competitor=viable(other,origin,descriptor);
                        if (competitor.defeats(candidate)) {
                            if (visit!=null) visit.defeated(candidate,competitor,descriptor.conservative() ? ""
                                    : String.valueOf(registry.getKey(descriptor.structure())),descriptor.conservative());
                            return null;
                        }
                    }
                }
            }
            return new Reservation(candidate.candidate(),selected);
        }
        return null;
    }

    public PlacementGeometry.Candidate winner(Structure structure, ChunkPos pos) {
        return winner(structure,pos,null);
    }
    public PlacementGeometry.Candidate winner(Structure structure, ChunkPos pos, StructureSet generatingSet) {
        for (SetPlan own : sets) {
            if (generatingSet!=null && generatingSet!=own.set) continue;
            if (own.set.structures().stream().noneMatch(e -> e.structure().value() == structure)
                    || !rawOrigin(own,pos)) continue;
            var candidate = candidate(own, pos);
            // Legacy terrain-free preview only; real STARTS use the descriptor overload above.
            double fraction = PlacementGeometry.densityFraction(state.getLevelSeed(),own.id,pos.x,pos.z);
            if (fraction >= 1.0 / (own.multiplier * own.multiplier)) continue;
            boolean defeated = false;
            for (SetPlan other : sets) {
                // Preview has no weighted selection, so only unambiguous members get pair floors.
                int gap = own.unselectedGap.against(other.unselectedGap);
                int range = (own.radius + other.radius + gap + 31) / 16;
                for (ChunkPos origin : origins(other, pos, range)) {
                    var rival = candidate(other,origin);
                    if (densityEligible(other,origin) && rival.comparePriority(candidate)<0
                            && rival.envelope().conflicts(candidate.envelope(),gap)) { defeated = true; break; }
                }
                if (defeated) break;
            }
            if (!defeated) return candidate;
        }
        return null;
    }

    private boolean rawOrigin(SetPlan plan,ChunkPos pos) {
        if (!plan.allowedOrigin(pos,state.getLevelSeed())) return false;
        var placement = plan.set.placement();
        if (placement instanceof RandomSpreadStructurePlacement spread) {
            return spread.getPotentialStructureChunk(state.getLevelSeed(),pos.x,pos.z).equals(pos);
        }
        if (placement instanceof ConcentricRingsStructurePlacement rings) {
            List<ChunkPos> positions=state.getRingPositionsFor(rings);
            return positions!=null && positions.contains(pos);
        }
        return false;
    }

    /** Bounded, terrain-free audit/preview candidates; weighted biome selection still happens at STARTS. */
    public List<PlacementGeometry.Candidate> nearbyWinners(ChunkPos center, int chunkRadius) {
        if (chunkRadius<0 || chunkRadius>256) throw new IllegalArgumentException("Audit radius must be 0..256 chunks");
        Map<String,PlacementGeometry.Candidate> result=new TreeMap<>();
        for (SetPlan set:sets) for (ChunkPos origin:origins(set,center,chunkRadius)) {
            for (var entry:set.set.structures()) {
                var winner=winner(entry.structure().value(),origin);
                if (winner!=null) { result.put(winner.id()+":"+winner.chunkX()+":"+winner.chunkZ(),winner); break; }
            }
        }
        return List.copyOf(result.values());
    }

    private List<ChunkPos> origins(SetPlan plan, ChunkPos center, int range) {
        StructurePlacement placement = plan.set.placement();
        List<ChunkPos> result = new ArrayList<>();
        if (placement instanceof RandomSpreadStructurePlacement spread) {
            int spacing = spread.spacing();
            for (int x = Math.floorDiv(center.x - range, spacing); x <= Math.floorDiv(center.x + range, spacing); x++) {
                for (int z = Math.floorDiv(center.z - range, spacing); z <= Math.floorDiv(center.z + range, spacing); z++) {
                    ChunkPos pos = spread.getPotentialStructureChunk(state.getLevelSeed(), x * spacing, z * spacing);
                    if (Math.abs((long)pos.x - center.x) <= range && Math.abs((long)pos.z - center.z) <= range
                            && plan.allowedOrigin(pos,state.getLevelSeed())) result.add(pos);
                }
            }
        } else if (placement instanceof ConcentricRingsStructurePlacement rings) {
            List<ChunkPos> positions = state.getRingPositionsFor(rings);
            if (positions != null) for (ChunkPos pos : positions) {
                if (Math.abs((long)pos.x - center.x) <= range && Math.abs((long)pos.z - center.z) <= range
                        && plan.allowedOrigin(pos,state.getLevelSeed())) result.add(pos);
            }
        }
        return result;
    }
}
