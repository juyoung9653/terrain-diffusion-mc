package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.CoarseBiomeHints;
import com.github.xandergos.terraindiffusionmc.pipeline.InferenceExecutor;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipeline.CoarseOverview;
import com.github.xandergos.terraindiffusionmc.world.structure.InstanceStructureCompatibility;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.github.xandergos.terraindiffusionmc.world.FastLocateSearch.*;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** Server-owned commands with bounded provider work and main-thread world verification. */
public final class FastLocateCommand {
    private static final Logger LOG = LoggerFactory.getLogger(FastLocateCommand.class);
    private static final Map<MinecraftServer, Job> JOBS = new IdentityHashMap<>();
    private static final net.minecraft.server.level.TicketType<ChunkPos> SEARCH_TICKET =
            net.minecraft.server.level.TicketType.create("td-fast-locate", java.util.Comparator.comparingLong(ChunkPos::toLong));
    private static final int TICKET_DISTANCE = 33 - net.minecraft.server.level.ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("td-locate").requires(source -> source.hasPermission(2))
                .then(branch("biome", false)).then(branch("structure", true))
                .then(literal("biomes").executes(c -> start(c.getSource(), null, DEFAULT_RADIUS, DEFAULT_SECONDS, false))
                        .then(argument("radius", IntegerArgumentType.integer(16, MAX_RADIUS))
                                .executes(c -> start(c.getSource(), null, IntegerArgumentType.getInteger(c, "radius"), DEFAULT_SECONDS, false))
                                .then(argument("seconds", IntegerArgumentType.integer(1, MAX_SECONDS))
                                        .executes(c -> start(c.getSource(), null, IntegerArgumentType.getInteger(c, "radius"),
                                                IntegerArgumentType.getInteger(c, "seconds"), false)))))
                .then(literal("status").executes(context -> status(context.getSource())))
                .then(literal("cancel").executes(context -> cancel(context.getSource()))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> branch(String name, boolean structures) {
        return structures ? branch(name, Registries.STRUCTURE, true) : branch(name, Registries.BIOME, false);
    }

    private static <T> LiteralArgumentBuilder<CommandSourceStack> branch(
            String name, ResourceKey<Registry<T>> registry, boolean structures) {
        return literal(name).then(argument("id", ResourceOrTagKeyArgument.resourceOrTagKey(registry))
                .executes(context -> start(context.getSource(),
                        context.getArgument("id", ResourceOrTagKeyArgument.Result.class), DEFAULT_RADIUS, DEFAULT_SECONDS, structures))
                .then(argument("radius", IntegerArgumentType.integer(16, MAX_RADIUS))
                        .executes(context -> start(context.getSource(),
                                context.getArgument("id", ResourceOrTagKeyArgument.Result.class),
                                IntegerArgumentType.getInteger(context, "radius"), DEFAULT_SECONDS, structures))
                        .then(argument("seconds", IntegerArgumentType.integer(1, MAX_SECONDS))
                                .executes(context -> start(context.getSource(),
                                        context.getArgument("id", ResourceOrTagKeyArgument.Result.class),
                                        IntegerArgumentType.getInteger(context, "radius"),
                                        IntegerArgumentType.getInteger(context, "seconds"), structures)))));
    }

    private static <T> List<Holder<T>> resolve(ResourceOrTagKeyArgument.Result<?> target, Registry<T> registry) {
        var typed = target.cast(registry.key()).orElseThrow();
        return typed.unwrap().map(key -> registry.getHolder(key)
                        .map(holder -> List.<Holder<T>>of(holder)).orElse(List.of()),
                tag -> registry.getTag(tag).map(holders -> holders.stream().toList()).orElse(List.of()));
    }

    /** Call before provider shutdown. No interrupt or native future cancellation is safe here. */
    public static void stop(MinecraftServer server) {
        synchronized (JOBS) {
            Job job = JOBS.remove(server);
            if (job != null) { job.stopped = true; job.budget.cancel(); job.releaseTicket(); }
        }
    }

    private static int status(CommandSourceStack source) {
        Job job;
        synchronized (JOBS) { job = JOBS.get(source.getServer()); }
        if (job == null) tell(source, "[td-locate] IDLE 진행 중인 탐색이 없습니다.");
        else tell(source, "[td-locate] " + (job.budget.cancelled() ? "DRAINING 취소됨, 진행 중인 호출 정리 중" : "RUNNING " + job.phase)
                + " · " + job.counts());
        return job == null ? 0 : 1;
    }

    private static int cancel(CommandSourceStack source) {
        Job job;
        synchronized (JOBS) { job = JOBS.get(source.getServer()); }
        if (job == null) return status(source);
        job.budget.cancel();
        tell(source, "[td-locate] CANCELLED 탐색을 취소했습니다. 진행 중인 호출이 끝나면 새 탐색을 시작할 수 있습니다.");
        return 1;
    }

    private static int start(CommandSourceStack source, ResourceOrTagKeyArgument.Result<?> target, int radius, int seconds, boolean structures) {
        String id = target == null ? "현재 월드 바이옴 전체" : target.asPrintable();
        MinecraftServer server = source.getServer();
        synchronized (JOBS) {
            if (JOBS.containsKey(server)) {
                source.sendFailure(Component.literal("[td-locate] BUSY 이미 탐색 중입니다. /td-locate status 또는 cancel"));
                return 0;
            }
        }
        ServerLevel level = source.getLevel();
        var active = level.getChunkSource().getGenerator().getBiomeSource();
        var biomeSource = TerrainDiffusionBiomeSources.find(active);
        if (biomeSource == null || biomeSource.getClass() != TerrainDiffusionBiomeSource.class
                || (active != biomeSource && target != null) || (target == null && level != server.overworld())) {
            source.sendFailure(Component.literal("[td-locate] 이 차원은 빠른 탐색을 지원하지 않습니다. 기본 /locate를 사용하세요."));
            return 0;
        }
        try {
            BlockPos origin = BlockPos.containing(source.getPosition());
            Set<Holder<Biome>> accepted;
            Batch batch = null;
            List<PlacementTarget> placements = new ArrayList<>();
            ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
            if (structures) {
                var registry = source.registryAccess().registryOrThrow(Registries.STRUCTURE);
                var holders = resolve(target, registry);
                if (holders.isEmpty()) {
                    source.sendFailure(Component.literal("[td-locate] Missing structure or empty/missing tag: " + id)); return 0;
                }
                Set<Holder<Biome>> biomes = new HashSet<>();
                for (var holder : holders) {
                    boolean supported = false;
                    for (var placement : state.getPlacementsForStructure(holder)) {
                        if (placement instanceof RandomSpreadStructurePlacement random) {
                            placements.add(new PlacementTarget(holder, random)); supported = true;
                        }
                    }
                    if (supported) {
                        holder.value().biomes().forEach(biomes::add);
                        InstanceStructureCompatibility.addEligibleBiomes(biomeSource,
                                String.valueOf(registry.getKey(holder.value())), holder.value(), biomes);
                    }
                }
                if (placements.isEmpty()) {
                    source.sendFailure(Component.literal("[td-locate] No supported random-spread placements in this dimension: " + id
                            + ". Use /locate structure " + id)); return 0;
                }
                accepted = Set.copyOf(biomes);
            } else if (target == null) {
                var terrain = biomeSource.locatePalette(active);
                var stored = StoredBiomeSurvey.riverCandidates(source.registryAccess().registryOrThrow(Registries.BIOME));
                var eligible = new HashSet<>(terrain);
                eligible.addAll(stored);
                accepted = Set.copyOf(eligible);
                batch = new Batch(accepted, terrain);
            } else {
                var registry = source.registryAccess().registryOrThrow(Registries.BIOME);
                var holders = resolve(target, registry);
                if (holders.isEmpty()) {
                    source.sendFailure(Component.literal("[td-locate] Missing biome or empty/missing tag: " + id)); return 0;
                }
                accepted = Set.copyOf(holders.stream().filter(biomeSource.possibleBiomes()::contains).toList());
                if (accepted.isEmpty()) {
                    source.sendFailure(Component.literal("[td-locate] No biome in this target is generated by this source: " + id)); return 0;
                }
            }
            Job job = new Job(source, level, biomeSource, LocalTerrainProvider.getInstance(), origin,
                    radius, seconds, id, accepted, batch, structures, List.copyOf(placements), state);
            synchronized (JOBS) { JOBS.put(server, job); }
            Thread thread = new Thread(job::run, "td-fast-locate");
            thread.setDaemon(true);
            thread.start();
            if (batch != null) tell(source, "[td-locate] 현재 월드 바이옴 후보 " + accepted.size() + "종. 찾은 좌표를 누르면 이동 명령이 입력됩니다.");
            return 1;
        } catch (Exception failure) {
            LOG.warn("Could not start fast locate", failure);
            source.sendFailure(Component.literal("[td-locate] ERROR 탐색 준비에 실패했습니다. 서버 로그를 확인하세요."));
            return 0;
        }
    }

    private static void tell(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    private static void found(CommandSourceStack source, Match match, String requested, String counts) {
        source.sendSuccess(() -> Component.literal("[td-locate] FOUND " + match.matchedId() + " (" + requested + ") ")
                .append(coordinates(match)).append(Component.literal(" · " + match.semantics()
                        + " · 가장 가까운 결과 보장 없음 · " + counts)), false);
    }

    private static Component coordinates(Match match) {
        BlockPos pos = match.position();
        String coordinates = "[" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + "]";
        String teleport = "/tp @s " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
        return Component.literal(coordinates).withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, teleport)));
    }

    private static final class Batch {
        final Set<Holder<Biome>> pending; // Worker only, including ranking against the still-missing targets.
        final Set<Holder<Biome>> terrain;
        final Set<Holder<Biome>> discovered = new HashSet<>(); // worker; includes observations outside the forecast
        int extra; // server-thread count of such observations
        final Map<ResourceLocation, Match> confirmed = new TreeMap<>(); // Server thread only.
        SurveyCursor<Holder<Biome>, HeightmapData> cursor;
        boolean advanced;

        Batch(Set<Holder<Biome>> accepted, Set<Holder<Biome>> terrain) {
            this.pending = new HashSet<>(accepted);
            this.terrain = terrain;
        }

        void row(CommandSourceStack source, Match match) {
            var id = match.matchedId();
            source.sendSuccess(() -> Component.literal("[td-locate] FOUND " + id + " (")
                    .append(Component.translatableWithFallback(id.toLanguageKey("biome"), id.getPath()))
                    .append(") ").append(coordinates(match)).append(" · " + match.semantics()), false);
        }

        void confirm(CommandSourceStack source, Match match) {
            if (confirmed.putIfAbsent(match.matchedId(), match) == null) row(source, match);
        }

        void finish(CommandSourceStack source, Set<Holder<Biome>> accepted, String reason, String counts) {
            tell(source, "[td-locate] SUMMARY " + reason + " · " + counts + " · 좌표를 누르면 이동 명령이 입력됩니다.");
            confirmed.values().forEach(match -> row(source, match));
            var missing = accepted.stream().map(h -> h.unwrapKey().orElseThrow().location())
                    .filter(id -> !confirmed.containsKey(id)).sorted().toList();
            if (!missing.isEmpty()) tell(source, "[td-locate] 이번 탐색에서 못 찾은 후보 " + missing.size() + "종: " + missing
                    + " · 이 범위에 없다는 뜻은 아닙니다. 같은 위치와 반경으로 다시 실행하면 이어서 찾습니다.");
        }
    }

    private record PlacementTarget(Holder<Structure> structure, RandomSpreadStructurePlacement placement) { }
    private record PlacementGroup(RandomSpreadStructurePlacement placement, List<Holder<Structure>> structures) { }
    private record StructureCandidate(Point point, PlacementGroup group) { }
    private record Match(BlockPos position, ResourceLocation matchedId, String semantics) { }

    private static final class Job {
        final CommandSourceStack source;
        final MinecraftServer server;
        final ServerLevel level;
        final ServerChunkCache chunks;
        final TerrainDiffusionBiomeSource biomeSource;
        final BiomeSource active;
        final Climate.Sampler sampler;
        final int[] caveHeights;
        final java.nio.file.Path regionDirectory;
        final LinkedHashMap<ChunkPos, java.util.Optional<CompoundTag>> disk = new LinkedHashMap<>();
        final LocalTerrainProvider provider;
        final BlockPos origin;
        final Point center;
        final int radius, tileSize, scale;
        final int[] heights;
        final int highest;
        final boolean wantsCaves, useClimateHints, legacySampling;
        int pendingCaves; // Worker only. Once zero, the usual single-surface shortcut applies.
        final long terrainGeneration;
        final BiomeSamples<Holder<Biome>, HeightmapData> samples;
        final String id;
        final Set<Holder<Biome>> accepted;
        final Batch batch;
        final boolean searchingStructures;
        final List<Point> searchPatches;
        final ChunkGeneratorStructureState state;
        final List<PlacementGroup> placementGroups;
        final Map<PlacementGroup, Set<Point>> visitedRegions = new HashMap<>();
        final Map<Point, List<StructureCandidate>> structuresByPoint = new HashMap<>();
        final Set<Point> visitedTiles = new HashSet<>();
        Point warmTile;
        int warmColumns, exactChecks;
        boolean warmTileExhausted;
        final Set<Point> visitedStarts = new HashSet<>();
        final UUID playerId;
        final Budget budget;
        final long nativeReserve;
        volatile boolean stopped;
        volatile String phase = "광역 기후 후보 준비";
        // Server-thread owned. UNKNOWN tickets expire after one tick; remote async
        // structure generation needs its own ticket until verification/drain ends.
        ChunkPos heldTicket;

        void releaseTicket() {
            if (heldTicket != null) {
                chunks.removeRegionTicket(SEARCH_TICKET, heldTicket, TICKET_DISTANCE, heldTicket);
                heldTicket = null;
            }
        }

        Job(CommandSourceStack source, ServerLevel level, TerrainDiffusionBiomeSource biomeSource,
            LocalTerrainProvider provider, BlockPos origin, int radius, int seconds, String id,
            Set<Holder<Biome>> accepted, Batch batch, boolean searchingStructures,
            List<PlacementTarget> placements, ChunkGeneratorStructureState state) {
            this.source = source; this.server = source.getServer(); this.level = level;
            this.chunks = level.getChunkSource(); this.biomeSource = biomeSource; this.provider = provider;
            this.active = chunks.getGenerator().getBiomeSource(); this.sampler = chunks.randomState().sampler();
            this.regionDirectory = server.getWorldPath(LevelResource.ROOT).resolve("region");
            this.origin = origin; this.center = new Point(origin.getX(), origin.getZ());
            this.radius = radius; this.id = id; this.accepted = accepted; this.searchingStructures = searchingStructures;
            this.batch = batch;
            this.budget = new Budget(System::nanoTime, TimeUnit.SECONDS.toNanos(seconds));
            // Admission slack, not a shorter verification deadline. Already resident
            // tiles and in-flight results remain eligible until the actual deadline.
            this.nativeReserve = TimeUnit.MILLISECONDS.toNanos(Math.min(2000L, seconds * 125L));
            this.searchPatches = patches(center, radius); this.state = state;
            this.tileSize = LocalTerrainProvider.sampleTileSize(); this.scale = WorldScaleManager.getCurrentScale();
            this.heights = Mth.outFromOrigin(Mth.clamp(origin.getY(), level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 1),
                    level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 1, 32).map(y -> Math.floorDiv(y, 4) * 4).distinct().toArray();
            this.highest = java.util.Arrays.stream(heights).max().orElseThrow();
            int caveScale = biomeSource.underground() ? biomeSource.boundUndergroundScale() : 1;
            var caveBands = biomeSource.independentBiomes()
                    ? java.util.stream.IntStream.of(-40, 0, 24, -8, -56, -90, 64, -180, -320)
                    : java.util.stream.IntStream.of(-40, 0, 24, -8, -56, -90, 64);
            this.caveHeights = caveBands.map(y ->
                    Mth.clamp(63 + (y - 63) * Math.max(1, caveScale), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1) >> 2 << 2)
                    .distinct().toArray();
            this.wantsCaves = !searchingStructures && accepted.stream().anyMatch(biomeSource::fastLocateIsCave);
            if (batch != null && wantsCaves) pendingCaves = (int) accepted.stream().filter(biomeSource::fastLocateIsCave).count();
            // Coarse hints only describe the surface. A showcase always emits the same hint.
            this.useClimateHints = searchingStructures || (biomeSource.ecologyShowcase().isEmpty()
                    && !accepted.stream().allMatch(biomeSource::fastLocateIsCave));
            this.terrainGeneration = searchingStructures ? 0 : provider.terrainGeneration();
            this.legacySampling = LocalTerrainProvider.legacySampling();
            this.samples = searchingStructures ? null : biomeSource.locateSamples(active, provider, terrainGeneration, scale, legacySampling);
            if (batch != null) batch.cursor = new SurveyCursor<>(new SurveyKey(center, origin.getY(), radius, tileSize), samples.lastSurvey);
            this.playerId = source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
            // Village variants share one placement. Snapshot only the immutable grouping here;
            // enumerate coordinates lazily in bounded server tasks after the command returns.
            Map<RandomSpreadStructurePlacement, List<Holder<Structure>>> grouped = new LinkedHashMap<>();
            for (PlacementTarget target : placements)
                grouped.computeIfAbsent(target.placement(), ignored -> new ArrayList<>()).add(target.structure());
            this.placementGroups = grouped.entrySet().stream()
                    .map(entry -> new PlacementGroup(entry.getKey(), List.copyOf(entry.getValue()))).toList();
        }

        List<StructureCandidate> planStructures(Point patch, int extent, int remainingPatches) throws Exception {
            List<StructureCandidate> result = new ArrayList<>();
            int patchEnd = budget.regions() + regionAllowance(REGION_LIMIT - budget.regions(), remainingPatches);
            for (int groupIndex = 0; groupIndex < placementGroups.size(); groupIndex++) {
                if (!budget.live() || budget.regions() >= patchEnd) break;
                PlacementGroup group = placementGroups.get(groupIndex);
                int allowance = regionAllowance(patchEnd - budget.regions(), placementGroups.size() - groupIndex);
                Set<Point> seen = visitedRegions.computeIfAbsent(group, ignored -> new HashSet<>());
                List<Point> regions = placementRegions(patch, extent, center, radius, group.placement().spacing())
                        .stream().filter(region -> !seen.contains(region)).limit(allowance).toList();
                for (int first = 0; first < regions.size() && budget.live(); first += REGION_BATCH) {
                    List<Point> batch = regions.subList(first, Math.min(first + REGION_BATCH, regions.size()));
                    List<StructureCandidate> planned = main(() -> {
                        List<StructureCandidate> candidates = new ArrayList<>();
                        for (Point region : batch) {
                            if (!budget.takeRegion()) break;
                            seen.add(region);
                            ChunkPos chunk = group.placement().getPotentialStructureChunk(state.getLevelSeed(),
                                    region.x() * group.placement().spacing(), region.z() * group.placement().spacing());
                            Point point = new Point(chunk.getMinBlockX(), chunk.getMinBlockZ());
                            if (inside(point, center, radius)) candidates.add(new StructureCandidate(point, group));
                        }
                        return candidates;
                    });
                    for (StructureCandidate candidate : planned) {
                        structuresByPoint.computeIfAbsent(candidate.point(), ignored -> new ArrayList<>()).add(candidate);
                        result.add(candidate);
                    }
                    if (budget.regions() >= REGION_LIMIT) break;
                }
            }
            return result;
        }

        List<Point> probes(Point patch) {
            List<Point> result = new ArrayList<>();
            int step = Math.min(256, Math.max(4, radius / 4));
            for (int z : new int[]{-step, 0, step}) for (int x : new int[]{-step, 0, step}) {
                Point point = new Point(patch.x() + x, patch.z() + z).quart();
                if (inside(point, center, radius)) result.add(point);
            }
            return result;
        }

        String counts() { return (batch == null ? "" : "찾음 " + batch.confirmed.size() + "/" + (accepted.size() + batch.extra) + ", ")
                + "기후 " + budget.patches() + "/" + searchPatches.size() + ", 지형 " + budget.tiles() + "/" + TILE_LIMIT
                + (searchingStructures ? ", 구조물 시작 " + budget.starts() + "/" + START_LIMIT + ", 배치 영역 " + budget.regions() + "/" + REGION_LIMIT : ""); }

        /** All player/world liveness reads happen on the server. */
        boolean valid() {
            if (stopped || budget.cancelled()) return false;
            synchronized (JOBS) { if (JOBS.get(server) != this) return false; }
            if (server.getLevel(level.dimension()) != level || (!searchingStructures && !sameBiomeTerrain())) {
                budget.cancel(); return false;
            }
            if (playerId != null) {
                ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                if (player == null || player != source.getEntity() || player.serverLevel() != level) { budget.cancel(); return false; }
            }
            return true;
        }

        <T> T main(Callable<T> action) throws Exception {
            if (stopped || budget.cancelled()) throw new CancellationException();
            CompletableFuture<T> future = new CompletableFuture<>();
            server.execute(() -> {
                try {
                    if (!valid()) throw new CancellationException();
                    future.complete(action.call());
                }
                catch (Throwable failure) { future.completeExceptionally(failure); }
            });
            while (true) {
                try { return future.get(100, TimeUnit.MILLISECONDS); }
                catch (TimeoutException wait) { if (stopped || budget.cancelled()) throw new CancellationException(); }
                catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof CancellationException cancelled) throw cancelled;
                    throw failure;
                }
            }
        }

        void run() {
            try {
                Match match = provider.withBinding(() -> provider.withPriority(InferenceExecutor.Priority.BACKGROUND, () -> {
                    if (!searchingStructures) return locateBiomes();
                    for (int first = 0; first < searchPatches.size() && budget.live(); first += PATCH_BATCH) {
                        if (budget.starts() >= START_LIMIT) break;
                        int allowance = batchAllowance(START_LIMIT - budget.starts(), searchPatches.size() - first);
                        int end = Math.min(first + PATCH_BATCH, searchPatches.size());
                        Match result = structures(ranked(coarse(first, end), center, 16), allowance);
                        if (result != null) return result;
                    }
                    return null;
                }));
                main(() -> {
                    if (batch != null) {
                        batch.finish(source, accepted, batch.pending.isEmpty() ? "모든 후보를 찾았습니다."
                                : budget.live() ? "탐색 범위나 횟수 한도에 도달했습니다." : "탐색 시간이 끝났습니다.", counts());
                        if (batch.advanced || !batch.confirmed.isEmpty()) samples.lastSurvey = batch.cursor;
                    }
                    else if (match == null || !budget.live()) tell(source, "[td-locate] EXHAUSTED 탐색 예산/후보 내에서 검증된 결과를 찾지 못했습니다. 존재하지 않는다는 뜻은 아닙니다. " + counts());
                    else {
                        found(source, match, id, counts());
                    }
                    return null;
                });
            } catch (Exception failure) {
                if (!budget.cancelled() && !stopped) {
                    LOG.warn("Fast locate failed for {}", id, failure);
                    try { main(() -> { source.sendFailure(Component.literal("[td-locate] ERROR 탐색/검증에 실패했습니다. 서버 로그를 확인하세요.")); return null; }); }
                    catch (Exception ignored) { }
                }
            } finally {
                // Keep ownership until main-thread cleanup completes: a new job
                // must not share a chunk ticket that this job is about to remove.
                if (!stopped) server.execute(() -> {
                    releaseTicket();
                    synchronized (JOBS) { JOBS.remove(server, this); }
                });
            }
        }

        List<Candidate> coarse(int first, int end) throws Exception {
            return coarse(searchPatches.subList(first, end), first, null);
        }

        List<Candidate> coarse(List<Point> patches, int first, SurveyTiles<Holder<Biome>> survey) throws Exception {
            phase = "광역 기후 후보 준비";
            List<Candidate> candidates = new ArrayList<>();
            int sector = first;
            for (Point patch : patches) {
                if (!budget.takePatch()) break;
                if (!useClimateHints) {
                    var grid = probes(patch);
                    if (survey != null) survey.offer(grid.stream().map(p -> new ProbeHint<Holder<Biome>>(p, null)).toList());
                    else for (Point point : grid) candidates.add(new Candidate(point, 0, sector));
                    sector++;
                    continue;
                }
                int extent = Math.min(512, Math.max(16, radius / 2));
                List<StructureCandidate> localStructures = searchingStructures
                        ? planStructures(patch, extent, searchPatches.size() - sector) : List.of();
                if (searchingStructures && localStructures.isEmpty()) { sector++; continue; }
                if (!budget.live()) break;
                List<Point> points = searchingStructures ? List.of() : probes(patch);
                if (!searchingStructures && points.isEmpty()) { sector++; continue; }
                List<ProbeHint<Holder<Biome>>> labels = searchingStructures ? null : samples.hints(points);
                if (labels != null) {
                    addHints(candidates, labels, sector++, survey);
                    continue;
                }
                main(() -> null); // Recheck owner and terrain before a native read, not on a memory hit.
                if (!(batch == null ? budget.live() : budget.canAdmit(nativeReserve))) break;
                // The clipped 3x3 probe grid is row-major. Both climate readers provide
                // their own interpolation/slope halo outside the requested rectangle.
                int minX = searchingStructures ? patch.x() - extent : points.getFirst().x();
                int minZ = searchingStructures ? patch.z() - extent : points.getFirst().z();
                int maxX = (searchingStructures ? patch.x() + extent : points.getLast().x()) + 1;
                int maxZ = (searchingStructures ? patch.z() + extent : points.getLast().z()) + 1;
                BroadEcologyClimate climate = biomeSource.naturalBiomes()
                        ? LocalTerrainProvider.getBroadEcologyClimate(minX, minZ, maxX, maxZ, scale) : null;
                CoarseBiomeHints hints = climate == null
                        ? LocalTerrainProvider.getCoarseBiomeHints(minX, minZ, maxX, maxZ, scale) : null;
                if (!budget.live()) break;
                if (!searchingStructures) {
                    labels = new ArrayList<>(points.size());
                    for (Point point : points) labels.add(new ProbeHint<>(point,
                            biomeSource.fastLocateHint(point.x(), point.z(), climate, hints)));
                    samples.rememberHints(points, labels);
                    addHints(candidates, labels, sector, survey);
                } else {
                    for (StructureCandidate candidate : localStructures) {
                        // A region's start can fall beyond this climate patch. Keep it as an
                        // unranked fallback instead of borrowing an unrelated clamped biome.
                        Holder<Biome> hint = inside(candidate.point(), patch, extent)
                                ? biomeSource.fastLocateHint(candidate.point().x(), candidate.point().z(), climate, hints) : null;
                        candidates.add(new Candidate(candidate.point(), hint != null && accepted.contains(hint) ? 1 : 0, sector));
                    }
                }
                sector++;
            }
            return candidates;
        }

        Set<Holder<Biome>> targets() { return batch == null ? accepted : batch.pending; }

        void addHints(List<Candidate> out, List<ProbeHint<Holder<Biome>>> labels, int sector, SurveyTiles<Holder<Biome>> survey) {
            if (survey != null) { survey.offer(labels); return; }
            var targets = targets();
            for (var hint : labels) out.add(new Candidate(hint.point(),
                    hint.biome() != null && targets.contains(hint.biome()) ? 1 : 0, sector));
        }

        Match locateBiomes() throws Exception {
            if (!budget.live()) return null;
            if (batch != null) surveyStored();
            if (batch != null && batch.discovered.containsAll(batch.terrain)) return null;
            Match known = knownBiome();
            if (known != null || !budget.live()) return known;
            if (batch != null) return surveyBiomes();

            int count = Math.ceilDiv(searchPatches.size(), PATCH_BATCH);
            boolean spread = radius > 2048 && count > 1;
            var plan = new BiomeTilePlan(tileSize, count);
            List<List<Candidate>> batches = new ArrayList<>(java.util.Collections.nCopies(count, List.of()));
            List<Integer> order = spread ? distanceBatches(count) : java.util.stream.IntStream.range(0, count).boxed().toList();
            for (int batch : order) {
                if (!budget.live()) return null;
                int first = batch * PATCH_BATCH, end = Math.min(first + PATCH_BATCH, searchPatches.size());
                List<Candidate> candidates;
                if (batch == 0 && useClimateHints) {
                    candidates = coarse(0, 1);
                    var central = ranked(candidates, center, tileSize);
                    if (!central.isEmpty() && guaranteedFirst(central.getFirst(), center, searchPatches.subList(1, end).stream()
                            .flatMap(patch -> probes(patch).stream()))) {
                        Match result = biomes(List.of(central.getFirst()));
                        if (result != null || !budget.live()) return result;
                    }
                    candidates.addAll(coarse(1, end));
                } else {
                    candidates = coarse(first, end);
                }
                List<Candidate> ranked = ranked(candidates, center, tileSize);
                batches.set(batch, ranked);
                Match result = biomes(spread ? plan.preview(ranked) : plan.reserve(ranked, searchPatches.size() - first));
                if (result != null) return result;
            }
            if (spread) {
                for (int batch = 0; batch < count && budget.live(); batch++) {
                    Match result = biomes(plan.reserve(batches.get(batch), searchPatches.size() - batch * PATCH_BATCH));
                    if (result != null) return result;
                }
            }
            return null;
        }

        java.util.Optional<CompoundTag> saved(ChunkPos cp) throws Exception {
            var cached = disk.get(cp);
            if (cached != null) return cached;
            var region = regionDirectory.resolve("r." + cp.getRegionX() + "." + cp.getRegionZ() + ".mca");
            var tag = java.nio.file.Files.isRegularFile(region) ? chunks.chunkMap.read(cp).get() : java.util.Optional.<CompoundTag>empty();
            if (disk.size() >= 4) disk.pollFirstEntry();
            disk.put(cp, tag);
            return tag;
        }

        void surveyStored() throws Exception {
            var originChunk = new ChunkPos(origin);
            var choices = new java.util.LinkedHashSet<ChunkPos>();
            // Prioritize last run's witnesses (including chunks no longer loaded). Then look
            // near the player even when these FULL chunks have never been flushed to disk.
            for (var prior : batch.cursor.stored.values()) choices.add(new ChunkPos(prior.point().x() >> 4, prior.point().z() >> 4));
            var nearby = main(() -> {
                var loaded = new ArrayList<ChunkPos>();
                for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
                    var cp = new ChunkPos(originChunk.x + dx, originChunk.z + dz);
                    if (chunks.getChunkNow(cp.x, cp.z) != null) loaded.add(cp);
                }
                return loaded;
            });
            choices.addAll(nearby);
            choices.addAll(StoredBiomeSurvey.candidates(regionDirectory, center.x(), center.z(), radius,
                    batch.cursor.storedRound++, stagedHabitatSurvey(habitatCell()), budget::live));
            batch.advanced = true;
            var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
            for (var cp : choices) {
                if (!budget.live()) break;
                var fromDisk = saved(cp).map(t -> StoredBiomeSurvey.read(t, cp, center.x(), center.z(), radius,
                        level.getMinBuildHeight(), level.getMaxBuildHeight())).orElse(Map.of());
                var rows = main(() -> {
                    Map<Holder<Biome>, BlockPos> result = new LinkedHashMap<>();
                    var chunk = chunks.getChunkNow(cp.x, cp.z);
                    if (chunk == null) fromDisk.forEach((id, pos) -> registry.getHolder(ResourceKey.create(Registries.BIOME, id))
                            .ifPresent(h -> result.put(h, pos)));
                    else for (int y = level.getMinBuildHeight(); y < level.getMaxBuildHeight(); y += 4) {
                        for (int z = cp.getMinBlockZ(); z <= cp.getMaxBlockZ(); z += 4) for (int x = cp.getMinBlockX(); x <= cp.getMaxBlockX(); x += 4) {
                            if (Math.abs(x-center.x()) > radius || Math.abs(z-center.z()) > radius) continue;
                            var h = chunk.getNoiseBiome(x >> 2, y >> 2, z >> 2);
                            if (!result.containsKey(h)) result.put(h, new BlockPos(x,y,z));
                        }
                    }
                    if (!budget.live()) return Map.<Holder<Biome>, BlockPos>of();
                    result.forEach((h,pos) -> confirm(h, storedMatch(pos,h)));
                    return result;
                });
                rows.forEach((h,pos) -> rememberStored(h, pos));
            }
        }

        Match storedMatch(BlockPos pos, Holder<Biome> h) {
            return new Match(pos, h.unwrapKey().orElseThrow().location(), "생성된 청크에서 확인");
        }

        void rememberStored(Holder<Biome> h, BlockPos pos) {
            removePending(h);
            batch.cursor.stored.put(h, new StoredPoint(new Point(pos.getX(), pos.getZ()), pos.getY()));
        }

        int habitatCell() {
            return 32 * com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig.latentCompression() * scale;
        }

        private static final int INNER_HABITAT_RADIUS = 65536;

        boolean stagedHabitatSurvey(int cell) {
            return scale == 6 && radius > INNER_HABITAT_RADIUS && !NaturalLocateSurvey.fits(radius, cell)
                    && NaturalLocateSurvey.fits(INNER_HABITAT_RADIUS, cell)
                    && Math.ceilDiv(2L * radius + 1, cell) <= 171;
        }

        Match surveyBiomes() throws Exception {
            if (biomeSource.naturalBiomes()) {
                int cell = habitatCell();
                boolean staged = stagedHabitatSurvey(cell);
                if (staged || NaturalLocateSurvey.fits(radius, cell)) {
                    Match complete = surveyHabitats(cell, staged);
                    if (complete != null || !budget.canAdmit(nativeReserve)) return complete;
                    // The sparse broad fallback only labels land here. Once the targeted
                    // cold-water pass drains, don't spend the rest of the deadline trying
                    // to predict ocean (or post-generation rivers) with these land labels.
                    if (batch.terrain.stream().filter(batch.pending::contains).allMatch(biomeSource.locateFrozenOcean()::equals)) return null;
                }
            }
            var pool = new SurveyTiles<Holder<Biome>>(tileSize, center, warmTileExhausted ? warmTile : null);
            var order = surveyOrder(searchPatches, center);
            for (int i = 0; i < order.size(); i++) {
                if (!budget.canAdmit(nativeReserve) || budget.tiles() >= TILE_LIMIT) return null;
                var cursor = batch.cursor;
                Point patch = surveyPatch(searchPatches, order, cursor.key, cursor.next);
                coarse(List.of(patch), i, pool);
                if (!budget.live()) return null; // admission alone does not complete a patch
                long surveyed = ++cursor.next; // preserve the explore/retry cadence even on very short calls
                batch.advanced = true;
                // Immediate first try for a newly predicted species. Usually scout another
                // patch instead of retrying a miss next door. Periodically admit a retry
                // or explore a habitat without a positive forecast, even if positives remain.
                SurveyPass pass = surveyed % 8 == 0 ? SurveyPass.EXPLORE
                        : surveyed % 4 == 0 ? SurveyPass.RETRY : SurveyPass.FIRST_LOOK;
                if (!useClimateHints && surveyed == 1) pass = SurveyPass.EXPLORE;
                Point tile = pool.take(batch.pending, pass);
                if (tile != null) {
                    Match match = biomes(List.of(new Candidate(tile, 0, i)));
                    if (match != null) return match;
                }
            }
            // Don't discard ambiguous, unhinted, or previously missed candidates. Drain
            // the same pool under the original shared cap, still consulting live targets.
            while (budget.live() && budget.tiles() < TILE_LIMIT) {
                Point tile = pool.take(batch.pending, budget.tiles() % 5 == 4 ? SurveyPass.EXPLORE : SurveyPass.DRAIN);
                if (tile == null) break;
                Match match = biomes(List.of(new Candidate(tile, 0, 0)));
                if (match != null) return match;
            }
            return null;
        }

        /** A short first look can produce verified rows before the outlying coarse windows
         * have run. It does not replace the original full-rectangle or sparse survey. */
        Match surveyHabitats(int cell, boolean staged) throws Exception {
            var unresolved = new HashSet<>(batch.terrain);
            unresolved.retainAll(batch.pending);
            var frozen = biomeSource.locateFrozenOcean();
            int localRadius = Math.max(2048, 2 * cell);
            if (scale == 6 && batch.cursor.overview(CoarseOverview.class) == null && radius >= 4 * localRadius && unresolved.size() > 1) {
                var local = new HashSet<>(unresolved);
                local.remove(frozen);
                Match early = surveyOverview(cell, localRadius, local, 1, false, 0, nativeReserve, 0);
                if (early != null || !budget.canAdmit(nativeReserve)) return early;
                unresolved.retainAll(batch.pending);
            }
            if (!staged) return surveyOverview(cell, radius, unresolved, 128, true, 0, nativeReserve, 4);

            // Preserve the proven near pass, but move a frozen-only tail out to the
            // new area. Don't let other lingering misses spend the whole clock here.
            int inner = INNER_HABITAT_RADIUS;
            long innerReserve = 5 * nativeReserve;
            if (unresolved.stream().anyMatch(h -> !h.equals(frozen))) {
                Match near = surveyOverview(cell, inner, unresolved, 128, true, 0, innerReserve, 0);
                if (near != null || !budget.canAdmit(nativeReserve)) return near;
                unresolved.retainAll(batch.pending);
            }
            // Cache only the proven inner rectangle. On a frozen-only repeat the
            // outer atlas needs just signed elevation and the sea-level lapse field.
            return surveyOverview(cell, radius, unresolved, 128, false, inner, nativeReserve, 8);
        }

        Match surveyOverview(int cell, int reach, Set<Holder<Biome>> unresolved, int trialLimit,
                             boolean primary, int excludeInner, long reserve, int frozenLimit) throws Exception {
            if (unresolved.isEmpty()) return null;
            var frozen = biomeSource.locateFrozenOcean();
            long start = System.nanoTime();
            CoarseOverview overview = primary ? batch.cursor.overview(CoarseOverview.class) : null;
            if (overview == null) {
                main(() -> null);
                if (!budget.canAdmit(reserve) || !budget.takePatch()) return null;
                // At scale six retain the primary field for subsequent rounds,
                // not native tiles, scores, or any conclusion about a missing biome.
                boolean retain = scale == 6 && primary;
                overview = provider.locateOverview(center.x() - reach, center.z() - reach,
                        center.x() + reach + 1, center.z() + reach + 1, scale,
                        (unresolved.contains(frozen) || retain) ? NaturalLocateSurvey.LAPSE_HALO : 0,
                        retain || unresolved.size() != 1 || !unresolved.contains(frozen));
                if (!budget.live()) return null;
                if (retain) batch.cursor.rememberOverview(overview);
            }
            var atlas = new NaturalLocateSurvey(biomeSource, unresolved, caveHeights, overview.climate(), overview.raw(),
                    overview.column(), overview.row(), overview.width(), overview.height(), cell, center, reach, tileSize,
                    primary || excludeInner != 0 ? batch.cursor.overviewRound++ : 0, excludeInner,
                    () -> budget.canAdmit(reserve));
            batch.advanced = true;
            long planned = System.nanoTime();
            int before = batch.pending.size(), trials = 0, misses = 0, frozenOnlyTries = 0;
            try {
                while (budget.canAdmit(reserve) && trials < trialLimit && misses < 24 && budget.tiles() < TILE_LIMIT) {
                    boolean frozenOnly = batch.pending.contains(frozen) && unresolved.stream().filter(batch.pending::contains).allMatch(frozen::equals);
                    if (frozenOnly && frozenOnlyTries >= frozenLimit) break;
                    var plan = atlas.take(batch.pending, visitedTiles, frozenOnly && (frozenOnlyTries & 1) != 0);
                    if (plan == null) break;
                    if (frozenOnly) frozenOnlyTries++;
                    Point tile = plan.tile();
                    if ((primary || excludeInner != 0) && (plan.shore() != 0 || plan.frozen()) && budget.takePatch()) {
                        main(() -> null);
                        if (!budget.canAdmit(reserve)) break;
                        tile = atlas.refineMarine(plan, scale, center, reach, tileSize, visitedTiles);
                    }
                    if (!budget.canAdmit(reserve)) break;
                    int left = batch.pending.size();
                    trials++;
                    Match match = biomes(List.of(new Candidate(tile, 0, 0)));
                    if (match != null) return match;
                    if (!budget.canAdmit(nativeReserve)) break;
                    misses = left == batch.pending.size() ? misses + 1 : 0;
                }
                return null; // Keep the existing sparse/exploration survey for unhinted targets.
            } finally {
                LOG.info("TD locate habitat survey radius {}: overview={} ms, exact phase={} ms, {} trials, {} new IDs, {} pending; frozen-only trials={}, minima: {}", reach,
                        TimeUnit.NANOSECONDS.toMillis(planned - start), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - planned),
                        trials, before - batch.pending.size(), batch.pending.size(), frozenOnlyTries, atlas.coldWaterMinima());
            }
        }

        boolean sameBiomeTerrain() {
            return provider == LocalTerrainProvider.peekInstance() && provider.terrainGeneration() == terrainGeneration
                    && scale == WorldScaleManager.getCurrentScale() && legacySampling == LocalTerrainProvider.legacySampling()
                    && tileSize == LocalTerrainProvider.sampleTileSize()
                    && active == chunks.getGenerator().getBiomeSource();
        }

        Match knownBiome() throws Exception {
            if (batch != null) {
                // Recheck saved columns against the active source and existing chunk palettes.
                // Regional observations may be evicted or be just outside this radius.
                // Recheck this geometry's previously published rows first, at their exact Y.
                var columns = new java.util.LinkedHashSet<>(batch.cursor.rows.values());
                columns.addAll(samples.nearestEach(batch.pending, center, radius));
                for (var saved : columns) {
                    if (!budget.live()) break;
                    var p = saved.point();
                    var actual = noise(p, saved.y(), p, saved.column());
                    if (mayCollect(actual)) {
                        Match last = verified(p, saved.y(), actual, p, saved.column());
                        if (last != null) return last;
                    }
                }
            }
            BiomeSample<HeightmapData> prior = batch == null ? samples.nearest(accepted, center, radius) : null;
            if (prior != null && budget.live()) {
                Point p = prior.point();
                // The earlier observation may be the lookahead at the top of the world.
                // Prefer the new visitor's usual Y order, then recheck the recorded Y in
                // case the new 32-block spacing skipped a narrow cave layer.
                Match nearHeight = scanColumn(p, p, prior.column(), new HashSet<>());
                if (nearHeight != null || !budget.live()) return nearHeight;
                Holder<Biome> actual = biomeSource.fastLocateBiome(p.x(), prior.y(), p.z(), p.x(), p.z(), prior.column());
                if (accepted.contains(actual)) return biomeMatch(p, prior.y(), actual);
            }
            Point p = center.quart();
            if (!budget.live()) return null;
            warmTile = p.tile(tileSize);
            HeightmapData data = provider.peekBiomeTile(warmTile.x(), warmTile.z());
            if (data == null) return null;
            Match here = scanColumn(p, warmTile, data, new HashSet<>());
            return here != null ? here : scanTile(warmTile, data, true);
        }

        Match biomeMatch(Point p, int y, Holder<Biome> actual) {
            return new Match(new BlockPos(p.x(), y, p.z()), actual.unwrapKey().orElseThrow().location(),
                    "바이옴 소스의 정확한 quart 표본 (저장 청크/F3 경계와 다를 수 있음)");
        }

        Holder<Biome> exact(Point p, int y, Point tile, HeightmapData data, Set<Holder<Biome>> seenInTile) {
            exactChecks++;
            Holder<Biome> actual = noise(p, y, tile, data);
            if (seenInTile.add(actual))
                samples.remember(actual, p, y, () -> data.width == 1 && data.height == 1
                        ? data : data.column(p.x() - tile.x(), p.z() - tile.z()));
            return actual;
        }

        Holder<Biome> noise(Point p, int y, Point tile, HeightmapData data) {
            return active == biomeSource ? biomeSource.fastLocateBiome(p.x(), y, p.z(), tile.x(), tile.z(), data)
                    : active.getNoiseBiome(p.x() >> 2, y >> 2, p.z() >> 2, sampler);
        }

        boolean mayCollect(Holder<Biome> actual) { return !batch.discovered.contains(actual); }

        void confirm(Holder<Biome> actual, Match match) {
            if (!accepted.contains(actual) && !batch.confirmed.containsKey(match.matchedId())) batch.extra++;
            batch.confirm(source, match);
        }

        void removePending(Holder<Biome> actual) {
            batch.discovered.add(actual);
            if (batch.pending.remove(actual) && biomeSource.fastLocateIsCave(actual)) pendingCaves--;
        }

        /** Non-null stops the shared scan only on a single hit or the very last batch hit. */
        Match verified(Point p, int y, Holder<Biome> actual, Point tile, HeightmapData data) throws Exception {
            Match match = biomeMatch(p, y, actual);
            if (batch == null) return match;
            var cp = new ChunkPos(p.x() >> 4, p.z() >> 4);
            var diskId = saved(cp).filter(t -> "minecraft:full".equals(t.getString("Status")));
            var savedIds = diskId.map(t -> StoredBiomeSurvey.read(t, cp, p.x(), p.z(), 0, y, y+1));
            var witness = main(() -> {
                if (!budget.live()) return null;
                var chunk = chunks.getChunkNow(cp.x, cp.z);
                if (chunk == null && savedIds.isEmpty()) {
                    confirm(actual, match);
                    return match;
                }
                var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
                var stored = chunk != null ? chunk.getNoiseBiome(p.x() >> 2, y >> 2, p.z() >> 2)
                        : savedIds.get().keySet().stream().findFirst().flatMap(id -> registry.getHolder(ResourceKey.create(Registries.BIOME,id))).orElse(null);
                if (stored == null) return null;
                var result = storedMatch(match.position(), stored);
                confirm(stored, result);
                return result;
            });
            if (witness == match) {
                batch.cursor.rows.put(actual, new BiomeSample<>(p, y, data.column(p.x() - tile.x(), p.z() - tile.z())));
                removePending(actual);
            } else if (witness != null) {
                var key = ResourceKey.create(Registries.BIOME, witness.matchedId());
                rememberStored(level.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(key), witness.position());
            }
            return witness != null && batch.discovered.containsAll(batch.terrain) ? witness : null;
        }

        Match scanColumn(Point p, Point tile, HeightmapData data, Set<Holder<Biome>> seenInTile) throws Exception {
            if (batch != null) {
                // Dense quart coverage for narrow beaches/wetlands, sparse 3D probes for
                // the 96-cell cave Voronoi (scaled in deep profiles). Don't search hundreds
                // of identical cave samples at every surface quart of a tall scale-6 tile.
                int boundary = biomeSource.terrainBoundaryY(data.heightmap[p.z()-tile.z()][p.x()-tile.x()]);
                int top = Mth.clamp(Math.max(level.getSeaLevel(), boundary) + 3,
                        level.getMinBuildHeight(), level.getMaxBuildHeight()-1) >> 2 << 2;
                var surface = exact(p, top, tile, data, seenInTile);
                if (mayCollect(surface)) {
                    Match complete = verified(p, top, surface, tile, data);
                    if (complete != null) return complete;
                }
                int stride = Math.min(tileSize, 32) - 1;
                if ((pendingCaves == 0 && active == biomeSource) || (p.x() & stride) != 0 || (p.z() & stride) != 0) return null;
                int[] probes = active == biomeSource ? caveHeights : heights;
                // The first dry cave habitat on a high mountain can sit above every fixed Y band.
                int roof = (boundary - 29) & ~3;
                int first = biomeSource.independentBiomes() && roof >= level.getMinBuildHeight()
                        && roof < level.getMaxBuildHeight() ? -1 : 0;
                for (int index = first; index < probes.length; index++) {
                    int y = index < 0 ? roof : probes[index];
                    if (!budget.live()) break;
                    var actual = exact(p, y, tile, data, seenInTile);
                    if (mayCollect(actual)) {
                        Match complete = verified(p, y, actual, tile, data);
                        if (complete != null) return complete;
                    }
                }
                return null;
            }
            var match = findBiomeHeight(heights, highest, batch == null && wantsCaves, biomeSource::fastLocateIsCave,
                    targets(), y -> exact(p, y, tile, data, seenInTile));
            return match == null ? null : verified(p, match.y(), match.biome(), tile, data);
        }

        Match biomes(List<Candidate> candidates) throws Exception {
            phase = "정확한 지형 타일/Y 바이옴 검증";
            List<Candidate> unseen = candidates.stream().filter(c -> !visitedTiles.contains(c.point().tile(tileSize))).toList();
            return findVerified(unseen, budget, candidate -> {
                Point tile = candidate.point().tile(tileSize);
                visitedTiles.add(tile);
                if (warmTileExhausted && tile.equals(warmTile)) return null;
                main(() -> null);
                if (!budget.live()) return null;
                var data = batch != null ? provider.peekBiomeTile(tile.x(), tile.z()) : null;
                if (data == null && (batch == null || budget.canAdmit(nativeReserve)))
                    data = provider.fetchBiomeHeightmap(tile.z(), tile.x(), tile.z() + tileSize, tile.x() + tileSize);
                return data == null ? null : scanTile(tile, data, false);
            });
        }

        Match scanTile(Point tile, HeightmapData data, boolean warm) throws Exception {
            Set<Holder<Biome>> seenInTile = new HashSet<>();
            int skip = !warm && tile.equals(warmTile) ? warmColumns : 0;
            int startChecks = exactChecks;
            int minX = Math.max(tile.x(), Math.ceilDiv(center.x() - radius, 4) * 4);
            int minZ = Math.max(tile.z(), Math.ceilDiv(center.z() - radius, 4) * 4);
            int maxX = Math.min(tile.x() + tileSize - 1, center.x() + radius);
            int maxZ = Math.min(tile.z() + tileSize - 1, center.z() + radius);
            for (int z = minZ; z <= maxZ; z += 4) {
                for (int x = minX; x <= maxX; x += 4) {
                    if (skip > 0) { skip--; continue; }
                    if (!budget.live()) return null;
                    // Inspect at most 8192 warm Y samples plus the last column. A later
                    // normal visit resumes at the next quart and can search the whole tile.
                    if (warm && exactChecks - startChecks >= 8192) return null;
                    if (warm) warmColumns++;
                    Match match = scanColumn(new Point(x, z), tile, data, seenInTile);
                    if (match != null) return match;
                }
            }
            if (warm) warmTileExhausted = true;
            return null;
        }

        Match structures(List<Candidate> candidates, int allowance) throws Exception {
            phase = "구조물 배치 및 실제 시작 검증";
            int batchEnd = budget.starts() + allowance;
            for (Candidate candidate : candidates) {
                if (!budget.live() || budget.starts() >= batchEnd) break;
                if (visitedStarts.contains(candidate.point())) continue;
                StructureCandidate chosen = main(() -> {
                    for (StructureCandidate option : structuresByPoint.get(candidate.point()))
                        if (option.group().placement().isStructureChunk(state, option.point().x() >> 4, option.point().z() >> 4)) return option;
                    return null;
                });
                if (chosen == null) continue;
                if (!budget.takeStart()) break;
                visitedStarts.add(candidate.point());
                main(() -> {
                    releaseTicket();
                    if (!budget.live()) throw new CancellationException();
                    heldTicket = new ChunkPos(chosen.point().x() >> 4, chosen.point().z() >> 4);
                    chunks.addRegionTicket(SEARCH_TICKET, heldTicket, TICKET_DISTANCE, heldTicket);
                    return null;
                });
                // This public method explicitly bridges off-thread callers to the chunk processor.
                // Calling it ON the server would managedBlock; never do that here.
                var future = chunks.getChunkFuture(chosen.point().x() >> 4, chosen.point().z() >> 4, ChunkStatus.STRUCTURE_STARTS, true);
                while (!future.isDone()) {
                    try { future.get(100, TimeUnit.MILLISECONDS); }
                    catch (TimeoutException wait) {
                        if (stopped) throw new CancellationException();
                        // Keep the job slot while an admitted chunk request drains. No more admissions.
                        if (budget.live()) {
                            try { main(() -> null); }
                            catch (CancellationException cancelled) {
                                if (stopped) throw cancelled;
                                // Owner left or cancelled: drain this admitted request before releasing the slot.
                            }
                        }
                    }
                }
                if (!budget.live()) return null;
                Match match = main(() -> {
                    var chunk = future.join().orElse(null);
                    if (chunk == null) throw new IllegalStateException("Structure-start chunk unavailable: " + future.join().getError());
                    // Planning is incremental, so inspect every requested variant in this exact
                    // chunk, including variants whose region would be encountered in a later patch.
                    for (PlacementGroup group : placementGroups) {
                        boolean placementChecked = false;
                        for (Holder<Structure> structure : group.structures()) {
                            var start = chunk.getStartForStructure(structure.value());
                            if (start == null || !start.isValid()) continue;
                            if (!placementChecked && !group.placement().isStructureChunk(state,
                                    candidate.point().x() >> 4, candidate.point().z() >> 4)) break;
                            placementChecked = true;
                            BlockPos pos = group.placement().getLocatePos(start.getChunkPos());
                            if (!inside(new Point(pos.getX(), pos.getZ()), center, radius)) continue;
                            return new Match(pos, structure.unwrapKey().orElseThrow().location(),
                                    "STRUCTURE_STARTS의 유효한 실제 구조물 시작 확인");
                        }
                    }
                    return null;
                });
                if (match != null) return match;
            }
            return null;
        }
    }
    private FastLocateCommand() { }
}
