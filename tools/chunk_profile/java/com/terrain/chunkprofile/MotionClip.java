package com.terrain.chunkprofile;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/** Optional native side-view sequence. Never replaces or modifies the photo pair. */
public final class MotionClip {
    public record Pose(double x, double eyeY, double z, float yaw, float pitch) {}
    public interface CameraAccess { void tdProfile$lockCamera(Pose pose); }
    private Pose locked;
    private boolean rendering, viewApplied;
    private double priorEyeY, correctedEyeY, maxCorrectionY;
    private int setups, checkedFrames;
    private double maxEyeError, maxAngleError;
    private static final int TICKS = 80;
    private static MotionClip active; // client thread only
    private final Path dir;
    private final boolean playerView;
    private final Map<?, ?> pose;
    private final Map<String, Object> receipt = new LinkedHashMap<>();
    private final List<Map<String, Object>> frames = new ArrayList<>();
    private final CompletableFuture<Void> captured = new CompletableFuture<>();
    private final List<CompletableFuture<Void>> writes = new ArrayList<>();
    // Limit outstanding native buffers. A slow disk applies backpressure.
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), new ThreadPoolExecutor.CallerRunsPolicy());
    private double firstTick, eyeY;
    private long startNanos;
    private int nextSlot;

    private MotionClip(Path dir, Map<?, ?> pose, boolean playerView) {
        this.dir = dir;
        this.pose = pose;
        this.playerView = playerView;
    }

    static Map<String, Object> record(Path dir, int x, int z, Map<?, ?> pose) throws Exception {
        return record(dir, x, z, pose, false);
    }

    static Map<String, Object> record(Path dir, int x, int z, Map<?, ?> pose, boolean playerView) throws Exception {
        Files.createDirectory(dir);
        MotionClip clip = new MotionClip(dir, pose, playerView);
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            try {
                clip.eyeY = clip.number("y") + (playerView ? 0 : mc.player.getEyeHeight());
                clip.locked = new Pose(clip.number("x"), clip.eyeY, clip.number("z"),
                        (float) clip.number("yaw"), (float) clip.number("pitch"));
                clip.receipt.put("clientCurrents", currents(x, z));
                clip.receipt.put("before", counters());
                active = clip;
            } catch (Throwable t) {
                clip.captured.completeExceptionally(t);
            }
        });
        try {
            clip.captured.get(30, TimeUnit.SECONDS);
            CompletableFuture.allOf(clip.writes.toArray(CompletableFuture[]::new)).get(45, TimeUnit.SECONDS);
        } finally {
            mc.execute(() -> { if (active == clip) active = null; clip.writer.shutdown(); });
        }
        clip.receipt.put("directory", dir.toAbsolutePath().toString());
        clip.receipt.put("durationTicks", TICKS);
        clip.receipt.put("frames", clip.frames);
        clip.receipt.put("cameraLock", Map.of("target", clip.locked, "setups", clip.setups,
                "checkedFrames", clip.checkedFrames, "maxEyeError", clip.maxEyeError,
                "maxAngleError", clip.maxAngleError, "maxAppliedCorrectionY", clip.maxCorrectionY));
        return clip.receipt;
    }

    public static void lockView(GameRenderer renderer) {
        MotionClip clip = active;
        if (clip == null || !clip.rendering || renderer != Minecraft.getInstance().gameRenderer) return;
        Camera camera = renderer.getMainCamera();
        clip.priorEyeY = camera.getPosition().y;
        ((CameraAccess) camera).tdProfile$lockCamera(clip.locked);
        clip.correctedEyeY = camera.getPosition().y;
        clip.maxCorrectionY = Math.max(clip.maxCorrectionY, Math.abs(clip.priorEyeY - clip.correctedEyeY));
        clip.measurePose(camera);
        clip.setups++;
        clip.viewApplied = true;
    }

    // Keep the spectator at the photographed location even if input or a server
    // correction arrives during the clip. The normal observer and HUD finally
    // blocks restore the original state; the camera hook is inert once inactive.
    static void beforeFrame() {
        MotionClip clip = active;
        if (clip == null) return;
        clip.rendering = true;
        clip.viewApplied = false;
        Minecraft mc = Minecraft.getInstance();
        // The third-person trial locks only the render camera, never the player.
        if (clip.playerView || mc.player == null || !mc.player.isSpectator()) return;
        Pose p = clip.locked;
        BiomeVisualReview.camera(mc, p.x, clip.number("y"), p.z, p.yaw, p.pitch);
        mc.player.xo = p.x;
        mc.player.yo = clip.number("y");
        mc.player.zo = p.z;
        mc.options.hideGui = true;
    }

    static void afterFrame(DeltaTracker clock) {
        MotionClip clip = active;
        // A task queued by the worker can be serviced midway through rendering.
        if (clip == null || !clip.rendering) return;
        try {
            clip.sample(Minecraft.getInstance(), clock);
        } catch (Throwable t) {
            active = null;
            clip.captured.completeExceptionally(t);
        }
    }

    private double number(String key) { return ((Number) pose.get(key)).doubleValue(); }

    private double measurePose(Camera camera) {
        var eye = camera.getPosition();
        // The launcher compiles against the vanilla camera without NeoForge's getRoll().
        double roll = Math.toDegrees(Math.atan2(camera.getLeftVector().y(), camera.getUpVector().y()));
        maxEyeError = Math.max(maxEyeError, Math.max(Math.abs(eye.y-eyeY),
                Math.max(Math.abs(eye.x-locked.x), Math.abs(eye.z-locked.z))));
        maxAngleError = Math.max(maxAngleError, Math.max(Math.abs(roll), Math.max(
                Math.abs(Mth.wrapDegrees(camera.getYRot()-locked.yaw)), Math.abs(camera.getXRot()-locked.pitch))));
        return roll;
    }

    private void sample(Minecraft mc, DeltaTracker clock) throws Exception {
        var camera = mc.gameRenderer.getMainCamera();
        var eye = camera.getPosition();
        double roll = measurePose(camera);
        if (mc.screen != null || mc.getOverlay() != null || !mc.options.hideGui || mc.isPaused()
                || mc.player == null || (playerView ? mc.player.isSpectator() || !camera.isDetached()
                    : !mc.player.isSpectator()) || !viewApplied || setups <= checkedFrames
                || !(maxEyeError <= .01 && maxAngleError <= .01))
            throw new IllegalStateException("Motion interrupted at frame " + checkedFrames
                    + " setups=" + setups + " target=" + locked + " eye=" + eye
                    + " beforeLockY=" + priorEyeY + " afterLockY=" + correctedEyeY
                    + " maxEyeError=" + maxEyeError + " maxAngleError=" + maxAngleError
                    + " yaw/pitch/roll=" + camera.getYRot() + "/" + camera.getXRot() + "/" + roll
                    + " screen=" + mc.screen + " overlay=" + mc.getOverlay() + " paused=" + mc.isPaused()
                    + " hideGui=" + mc.options.hideGui + " mouseGrabbed=" + mc.mouseHandler.isMouseGrabbed()
                    + (mc.player == null ? " no player" : " player=" + mc.player.position()
                        + " spectator=" + mc.player.isSpectator() + " flying=" + mc.player.getAbilities().flying));
        checkedFrames++;
        // Use the local simulation clock. Level game time can be corrected by server packets.
        double tick = mc.player.tickCount + (double) clock.getGameTimeDeltaPartialTick(false);
        long now = System.nanoTime();
        if (frames.isEmpty()) {
            firstTick = tick;
            startNanos = now;
            receipt.put("eyeY", eyeY);
        }
        double elapsed = tick - firstTick;
        if (elapsed < nextSlot) return;
        if (elapsed >= TICKS) {
            receipt.put("after", counters());
            active = null;
            captured.complete(null);
            return;
        }
        nextSlot = (int) elapsed + 1;
        String file = "frame-" + frames.size() + ".bmp";
        NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
        writes.add(CompletableFuture.runAsync(() -> {
            try (image) {
                saveFrame(image, dir.resolve(file));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, writer));
        Map<String, Object> frame = new LinkedHashMap<>(Map.of("file", file, "elapsedTicks", elapsed,
                "wallNanos", now - startNanos, "levelTick", mc.level.getGameTime()));
        if (playerView) frame.put("playerTick", mc.player.tickCount);
        frames.add(frame);
    }

    // At 1440p PNG compression can take several ticks. A top-down 32-bit BMP
    // preserves the captured pixels with only a red/blue channel reorder.
    private static void saveFrame(NativeImage image, Path file) throws IOException {
        int[] pixels = image.getPixelsRGBA();
        int size = pixels.length * 4;
        ByteBuffer bmp = ByteBuffer.allocate(54 + size).order(ByteOrder.LITTLE_ENDIAN);
        bmp.putShort((short) 0x4d42).putInt(bmp.capacity()).putInt(0).putInt(54);
        bmp.putInt(40).putInt(image.getWidth()).putInt(-image.getHeight());
        bmp.putShort((short) 1).putShort((short) 32).putInt(0).putInt(size);
        bmp.position(54);
        for (int abgr : pixels)
            bmp.putInt((abgr & 0xff00ff00) | ((abgr & 0xff) << 16) | ((abgr >>> 16) & 0xff));
        Files.write(file, bmp.array(), StandardOpenOption.CREATE_NEW);
    }

    // The unchanged baseline has neither of these optional client classes.
    private static final String CLIENT = "com.github.xandergos.terraindiffusionmc.client.";

    private static Map<String, Object> counters() throws ReflectiveOperationException {
        try {
            Class<?> particle = Class.forName(CLIENT + "RiverCrestParticle");
            return Map.of("emitted", particle.getMethod("emittedCount").invoke(null),
                    "submitted", particle.getMethod("renderedCount").invoke(null));
        } catch (ClassNotFoundException absent) {
            return Map.of("available", false);
        }
    }

    private static Map<String, Object> currents(int x, int z) throws ReflectiveOperationException {
        Method get;
        try {
            get = Class.forName(CLIENT + "ClientRiverCurrents").getMethod("get", BlockPos.class);
        } catch (ClassNotFoundException absent) {
            return Map.of("available", false);
        }
        List<Map<String, Object>> samples = new ArrayList<>();
        for (int dx = -8; dx <= 8; dx += 2) for (int dz = -8; dz <= 8; dz += 2) {
            Object entry = get.invoke(null, new BlockPos(x + dx, 0, z + dz));
            if (entry == null) continue;
            Class<?> type = entry.getClass();
            samples.add(Map.of("x", x + dx, "z", z + dz, "waterY", type.getMethod("waterY").invoke(entry),
                    "flowX", type.getMethod("flowX").invoke(entry), "flowZ", type.getMethod("flowZ").invoke(entry)));
        }
        return Map.of("available", true, "positionsChecked", 81, "received", samples);
    }
}
