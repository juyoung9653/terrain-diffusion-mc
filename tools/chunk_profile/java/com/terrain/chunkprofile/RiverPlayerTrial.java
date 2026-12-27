package com.terrain.chunkprofile;

import com.google.gson.JsonObject;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** One placement, ordinary survival input and two independently clocked post-tick tracks. */
final class RiverPlayerTrial {
    private static volatile RiverPlayerTrial active;
    private final boolean floating;
    private final ServerPlayer player;
    private final Vec3 start;
    private final long origin = System.nanoTime();
    private final Track clientTrack = new Track();
    private final Track serverTrack = new Track();
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> failure = new CompletableFuture<>();

    private RiverPlayerTrial(ServerPlayer player, Vec3 start, boolean floating) {
        this.player = player;
        this.start = start;
        this.floating = floating;
    }

    static void install() {
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Pre event) -> {
            RiverPlayerTrial trial = active;
            if (trial != null) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SURVIVAL)
                    mc.options.keyJump.setDown(trial.floating);
            }
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            RiverPlayerTrial trial = active;
            if (trial == null) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SURVIVAL
                    && (trial.ready.isDone() || mc.player.position().distanceToSqr(trial.start) < 1
                        && mc.player.input.jumping == trial.floating && !mc.player.getAbilities().flying))
                trial.record(trial.clientTrack, mc.player, mc.gameMode.getPlayerMode(), mc.player.tickCount);
        });
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> {
            RiverPlayerTrial trial = active;
            if (trial != null && event.getServer() == trial.player.getServer())
                trial.record(trial.serverTrack, trial.player, trial.player.gameMode.getGameModeForPlayer(),
                        event.getServer().getTickCount());
        });
    }

    private static final class Track {
        final List<Map<String, Object>> rows = new ArrayList<>();
        final CompletableFuture<Void> measured = new CompletableFuture<>();
        Vec3 previous;
    }

    private void record(Track track, Player p, GameType mode, int tick) {
        if (failure.isDone() || track.measured.isDone()) return;
        try {
            Vec3 at = p.position();
            BlockPos pos = p.blockPosition();
            Current current = current(p.level(), pos.getX(), pos.getZ());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", track.rows.size());
            row.put("tick", tick);
            row.put("levelTick", p.level().getGameTime());
            row.put("wallNanos", System.nanoTime() - origin);
            row.put("x", at.x); row.put("y", at.y); row.put("z", at.z);
            if (track.previous != null) {
                Vec3 moved = at.subtract(track.previous);
                row.put("dx", moved.x); row.put("dy", moved.y); row.put("dz", moved.z);
                row.put("horizontalSpeed", Math.hypot(moved.x, moved.z));
            }
            track.previous = at;
            row.put("mode", mode.getName());
            row.put("flying", p.getAbilities().flying);
            row.put("swimming", p.isSwimming());
            row.put("sprinting", p.isSprinting());
            row.put("crouching", p.isShiftKeyDown());
            row.put("collision", p.horizontalCollision);
            row.put("onGround", p.onGround());
            row.put("inWater", p.isInWater());
            row.put("eyesInWater", p.isEyeInFluid(FluidTags.WATER));
            row.put("waterHeight", p.getFluidHeight(FluidTags.WATER));
            row.put("playerHeight", p.getBbHeight());
            row.put("submerged", Math.clamp(p.getFluidHeight(FluidTags.WATER) / p.getBbHeight(), 0, 1));
            row.put("marked", current != null);
            if (current != null) row.put("current", current);
            if (p instanceof LocalPlayer local) {
                var input = local.input;
                row.put("input", Map.of("forward", input.forwardImpulse, "left", input.leftImpulse,
                        "jump", input.jumping, "shift", input.shiftKeyDown,
                        "jumpKey", Minecraft.getInstance().options.keyJump.isDown()));
            }
            track.rows.add(row);
            if (track == clientTrack) ready.complete(null);
            if (track.rows.size() == 81) track.measured.complete(null);
        } catch (Throwable t) {
            failure.completeExceptionally(t);
        }
    }

    // Read the actual chunk attachment on each side. A missing mark is a measured result.
    private record Current(int bedY, int waterY, double flowX, double flowZ, double expectedSpeed) {}
    private static Current current(Level level, int x, int z) throws ReflectiveOperationException {
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return null;
        Method get = Class.forName("com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents")
                .getMethod("get", ChunkAccess.class, int.class, int.class);
        Object entry = get.invoke(null, chunk, x & 15, z & 15);
        if (entry == null) return null;
        Class<?> type = entry.getClass();
        double fx = (double) type.getMethod("flowX").invoke(entry);
        double fz = (double) type.getMethod("flowZ").invoke(entry);
        return new Current((int) type.getMethod("bedY").invoke(entry), (int) type.getMethod("waterY").invoke(entry),
                fx, fz, .19 * Math.sqrt(Math.hypot(fx, fz)));
    }

    private static Map<String, Number> camera(JsonObject plan, Vec3 start, Current flow, boolean floating) {
        if (plan.has("camera")) {
            Map<String, Number> pose = new LinkedHashMap<>();
            for (String key : List.of("x", "y", "z", "yaw", "pitch"))
                pose.put(key, plan.getAsJsonObject("camera").get(key).getAsDouble());
            return pose;
        }
        double length = Math.hypot(flow.flowX, flow.flowZ);
        double ux = flow.flowX / length, uz = flow.flowZ / length;
        double along = flow.expectedSpeed * (floating ? 37 : 17);
        double back = Math.max(5.2, 1.4 * along);
        double up = .72 * back;
        return Map.of("x", start.x + along * ux - back * uz, "z", start.z + along * uz + back * ux,
                "y", flow.waterY + 1 + up, "yaw", Math.toDegrees(Math.atan2(-uz, -ux)),
                "pitch", Math.toDegrees(Math.atan2(up, back)));
    }

    private record Controls(CameraType camera, boolean jump) {}
    static void run(MinecraftServer server, ServerLevel level, Path dir, JsonObject plan, boolean floating,
                    Map<String, Object> receipt) throws Exception {
        int x = plan.get("x").getAsInt(), z = plan.get("z").getAsInt();
        Current flow = server.submit(() -> {
            Current c;
            try { c = current(level, x, z); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException("Cannot read river", e); }
            if (c == null || !(c.expectedSpeed > 0) || !level.getFluidState(new BlockPos(x, c.waterY, z)).is(FluidTags.WATER)
                    || !level.getFluidState(new BlockPos(x, c.bedY + 1, z)).is(FluidTags.WATER))
                throw new IllegalStateException("No marked river at " + x + ", " + z);
            return c;
        }).get(30, TimeUnit.SECONDS);
        Vec3 start = new Vec3(x + .5, floating ? flow.waterY + .25 : flow.bedY + 1, z + .5);
        var camera = camera(plan, start, flow, floating);
        receipt.put("start", Map.of("x", start.x, "y", start.y, "z", start.z, "current", flow));
        Minecraft mc = Minecraft.getInstance();
        Controls controls = mc.submit(() -> {
            Controls old = new Controls(mc.options.getCameraType(), mc.options.keyJump.isDown());
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            return old;
        }).get(30, TimeUnit.SECONDS);
        try {
            RiverPlayerTrial trial = server.submit(() -> {
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                if (!player.isSpectator() || !player.isAlive()) throw new IllegalStateException("Observer unavailable");
                RiverPlayerTrial t = new RiverPlayerTrial(player, start, floating);
                float yaw = (float) Math.toDegrees(Math.atan2(-flow.flowX, flow.flowZ));
                player.teleportTo(level, start.x, start.y, start.z, yaw, 0);
                player.setGameMode(GameType.SURVIVAL);
                active = t;
                return t;
            }).get(30, TimeUnit.SECONDS);
            receipt.put("client", trial.clientTrack.rows);
            receipt.put("server", trial.serverTrack.rows);
            CompletableFuture.anyOf(trial.ready, trial.failure).get(15, TimeUnit.SECONDS);
            receipt.put("motionClip", MotionClip.record(dir, x, z, camera, true));
            CompletableFuture.anyOf(trial.failure, CompletableFuture.allOf(
                    trial.clientTrack.measured, trial.serverTrack.measured)).get(15, TimeUnit.SECONDS);
        } finally {
            try {
                server.submit(() -> {
                    active = null;
                    server.getPlayerList().getPlayers().getFirst().setGameMode(GameType.SPECTATOR);
                }).get(30, TimeUnit.SECONDS);
            } finally {
                mc.submit(() -> {
                    mc.options.keyJump.setDown(controls.jump);
                    mc.options.setCameraType(controls.camera);
                }).get(30, TimeUnit.SECONDS);
            }
            if (!BiomeVisualReview.awaitClientSpectator()) throw new IllegalStateException("Spectator restore failed");
            receipt.put("restoredSpectator", true);
        }
    }
}
