package com.terrain.chunkprofile;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.neoforged.neoforge.client.event.ViewportEvent;

/**
 * After all photos and before restoring the spectator, visit only captured columns.
 * Exercise the real client particle tick once per sampled game tick in a temporary
 * rain envelope. No extra region tickets or server weather changes.
 */
public final class WeatherAudit {
    record Site(String id, int x, int y, int z) {}
    private static final String TD = "com.github.xandergos.terraindiffusionmc.";
    private static WeatherAudit active; // client thread only
    private final Method snapshot;
    private final Site site;
    private final int phase;
    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private final Map<String, Object> result = new LinkedHashMap<>();
    private ClientLevel level;
    private Map<String, Object> before, during;
    private long startTick, originalDay;
    private int frames;
    private boolean inFrame, insideTick;
    private long lastTick = Long.MIN_VALUE;
    private int weatherTicks, rainParticles, snowParticles, beyondGrid, strengthCalls, fogEvents, canceledFog;
    private float strength, near, far;

    private WeatherAudit(Method snapshot, Site site, int phase) {
        this.snapshot = snapshot;
        this.site = site;
        this.phase = phase;
    }

    // Read only existing terrain cache entries. A packed ecology tile may be decoded
    // once. An evicted terrain tile is skipped, never reconstructed for this audit.
    private static int cachedPhase(ServerLevel level, Site site) throws ReflectiveOperationException {
        var generator = level.getChunkSource().getGenerator();
        var sample = Class.forName(TD + "world.ecology.NaturalEcology").getMethod(
                "cachedSurfaceSample", ChunkGenerator.class, int.class, int.class)
                .invoke(null, generator, site.x, site.z);
        if (sample == null) return 0;
        var field = Class.forName(TD + "pipeline.WeatherColumns").getMethod("read", int.class, int.class)
                .invoke(null, site.x, site.z);
        long[] rows = (long[]) field.getClass().getMethod("phase").invoke(field);
        return (int)(rows[16] >>> 32) & 3;
    }

    static Map<String, Object> run(ServerLevel serverLevel, Map<String, Integer> biomes, List<Site> sites) throws Exception {
        Object source = Class.forName(TD + "world.TerrainDiffusionBiomeSources").getMethod("find", BiomeSource.class)
                .invoke(null, serverLevel.getChunkSource().getGenerator().getBiomeSource());
        int profile = source == null ? 0 : (int) source.getClass().getMethod("naturalTerrainProfile").invoke(source);
        if (profile < 3 || profile > 6)
            throw new IllegalStateException("Weather audit requires profile 3, 4, 5 or 6");
        var snapshot = Class.forName(TD + "client.LocalAtmosphere").getMethod("traceSnapshot");
        var out = new LinkedHashMap<String, Object>();
        out.put("status", "incomplete");
        out.put("activeBiomeProfile", profile);
        out.put("mode", "post_photo_spectator_client_frames");
        out.put("scope", "Client-only rain at dawn with extra LevelRenderer.tickRain calls. Counts track "
                + "Physics Mod particle submissions inside the 32x32 packet grid during those calls. "
                + "No server storm, accumulation or screen-pixel test.");
        out.put("regionalBiomes", source.getClass().getMethod("regionalBiomeIds").invoke(source));
        out.put("observedBiomes", biomes);
        var trials = new ArrayList<Map<String, Object>>();
        out.put("trials", trials);
        var server = serverLevel.getServer();
        boolean[] visited = new boolean[3];
        for (Site site : sites.reversed()) {
            int phase = server.submit(() -> {
                int selected;
                try {
                    selected = cachedPhase(serverLevel, site);
                } catch (ReflectiveOperationException mismatch) {
                    throw new IllegalStateException("Cannot inspect weather cache", mismatch);
                }
                if (selected < 1 || selected > 2 || visited[selected]) return 0;
                var player = server.getPlayerList().getPlayers().getFirst();
                if (!player.isSpectator()) throw new IllegalStateException("Observer left spectator mode");
                player.teleportTo(serverLevel, site.x + .5, site.y, site.z + .5, 180F, 20F);
                return selected;
            }).get(30, TimeUnit.SECONDS);
            if (phase == 0) continue;
            visited[phase] = true;
            var audit = new WeatherAudit(snapshot, site, phase);
            audit.trial();
            trials.add(audit.result);
            if (visited[1] && visited[2]) break;
        }
        out.put("restored", trials.stream().allMatch(t -> !Boolean.TRUE.equals(t.get("clientTrialStarted"))
                || Boolean.TRUE.equals(t.get("restored"))));
        out.put("rainObserved", trials.stream().anyMatch(t -> Boolean.TRUE.equals(t.get("rainObserved"))));
        out.put("snowObserved", trials.stream().anyMatch(t -> Boolean.TRUE.equals(t.get("snowObserved"))));
        if (Boolean.TRUE.equals(out.get("rainObserved")) && Boolean.TRUE.equals(out.get("snowObserved")))
            out.put("status", "observed");
        return out;
    }

    private void trial() throws Exception {
        var audit = this;
        var out = result;
        out.put("site", site.id);
        out.put("x", site.x);
        out.put("z", site.z);
        out.put("expected", phase == 1 ? "RAIN" : "SNOW");
        out.put("status", "incomplete");
        out.put("rainObserved", false);
        out.put("snowObserved", false);
        Minecraft game = Minecraft.getInstance();
        try {
            game.submit(() -> {
                audit.level = game.level;
                out.put("shaderPack", shaderPack());
                active = audit;
            }).get(30, TimeUnit.SECONDS);
            try {
                audit.finished.get(20, TimeUnit.SECONDS);
            } catch (TimeoutException noSample) {
                // A stalled or missing network/render path is evidence, not a synthetic observation.
                game.submit(() -> out.put("reason", "No stable local weather frames before deadline"))
                        .get(30, TimeUnit.SECONDS);
            }
        } finally {
            game.submit(() -> {
                active = null;
                audit.restore();
                out.put("frames", audit.frames);
                out.put("extraWeatherTicks", weatherTicks);
                out.put("physicsRainSubmitted", rainParticles);
                out.put("physicsSnowSubmitted", snowParticles);
                out.put("physicsBeyondGrid", beyondGrid);
                out.put("irisStrengthCalls", strengthCalls);
                if (strengthCalls > 0) out.put("irisStrength", strength);
                out.put("terrainFogEvents", fogEvents);
                out.put("terrainFogCanceled", canceledFog);
                if (fogEvents > 0) {
                    out.put("fogNear", near);
                    out.put("fogFar", far);
                }
                out.put("clientTrialStarted", audit.before != null);
                if (audit.level != null && audit.before != null) {
                    var after = audit.read();
                    out.put("after", after);
                    boolean restored = List.of("dayTime", "rain", "previousRain", "daylightCycle", "weatherCycle")
                            .stream().allMatch(k -> audit.before.get(k).equals(after.get(k)));
                    out.put("restored", restored);
                    if (!restored) throw new IllegalStateException("Weather test did not restore client values");
                }
            }).get(30, TimeUnit.SECONDS);
        }
    }

    // No hard links to optional particle providers or shader packs.
    public static void submitted(Particle particle) {
        var audit = active;
        if (audit == null || !audit.insideTick || particle == null || !Minecraft.getInstance().isSameThread()) return;
        String type = particle.getClass().getName();
        boolean rain = type.equals("net.diebuddies.minecraft.weather.RainParticle");
        if (!rain && !type.equals("net.diebuddies.minecraft.weather.SnowParticle")) return;
        var pos = particle.getBoundingBox().getCenter();
        double x = pos.x() - audit.site.x, z = pos.z() - audit.site.z;
        if (x < -16 || x >= 16 || z < -16 || z >= 16) audit.beyondGrid++;
        else if (rain) audit.rainParticles++;
        else audit.snowParticles++;
    }

    public static void irisStrength(float value) {
        var audit = active;
        if (audit == null || !audit.inFrame) return;
        audit.strengthCalls++;
        audit.strength = value;
    }

    static void fog(ViewportEvent.RenderFog event) {
        var audit = active;
        if (audit == null || !audit.inFrame || event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) return;
        audit.fogEvents++;
        if (event.isCanceled()) audit.canceledFog++;
        audit.near = event.getNearPlaneDistance();
        audit.far = event.getFarPlaneDistance();
    }

    private static String shaderPack() {
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            var iris = api.getMethod("getInstance").invoke(null);
            if (!(boolean) api.getMethod("isShaderPackInUse").invoke(iris)) return "disabled";
            return String.valueOf(Class.forName("net.irisshaders.iris.Iris").getMethod("getCurrentPackName").invoke(null));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return "unavailable";
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read() {
        try {
            var values = new LinkedHashMap<>((Map<String, Object>) snapshot.invoke(null));
            values.put("dayTime", level.getDayTime());
            values.put("rain", level.getRainLevel(1));
            values.put("previousRain", level.getRainLevel(0));
            values.put("daylightCycle", level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT));
            values.put("weatherCycle", level.getGameRules().getBoolean(GameRules.RULE_WEATHER_CYCLE));
            return values;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unable to read weather observations", failure);
        }
    }

    static void beforeFrame() {
        var audit = active;
        if (audit == null || audit.finished.isDone()) return;
        try {
            audit.begin();
        } catch (Throwable failure) {
            audit.restore();
            audit.finished.completeExceptionally(failure);
        }
    }

    private void begin() {
        var game = Minecraft.getInstance();
        if (inFrame || game.level != level || level == null || game.player == null || game.isPaused()
                || game.screen != null || game.getOverlay() != null) return;
        // A positive local factor never maps nonzero rain to zero. Both raw floats must be zero.
        if (level.getRainLevel(0) != 0 || level.getRainLevel(1) != 0 || level.getDayTime() != 6000
                || level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)) return;
        var camera = game.gameRenderer.getMainCamera();
        if (!game.player.isSpectator() || game.player.getBlockX() != site.x || game.player.getBlockZ() != site.z
                || camera.getBlockPosition().getX() != site.x || camera.getBlockPosition().getZ() != site.z
                || Math.abs(camera.getPosition().y() - game.player.getEyeY()) > .75
                || level.getChunkSource().getChunkNow(site.x >> 4, site.z >> 4) == null) return;
        var initial = read();
        if (!matches(initial)) return;
        if (before == null) {
            before = initial;
            result.put("before", before);
            startTick = level.getGameTime();
        }
        originalDay = level.getDayTime();
        inFrame = true;
        // ClientLevel.setDayTime would also change RULE_DAYLIGHT. Change only the local clock value.
        level.getLevelData().setDayTime(0);
        level.setRainLevel(1);
        // The real game tick is normally clear, outside this frame-only envelope.
        // Invoke only its public particle path and count only submissions from this call.
        if (level.getGameTime() != lastTick) {
            lastTick = level.getGameTime();
            insideTick = true;
            try {
                game.levelRenderer.tickRain(camera);
                weatherTicks++;
            } finally {
                insideTick = false;
            }
        }
    }

    private boolean matches(Map<String, Object> values) {
        return Boolean.TRUE.equals(values.get("active")) && (int) values.get("x") == site.x
                && (int) values.get("z") == site.z && (int) values.get("ageTicks") <= 20
                && (int) values.get("centrePhase") == phase;
    }

    private void restore() {
        if (!inFrame) return;
        level.setRainLevel(0);
        level.getLevelData().setDayTime(originalDay);
        inFrame = false;
    }

    static void afterFrame() {
        var audit = active;
        if (audit == null || !audit.inFrame) return;
        try {
            audit.measure();
        } catch (Throwable failure) {
            audit.finished.completeExceptionally(failure);
        } finally {
            audit.restore();
        }
    }

    private void measure() {
        frames++;
        during = read();
        if (!matches(during)) return;
        result.put("rainAtDawn", during);
        if (frames < 8 || weatherTicks < 8 || level.getGameTime() - startTick < 15 || delta("packets") <= 0) return;
        var calls = new LinkedHashMap<String, Long>();
        for (String k : List.of("packets", "rainCalls", "snowCalls", "dryCalls", "fogCalls",
                "particleRainChecks", "particleSnowChecks", "particleOverrides",
                "irisHumidityCalls", "irisPhaseCalls")) calls.put(k, delta(k));
        result.put("duringCalls", calls);
        boolean rain = (float) during.get("rain") > 0 && (long) during.get("dayTime") == 0;
        boolean fog = delta("fogCalls") > 0 && (long) during.get("fogDayTime") == 0
                && (float) during.get("fogRain") > 0
                && (float) during.get("fogLocalNear") < (float) during.get("fogOriginalNear");
        boolean submitted = phase == 1 ? rainParticles > 0 : snowParticles > 0;
        boolean local = delta(phase == 1 ? "particleRainChecks" : "particleSnowChecks") > 0;
        result.put("localParticleDecision", local);
        result.put("rainObserved", phase == 1 && rain && local && submitted);
        result.put("snowObserved", phase == 2 && rain && local && submitted);
        result.put("fogObserved", fog);
        result.put("irisHumidityObserved", delta("irisHumidityCalls") > 0);
        result.put("irisPhaseObserved", delta("irisPhaseCalls") > 0 && result.get("expected").equals(during.get("irisPhase")));
        result.put("irisStrengthObserved", strengthCalls > 0 && strength > 0);
        if (rain && local && submitted) result.put("status", "observed");
        else result.put("reason", "No matching local decision and Physics Mod particle submission");
        finished.complete(null);
    }

    private long delta(String key) {
        return ((Number) during.get(key)).longValue() - ((Number) before.get(key)).longValue();
    }
}
