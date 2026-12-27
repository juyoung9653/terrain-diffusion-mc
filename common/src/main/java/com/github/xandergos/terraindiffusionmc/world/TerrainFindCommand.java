package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.TerrainFindSurvey.Hit;
import com.github.xandergos.terraindiffusionmc.world.geology.UndergroundGeneration;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceLakes;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static com.github.xandergos.terraindiffusionmc.world.TerrainFindSearch.*;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** Operator searches for natural profile 3. Biomes and structures remain on /td-locate. */
public final class TerrainFindCommand {
    public record Result(String kind, int x, int y, int z, int distance, String evidence) {}
    private record LocalResult(Result hit, int scale) {}
    private static final Map<MinecraftServer, Job> JOBS = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, Result> LAST = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, LocalResult> LOCAL = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, Long> STARTS = new ConcurrentHashMap<>();

    private TerrainFindCommand() {}

    public static Result last(MinecraftServer server) { return LAST.get(server); }

    /** A local browser cannot authenticate a remote player or console operator. */
    static Result forExplorer(MinecraftServer server, int scale) {
        var result = LOCAL.get(server);
        return result != null && result.scale == scale ? result.hit : null;
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = literal("td-find").requires(source -> source.hasPermission(2))
                .executes(c -> tell(c.getSource(), "help"))
                .then(literal("status").executes(c -> status(c.getSource(), false)))
                .then(literal("cancel").executes(c -> status(c.getSource(), true)));
        for (Kind kind : Kind.values()) root.then(literal(kind.key())
                .executes(c -> start(c.getSource(), kind, 4096))
                .then(argument("radius", IntegerArgumentType.integer(64, 16384))
                        .executes(c -> start(c.getSource(), kind, IntegerArgumentType.getInteger(c, "radius")))));
        dispatcher.register(root);
    }

    /** Leave an active native call to finish on its own lane. It can no longer publish. */
    public static void stop(MinecraftServer server) {
        Job job = JOBS.remove(server);
        if (job != null) job.cancelled = true;
        STARTS.remove(server);
        LAST.remove(server);
        LOCAL.remove(server);
    }

    private static MutableComponent message(String key, Object... args) {
        return Component.translatable("terrain-diffusion-mc.find." + key, args);
    }

    private static int tell(CommandSourceStack source, String key, Object... args) {
        source.sendSuccess(() -> Component.literal("[td-find] ").append(message(key, args)), false);
        return 1;
    }

    private static int reject(CommandSourceStack source, String key) {
        source.sendFailure(Component.literal("[td-find] ").append(message(key)));
        return 0;
    }

    private static int status(CommandSourceStack source, boolean cancel) {
        var job = JOBS.get(source.getServer());
        if (job == null) return tell(source, "idle");
        if (job.source.getEntity() != source.getEntity() && !(source.getEntity() == null && source.hasPermission(4)))
            return reject(source, "busy");
        if (cancel) job.cancelled = true;
        if (job.cancelled) return tell(source, "cancel");
        return tell(source, "status", message(job.kind.key()), job.survey.sampled, job.survey.requests);
    }

    private static int start(CommandSourceStack source, Kind kind, int radius) {
        var server = source.getServer();
        var level = source.getLevel();
        if (JOBS.containsKey(server)) return reject(source, "busy");
        long now = System.nanoTime();
        Long previous = STARTS.get(server);
        if (previous != null && now - previous < TimeUnit.SECONDS.toNanos(3)) return reject(source, "cooldown");
        var generator = level.getChunkSource().getGenerator();
        var biome = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        if (level != server.overworld() || !Realism.enabled(generator) || biome == null || !biome.ecologyShowcase().isEmpty())
            return reject(source, "unsupported");
        var provider = LocalTerrainProvider.peekInstance();
        // Never start or await model initialization on the server thread.
        if (provider == null || kind != Kind.LAKE && TerrainDiffusionConfig.tileSize() > 1024)
            return reject(source, "unavailable");
        var origin = BlockPos.containing(source.getPosition());
        var border = level.getWorldBorder();
        Area area = new Area(origin.getX(), origin.getZ(), radius,
                (int) Math.ceil(border.getMinX()), (int) Math.floor(border.getMaxX()) - 1,
                (int) Math.ceil(border.getMinZ()), (int) Math.floor(border.getMaxZ()) - 1);
        if (!area.contains(origin.getX(), origin.getZ())) return reject(source, "outside");
        var lakes = kind == Kind.LAKE ? SurfaceRiverService.knownLakes(level) : List.<SurfaceLakes.Lake>of();
        Job job = new Job(source, kind, provider, area, biome.underground() ? biome.undergroundProfileVersion() : 1, lakes);
        if (JOBS.putIfAbsent(server, job) != null) return reject(source, "busy");
        STARTS.put(server, now);
        var worker = new Thread(job::run, "td-find");
        worker.setDaemon(true);
        worker.start();
        return tell(source, "start", message(kind.key()), radius);
    }

    private static final class Job {
        final CommandSourceStack source;
        final ServerLevel level;
        final MinecraftServer server;
        final UUID player;
        final LocalTerrainProvider provider;
        final Kind kind;
        final Area area;
        final int scale;
        final long generation;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        final TerrainFindSurvey survey;
        final List<SurfaceLakes.Lake> lakes;
        volatile boolean cancelled;

        Job(CommandSourceStack source, Kind kind, LocalTerrainProvider provider, Area area, int profile,
            List<SurfaceLakes.Lake> lakes) {
            this.source = source;
            this.kind = kind;
            this.provider = provider;
            this.area = area;
            this.lakes = lakes;
            generation = provider.terrainGeneration();
            scale = WorldScaleManager.getCurrentScale();
            server = source.getServer();
            level = source.getLevel();
            player = source.getEntity() instanceof ServerPlayer p ? p.getUUID() : null;
            survey = new TerrainFindSurvey(kind, area, level.getSeed(), scale, level.getMinBuildHeight(),
                    level.getMaxBuildHeight(), profile, provider, this::live);
        }

        boolean sameTerrain() {
            return provider == LocalTerrainProvider.peekInstance() && scale == WorldScaleManager.getCurrentScale()
                    && generation == provider.terrainGeneration();
        }

        boolean live() {
            return !cancelled && JOBS.get(server) == this && System.nanoTime() - deadline < 0 && sameTerrain();
        }

        void run() {
            List<Hit> hits;
            try {
                hits = survey.search(lakes);
            } catch (Exception failure) {
                if (!cancelled) LoggerFactory.getLogger(TerrainFindCommand.class).warn("Terrain search failed", failure);
                hits = null;
            }
            List<Hit> done = hits;
            if (JOBS.get(server) == this) server.execute(() -> finish(done));
        }

        /** All liveness and block reads are on the server, with at most sixteen shortlisted columns. */
        void finish(List<Hit> hits) {
            if (!JOBS.remove(server, this) || cancelled || server.overworld() != level) return;
            if (player != null && (server.getPlayerList().getPlayer(player) != source.getEntity()
                    || source.getEntity().level() != level)) return;
            if (hits == null || !sameTerrain()) {
                reject(source, "failed");
                return;
            }
            Result forecast = null;
            int surface = 0;
            for (Hit hit : hits) {
                var at = new BlockPos(hit.x(), hit.y(), hit.z());
                if (!level.getWorldBorder().isWithinBounds(at)) continue;
                int distance = (int) Math.round(area.distance(hit.x(), hit.z()));
                var chunk = level.getChunkSource().getChunkNow(hit.x() >> 4, hit.z() >> 4);
                if (chunk != null) {
                    int y = verify(hit, at);
                    if (y != UNKNOWN) {
                        if (y < level.getMinBuildHeight()) continue;
                        int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, hit.x() & 15, hit.z() & 15);
                        publish(new Result(kind.key(), hit.x(), y, hit.z(), distance, "blocks"), top);
                        return;
                    }
                }
                if (forecast == null) {
                    forecast = new Result(kind.key(), hit.x(), hit.y(), hit.z(), distance, hit.broad() ? "overview" : "model");
                    surface = hit.top();
                }
            }
            if (forecast != null) publish(forecast, surface);
            else tell(source, kind == Kind.LAKE ? "no_lake" : "none", survey.sampled, survey.requests);
        }

        private BlockState read(BlockPos pos) {
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            return chunk == null ? null : chunk.getBlockState(pos);
        }

        private int floor(int x, int z) {
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            return chunk == null ? UNKNOWN : chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15);
        }

        /** UNKNOWN indicates missing neighbours. A definite contradiction discards the hit. */
        private int verify(Hit hit, BlockPos at) {
            int miss = level.getMinBuildHeight() - 1;
            BlockState block = read(at);
            if (block == null) return UNKNOWN;
            if (kind.mineral != 0) {
                BlockState open = read(at.atY(hit.adjacent()));
                return block.is(UndergroundGeneration.caveMarkerState(kind.mineral).getBlock())
                        && open != null && (open.isAir() || open.getFluidState().is(FluidTags.WATER)) ? at.getY() : miss;
            }
            if (kind == Kind.LAKE)
                return block.getFluidState().is(FluidTags.WATER) || block.is(BlockTags.ICE) ? at.getY() : miss;
            if (kind == Kind.UNDERGROUND_LAKE) {
                if (floor(at.getX(), at.getZ()) - at.getY() <= 24 || !block.getFluidState().is(FluidTags.WATER)
                        || !read(at.below()).getFluidState().is(FluidTags.WATER) || !read(at.above()).isAir()) return miss;
                int wet = 0, unknown = 0;
                for (int i = 0; i < 8; i += 2) {
                    var other = at.offset(DX[i], 0, DZ[i]);
                    var adjacent = read(other);
                    if (adjacent == null) unknown++;
                    else if (adjacent.getFluidState().is(FluidTags.WATER) && read(other.above()).isAir()) wet++;
                }
                return wet >= 3 ? at.getY() : wet + unknown >= 3 ? UNKNOWN : miss;
            }
            boolean[] missing = {false};
            double score = shape(kind, (x, z) -> {
                int y = floor(x, z);
                if (y == UNKNOWN) missing[0] = true;
                return y;
            }, at.getX(), at.getZ(), scale);
            if (missing[0]) return UNKNOWN;
            return score > 0 ? floor(at.getX(), at.getZ()) : miss;
        }

        private void publish(Result result, int top) {
            LAST.put(server, result);
            if (!server.isDedicatedServer() && source.getEntity() instanceof ServerPlayer p
                    && server.isSingleplayerOwner(p.getGameProfile())) {
                LOCAL.put(server, new LocalResult(result, scale));
            }
            // Cave hits under the seabed must still suggest coordinates above sea level.
            int arrival = Math.min(level.getMaxBuildHeight() - 2, Math.max(62, top) + 2);
            String command = "/tp @s " + result.x + " " + arrival + " " + result.z;
            var pos = Component.literal("[" + result.x + ", " + result.y + ", " + result.z + "]")
                    .withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command)));
            tell(source, "found", message(kind.key()), pos, result.distance, message(result.evidence));
        }
    }
}
