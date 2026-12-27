package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.AtmosphereSync;
import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FogType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;

/** Accept only negotiated profile-3 snapshots for the current client level. No server or model lookups. */
@EventBusSubscriber(modid = TerrainDiffusionMc.FML_MOD_ID, value = Dist.CLIENT)
public final class LocalAtmosphere {
    private LocalAtmosphere() {}
    private static ClientLevel owner;
    private static AtmosphereSync region;
    private static AtmosphereMath.Air air;
    private static int age;
    private static double driftX, driftZ;
    private static final boolean TRACE = Boolean.getBoolean("td.weather.trace");
    private static boolean tracedIris;
    private static long packets, rainCalls, snowCalls, dryCalls, fogCalls, humidityCalls, irisPhaseCalls;
    private static long particleRain, particleSnow, particleOverrides;
    private static float fogNear, fogStart, fogRain, irisHumidity;
    private static long fogTime;
    private static String irisPhase = "unobserved";
    private static int maxSnowColumns, maxSnowX, maxSnowZ;

    /** Optional diagnostics read on the client thread. Counters report actual hooks, never request a render. */
    public static java.util.Map<String, Object> traceSnapshot() {
        if (!TRACE || !active()) return java.util.Map.of("active", false);
        var values = new java.util.LinkedHashMap<String, Object>();
        values.put("active", true);
        values.put("packets", packets);
        values.put("scale", region.scale());
        values.put("x", region.x());
        values.put("z", region.z());
        values.put("ageTicks", age);
        values.put("humidity", air.humidity());
        values.put("windX", air.windX());
        values.put("windZ", air.windZ());
        values.put("pooling", air.pooling());
        values.put("rainFactor", air.rainFactor());
        int rain = 0, snow = 0;
        for (long row : region.phase()) {
            rain += Long.bitCount(row & 0x5555555555555555L);
            snow += Long.bitCount(row & 0xAAAAAAAAAAAAAAAAL);
        }
        values.put("rainColumns", rain);
        values.put("snowColumns", snow);
        values.put("fallbackColumns", 1024 - rain - snow);
        values.put("centrePhase", AtmosphereMath.phase(region.phase(), 0, 0));
        values.put("particleRainChecks", particleRain);
        values.put("particleSnowChecks", particleSnow);
        values.put("particleOverrides", particleOverrides);
        values.put("maxPacketSnowColumns", maxSnowColumns);
        if (maxSnowColumns > 0) {
            values.put("maxPacketSnowCentreX", maxSnowX);
            values.put("maxPacketSnowCentreZ", maxSnowZ);
        }
        values.put("rainCalls", rainCalls);
        values.put("snowCalls", snowCalls);
        values.put("dryCalls", dryCalls);
        values.put("fogCalls", fogCalls);
        if (fogCalls > 0) {
            values.put("fogOriginalNear", fogNear);
            values.put("fogLocalNear", fogStart);
            values.put("fogDayTime", fogTime);
            values.put("fogRain", fogRain);
        }
        values.put("irisHumidityCalls", humidityCalls);
        if (humidityCalls > 0) values.put("irisHumidity", irisHumidity);
        values.put("irisPhaseCalls", irisPhaseCalls);
        values.put("irisPhase", irisPhase);
        return values;
    }

    public static void receive(ICommonPacketListener listener, AtmosphereSync message) {
        var game = Minecraft.getInstance();
        var level = game.level;
        if (level == null || level.dimension() != Level.OVERWORLD || listener != game.getConnection()
                || message.scale() < 1 || message.scale() > 6 || message.phase().length != 32
                || !message.air().valid()) return;
        if (owner != level) {
            owner = level;
            air = message.air();
            driftX = driftZ = 0;
            tracedIris = false;
            if (TRACE) {
                packets = rainCalls = snowCalls = dryCalls = fogCalls = humidityCalls = irisPhaseCalls = 0;
                maxSnowColumns = 0;
                particleRain = particleSnow = particleOverrides = 0;
                irisPhase = "unobserved";
            }
            if (TRACE) com.mojang.logging.LogUtils.getLogger().info(
                    "TD weather profile=3 scale={} synced at {},{} air={}",
                    message.scale(), message.x(), message.z(), air);
        }
        age = 0;
        region = message;
        if (TRACE) {
            packets++;
            int snow = 0;
            for (long row : message.phase()) snow += Long.bitCount(row & 0xAAAAAAAAAAAAAAAAL);
            if (snow > maxSnowColumns) {
                maxSnowColumns = snow;
                maxSnowX = message.x();
                maxSnowZ = message.z();
            }
        }
    }

    @SubscribeEvent
    public static void advance(ClientTickEvent.Post event) {
        if (owner == null) return;
        var game = Minecraft.getInstance();
        if (game.level != owner || !game.isPaused() && ++age > 100) {
            owner = null;
            region = null;
            air = null;
            return;
        }
        if (game.isPaused()) return;
        air = air.approach(region.air(), .075f);
        // The renderer samples the texture at cameraX + ticks * .03. Moving a cloud east
        // therefore needs a negative sampling offset as well as cancellation of the stock drift.
        driftX -= .03 * (air.windX() + 1);
        driftZ -= .03 * air.windZ();
    }

    public static boolean active() {
        return owner != null && owner == Minecraft.getInstance().level;
    }

    public static boolean particleWarmth(boolean original, boolean precipitation, BlockPos pos) {
        if (!active()) return original;
        int phase = WeatherParticleScope.phase(precipitation, region.phase(),
                pos.getX() - region.x(), pos.getZ() - region.z());
        if (phase != 1 && phase != 2) return original;
        boolean warm = phase == 1;
        if (TRACE) {
            if (warm) particleRain++;
            else particleSnow++;
            if (warm != original) particleOverrides++;
        }
        return warm;
    }

    public static double cloudsX(double x) { return active() ? x + driftX : x; }
    public static double cloudsZ(double z) { return active() ? z + driftZ : z; }

    public static float cloudHeight(float original) {
        if (!Float.isFinite(original) || !active()) return original;
        return Math.min(owner.getMaxBuildHeight() - 16, air.cloudHeight(owner.getRainLevel(1), region.scale()));
    }

    public static float rain(Level level, float original) {
        return level == owner && air != null ? original * air.rainFactor() : original;
    }

    public static float humidity(float original) {
        if (TRACE && active()) {
            humidityCalls++;
            irisHumidity = air.humidity();
        }
        if (TRACE && !tracedIris && active()) {
            tracedIris = true;
            com.mojang.logging.LogUtils.getLogger().info(
                    "TD weather Iris humidity original={} local={}", original, air.humidity());
        }
        return active() ? air.humidity() : original;
    }

    public static Biome.Precipitation precipitation(Biome.Precipitation original, BlockPos pos) {
        var result = phase(original, pos);
        if (TRACE && active()) {
            if (result == Biome.Precipitation.SNOW) snowCalls++;
            else if (result == Biome.Precipitation.RAIN) rainCalls++;
            else dryCalls++;
        }
        return result;
    }

    public static Biome.Precipitation irisPrecipitation(Biome.Precipitation original, BlockPos pos) {
        var result = phase(original, pos);
        if (TRACE && active()) {
            irisPhaseCalls++;
            irisPhase = result.name();
        }
        return result;
    }

    private static Biome.Precipitation phase(Biome.Precipitation original, BlockPos pos) {
        if (original == Biome.Precipitation.NONE || !active()) return original;
        return switch (AtmosphereMath.phase(region.phase(), pos.getX() - region.x(), pos.getZ() - region.z())) {
            case 1 -> Biome.Precipitation.RAIN;
            case 2 -> Biome.Precipitation.SNOW;
            default -> original;
        };
    }

    @SubscribeEvent
    public static void color(ViewportEvent.ComputeFogColor event) {
        if (!active() || event.getCamera().getFluidInCamera() != FogType.NONE) return;
        float dry = 1 - air.humidity(), frost = air.frost(), forest = air.canopy() * (1 - frost);
        event.setRed(event.getRed() * (1 - .065f * forest - .08f * frost));
        event.setGreen(event.getGreen() * (1 - .035f * dry - .02f * frost));
        event.setBlue(event.getBlue() * (1 - .11f * dry - .035f * forest));
    }

    @SubscribeEvent
    public static void fog(ViewportEvent.RenderFog event) {
        if (!active() || event.getMode() != FogRenderer.FogMode.FOG_TERRAIN || event.getType() != FogType.NONE
                || event.getNearPlaneDistance() < 24 || event.isCanceled()) return;
        float mist = air.fog(owner.getDayTime(), owner.getRainLevel((float) event.getPartialTick()),
                (float) event.getCamera().getPosition().y(), region.scale());
        if (mist <= .01f) return;
        float near = event.getNearPlaneDistance();
        event.scaleNearPlaneDistance(1 - mist);
        event.setCanceled(true);
        if (TRACE) {
            fogCalls++;
            fogNear = near;
            fogStart = event.getNearPlaneDistance();
            fogTime = owner.getDayTime();
            fogRain = owner.getRainLevel((float) event.getPartialTick());
        }
    }
}
