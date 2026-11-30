package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.compat.streams.StreamsRecordAccess;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** Measures the normal server lifecycle after the canonical settlement and river receipts. */
@EventBusSubscriber(modid = "terrain_diffusion_mc", bus = EventBusSubscriber.Bus.GAME)
public final class HydrologyObservations {
    private record Site(String role, int x, int z) {}

    private static final List<Site> SITES =
            List.of(
                    new Site("settled_narrow_control", -1009, 974),
                    new Site("wide_centre", 6948, 7253),
                    new Site("upstream", 6988, 7132));
    private static final int TICKS = 24;
    private static final Set<Long> SELECTED = selected();
    private static final ThreadLocal<JsonArray> PLAN_CALLS = new ThreadLocal<>();
    private static final ThreadLocal<BankCall> BANK = new ThreadLocal<>();
    private static final LongAdder BANK_CALLS = new LongAdder(),
            DISTANCE_CALLS = new LongAdder(),
            FINITE_CALLS = new LongAdder();
    private static final Set<BlockPos> CONFLICTING_CAPS = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<BlockPos, Cap> FINITE_CAPS = new ConcurrentHashMap<>();

    // Created, accessed and cleared exclusively on the server thread.
    private static DriftSession active;

    private static final class DriftSession {
        final ServerLevel level;
        final Access nativeRiver;
        final List<Track> tracks;
        final CompletableFuture<Void> finished = new CompletableFuture<>();
        int ticks = 0;

        DriftSession(ServerLevel level, Access nativeRiver, List<Track> tracks) {
            this.level = level;
            this.nativeRiver = nativeRiver;
            this.tracks = tracks;
        }
    }

    @SubscribeEvent
    public static void afterServerTick(ServerTickEvent.Post event) {
        DriftSession session = active;
        if (session == null
                || session.level.getServer() != event.getServer()
                || session.finished.isDone()) {
            return;
        }
        try {
            for (Track track : session.tracks) {
                if (session.ticks == 0) {
                    launch(session.level, session.nativeRiver, track);
                } else {
                    sample(session.level, session.nativeRiver, track);
                }
            }
            if (session.ticks >= TICKS
                    || session.tracks.stream().noneMatch(track -> track.boat != null)) {
                session.finished.complete(null);
            }
            session.ticks++;
        } catch (RuntimeException failure) {
            session.finished.completeExceptionally(failure);
        }
    }

    private HydrologyObservations() {}

    private static Set<Long> selected() {
        Set<Long> result = new HashSet<>();
        for (String item : System.getProperty("td.streamsProbe.chunks", "").split(";")) {
            String[] position = item.split(",");
            if (position.length == 2)
                result.add(
                        ChunkPos.asLong(
                                Integer.parseInt(position[0]), Integer.parseInt(position[1])));
        }
        return Set.copyOf(result);
    }

    private static boolean selected(int x, int z) {
        return SELECTED.contains(ChunkPos.asLong(x >> 4, z >> 4));
    }

    private static final class BankCall {
        final int x, y, z;
        double distance = Double.POSITIVE_INFINITY;

        BankCall(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private record Cap(double distance, String proposed, String selected) {}

    public static void beginCap(int x, int y, int z) {
        if (selected(x, z)) {
            BANK.set(new BankCall(x, y, z));
            BANK_CALLS.increment();
        } else BANK.remove();
    }

    public static void lakeDistance(int x, int y, int z, double distance) {
        BankCall call = BANK.get();
        if (call == null || x != call.x || y != call.y || z != call.z) return;
        DISTANCE_CALLS.increment();
        call.distance = distance;
    }

    public static void endCap(BlockState proposed, BlockState chosen) {
        BankCall call = BANK.get();
        BANK.remove();
        if (call != null && Double.isFinite(call.distance) && proposed != null && chosen != null) {
            FINITE_CALLS.increment();
            BlockPos position = new BlockPos(call.x, call.y, call.z);
            Cap cap = new Cap(call.distance, block(proposed), block(chosen));
            Cap previous = FINITE_CAPS.putIfAbsent(position, cap);
            if (previous != null && !previous.equals(cap)) CONFLICTING_CAPS.add(position);
        }
    }

    private static String block(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    public static void planBoundary(int x, int z, Object raw, Object fitted) {
        JsonArray captures = PLAN_CALLS.get();
        if (captures == null || raw == null || fitted == null) return;
        JsonObject json = new JsonObject();
        json.addProperty("x", x);
        json.addProperty("z", z);
        json.addProperty("stage", "fitValley_return");
        json.add("input", plan(raw));
        json.add("output", plan(fitted));
        captures.add(json);
    }

    private static JsonObject plan(Object value) {
        JsonObject json = new JsonObject();
        for (String name : new String[] {"inChannel", "inCorridor", "source", "terminal"})
            json.addProperty(name, Boolean.TRUE.equals(StreamsRecordAccess.read(value, name)));
        for (String name :
                new String[] {
                    "width",
                    "distance",
                    "waterSurfaceY",
                    "bedY",
                    "flowDirX",
                    "flowDirZ",
                    "fluidFlowDirX",
                    "fluidFlowDirZ",
                    "distToJunction",
                    "distToOutlet",
                    "speed"
                }) {
            double number = StreamsRecordAccess.number(value, name);
            if (Double.isFinite(number)) json.addProperty(name, number);
            else json.addProperty(name, Double.toString(number));
        }
        return json;
    }

    private record Access(Object engine, Method plan, Method lake) {
        static Access open(ServerLevel level) throws ReflectiveOperationException {
            Object engine =
                    Class.forName("dev.streamsreflowing.worldgen.StreamsWorldgen")
                            .getMethod("engine", WorldGenLevel.class)
                            .invoke(null, level);
            return new Access(
                    engine,
                    engine.getClass().getMethod("plan", int.class, int.class),
                    engine.getClass().getMethod("lakeSurfaceAt", int.class, int.class));
        }

        Object columnAt(int x, int z) {
            try {
                return plan.invoke(engine, x, z);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }

        int lakeSurfaceAt(int x, int z) {
            try {
                return (int) lake.invoke(engine, x, z);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }

    private static final class Track {
        final int x, z;
        Boat boat;
        int lastAge = -1;
        double distanceTravelled;
        double lastX, lastZ;
        final JsonObject report = new JsonObject();
        final JsonArray samples = new JsonArray();

        Track(Site site) {
            this.x = site.x;
            this.z = site.z;
            report.addProperty("role", site.role);
            report.addProperty("x", x);
            report.addProperty("z", z);
            report.add("samples", samples);
        }
    }

    private static <T> T onServer(MinecraftServer server, Supplier<T> task, int timeout)
            throws Exception {
        return server.submit(task).get(timeout, TimeUnit.SECONDS);
    }

    private static boolean loaded(ServerLevel level, int x, int z) {
        return selected(x, z) && level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    private static void launch(ServerLevel level, Access nativeRiver, Track track) {
        if (!loaded(level, track.x, track.z)) {
            track.report.addProperty("status", "fixed_chunk_unavailable");
            return;
        }
        Object plan = nativeRiver.columnAt(track.x, track.z);
        int y = (int) StreamsRecordAccess.number(plan, "waterSurfaceY");
        BlockPos pos = new BlockPos(track.x, y, track.z);
        if (!Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inChannel"))
                || !level.getFluidState(pos).is(FluidTags.WATER)
                || !level.isPositionEntityTicking(pos)) {
            track.report.addProperty("status", "no_tickable_native_water");
            return;
        }
        Boat boat = EntityType.BOAT.create(level);
        if (boat == null) {
            track.report.addProperty("status", "boat_type_unavailable");
            return;
        }
        double height = level.getFluidState(pos).getHeight(level, pos);
        boat.setPos(track.x + .5, y + height - .08, track.z + .5);
        if (!level.noCollision(boat, boat.getBoundingBox())) {
            track.report.addProperty("status", "initial_hull_obstructed");
            return;
        }
        // Unoccupied boat, normal velocity on construction. Never propel the entity or invoke its
        // tick manually.
        if (!level.addFreshEntity(boat)) {
            track.report.addProperty("status", "entity_spawn_rejected");
            return;
        }
        track.boat = boat;
        track.report.addProperty("status", "spawned");
        sample(level, nativeRiver, track);
    }

    private static void sample(ServerLevel level, Access nativeRiver, Track track) {
        Boat boat = track.boat;
        if (boat == null || boat.isRemoved() || boat.tickCount == track.lastAge) return;
        int x = boat.getBlockX(), z = boat.getBlockZ();
        if (!loaded(level, x, z)) return;
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("serverTick", level.getServer().getTickCount());
        snapshot.addProperty("entityTick", boat.tickCount);
        snapshot.addProperty("x", boat.getX());
        snapshot.addProperty("y", boat.getY());
        snapshot.addProperty("z", boat.getZ());
        snapshot.addProperty("velocityX", boat.getDeltaMovement().x);
        snapshot.addProperty("velocityZ", boat.getDeltaMovement().z);
        snapshot.addProperty("isInWater", boat.isInWater());
        snapshot.addProperty("horizontalCollision", boat.horizontalCollision);
        snapshot.addProperty("passengers", boat.getPassengers().size());
        Object nativePlan = nativeRiver.columnAt(x, z);
        snapshot.add("nativePlan", plan(nativePlan));
        int y = boat.getBlockY();
        boolean foundWater = false;
        for (int depth = 0; depth <= 1; depth++) {
            BlockPos position = new BlockPos(x, y - depth, z);
            var fluid = level.getFluidState(position);
            if (!fluid.is(FluidTags.WATER)) continue;
            var flow = fluid.getFlow(level, position);
            foundWater = true;
            snapshot.addProperty("fluidY", position.getY());
            snapshot.addProperty("fluidX", flow.x);
            snapshot.addProperty("fluidZ", flow.z);
            break;
        }
        snapshot.addProperty("actualFluidSample", foundWater);
        if (track.lastAge >= 0)
            track.distanceTravelled +=
                    Math.hypot(boat.getX() - track.lastX, boat.getZ() - track.lastZ);
        track.lastAge = boat.tickCount;
        track.lastX = boat.getX();
        track.lastZ = boat.getZ();
        track.samples.add(snapshot);
    }

    private static JsonObject sections(ServerLevel level, Access nativeRiver) {
        JsonObject report = new JsonObject();
        JsonArray rows = new JsonArray();
        for (Site site : SITES)
            for (int dx = -7; dx <= 7; dx++) {
                int x = site.x + dx, z = site.z;
                if (!loaded(level, x, z)) continue;
                JsonArray widthCalls = new JsonArray();
                Object fitted;
                PLAN_CALLS.set(widthCalls);
                try {
                    fitted = nativeRiver.columnAt(x, z);
                } finally {
                    PLAN_CALLS.remove();
                }
                JsonObject row = new JsonObject();
                row.addProperty("role", site.role);
                row.addProperty("anchorX", site.x);
                row.addProperty("x", x);
                row.addProperty("z", z);
                row.add("adapterCalls", widthCalls);
                row.add("finalPlan", plan(fitted));
                row.addProperty("actualNativeLakeSurface", nativeRiver.lakeSurfaceAt(x, z));
                rows.add(row);
            }
        report.add("sections", rows);
        report.addProperty("nativeCapCallsDuringGeneration", BANK_CALLS.sum());
        report.addProperty("shoreDistanceCallsDuringGeneration", DISTANCE_CALLS.sum());
        report.addProperty("finiteCapCalls", FINITE_CALLS.sum());
        JsonArray shores = new JsonArray();
        FINITE_CAPS.entrySet().stream()
                .sorted(Comparator.comparingLong(entry -> entry.getKey().asLong()))
                .forEach(
                        entry -> {
                            BlockPos pos = entry.getKey();
                            Cap cap = entry.getValue();
                            JsonObject row = new JsonObject();
                            row.addProperty("x", pos.getX());
                            row.addProperty("y", pos.getY());
                            row.addProperty("z", pos.getZ());
                            row.addProperty("signedDistance", cap.distance);
                            row.addProperty("nativeProposedCap", cap.proposed);
                            row.addProperty("selectedCap", cap.selected);
                            row.addProperty("conflictingRepeat", CONFLICTING_CAPS.contains(pos));
                            if (loaded(level, pos.getX(), pos.getZ()))
                                row.addProperty("settledBlock", block(level.getBlockState(pos)));
                            shores.add(row);
                        });
        report.add("finiteShoreCapColumns", shores);
        return report;
    }

    static String run(MinecraftServer server, ServerLevel level, int timeout) throws Exception {
        Access nativeRiver =
                onServer(
                        server,
                        () -> {
                            try {
                                return Access.open(level);
                            } catch (ReflectiveOperationException entry) {
                                throw new IllegalStateException(entry);
                            }
                        },
                        timeout);
        JsonObject report = onServer(server, () -> sections(level, nativeRiver), timeout);
        List<Track> tracks = new ArrayList<>();
        for (Site site : SITES) tracks.add(new Track(site));
        DriftSession session = new DriftSession(level, nativeRiver, tracks);
        try {
            onServer(
                    server,
                    () -> {
                        if (active != null)
                            throw new IllegalStateException("another drift observation is active");
                        active = session;
                        return true;
                    },
                    timeout);
            // The event listener samples once per real server tick, after entities have ticked.
            session.finished.get(Math.min(30, timeout), TimeUnit.SECONDS);
        } finally {
            onServer(
                    server,
                    () -> {
                        if (active == session) active = null;
                        for (Track track : tracks) {
                            if (track.boat != null) track.boat.discard();
                        }
                        return true;
                    },
                    timeout);
        }
        JsonArray boats = new JsonArray();
        for (Track track : tracks) {
            if (track.boat != null) {
                int firstAge =
                        track.samples.isEmpty()
                                ? 0
                                : track.samples
                                        .get(0)
                                        .getAsJsonObject()
                                        .get("entityTick")
                                        .getAsInt();
                int age = track.lastAge - firstAge;
                track.report.addProperty("elapsedEntityTicks", age);
                track.report.addProperty("observedTravelBlocks", track.distanceTravelled);
                if (age > 0)
                    track.report.addProperty(
                            "meanHorizontalBlocksPerTick", track.distanceTravelled / age);
                track.report.addProperty(
                        "status", age >= TICKS ? "measured" : "incomplete_entity_ticks");
            }
            boats.add(track.report);
        }
        report.add("unoccupiedBoats", boats);
        report.addProperty("boatSampling", "server_tick_post");
        report.addProperty("phase", Boolean.getBoolean("td.streamsProbe.riverRegressionAudit")
                ? "after_canonical_settlement_and_regression" : "after_native_water_settlement");
        Files.writeString(
                level.getServer()
                        .getWorldPath(LevelResource.ROOT)
                        .resolve("td-hydrology-observations.json"),
                report + "\n");
        JsonObject event = new JsonObject();
        event.addProperty("event", "hydrology_observations");
        event.addProperty("status", "recorded");
        event.addProperty("file", "td-hydrology-observations.json");
        return event.toString();
    }
}
