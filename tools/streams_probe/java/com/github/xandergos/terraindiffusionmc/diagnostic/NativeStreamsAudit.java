package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Read only public Reflowing v1 interfaces, without linking the optional mod in 2.x fixtures. */
final class NativeStreamsAudit {
    private static final int RADIUS = 2048, SAMPLE = 4;
    private final int sea;
    private static final System.Logger LOG = System.getLogger("TerrainDiffusionNativeStreams");
    private final Object streams, plates;
    private final Method planAt, inChannel, waterY, width, distance, flowX, flowZ;
    private final JsonObject survey = new JsonObject();
    private Sample center;
    final Set<ChunkPos> selected = new LinkedHashSet<>();

    private static Class<?> api(String name) throws ClassNotFoundException {
        return Class.forName("dev.reflowing.api.v1." + name);
    }

    NativeStreamsAudit(ServerLevel level, ChunkPos origin) {
        sea = level.getSeaLevel();
        try {
            Object core = api("Reflowing").getMethod("api").invoke(null);
            Class<?> service = api("ReflowingApi");
            if (!(boolean) service.getMethod("streamsCarved").invoke(core))
                throw new IllegalStateException("Streams carving disabled");
            Object waters = service.getMethod("waters", ServerLevel.class).invoke(core, level);
            // waters(ServerLevel) is a lookup only. With no spawn chunks, let a normal
            // FULL request initialize the planner in world generation, never in the event.
            survey.addProperty("generatedCenterForStartup", waters == null);
            if (waters == null) {
                LOG.log(System.Logger.Level.INFO, "Initializing Reflowing through FULL chunk " + origin);
                level.getChunk(origin.x, origin.z);
                waters = service.getMethod("waters", ServerLevel.class).invoke(core, level);
                if (waters == null) throw new IllegalStateException("No Reflowing service after center chunk generation");
            }
            streams = api("Waters").getMethod("streams").invoke(waters);
            plates = api("Waters").getMethod("plates").invoke(waters);
            Object shape = api("Waters").getMethod("shape").invoke(waters);
            for (String field : List.of("maxWidth", "streamDepth", "bankWidth"))
                survey.addProperty(field, (double) api("ChannelShape").getMethod(field).invoke(shape));
            planAt = api("Streams").getMethod("planAt", int.class, int.class);
            Class<?> plan = api("StreamPlan");
            inChannel = plan.getMethod("inChannel");
            waterY = plan.getMethod("waterSurfaceY");
            width = plan.getMethod("width");
            distance = plan.getMethod("distance");
            flowX = plan.getMethod("flowDirX");
            flowZ = plan.getMethod("flowDirZ");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Reflowing v1 service unavailable", e);
        }
    }

    private record Sample(int x, int z, int y, double width, double distance, double dx, double dz) {}

    private Sample inland(int x, int z) {
        try {
            Object p = planAt.invoke(streams, x, z);
            if (p == null || !(boolean) inChannel.invoke(p)) return null;
            int y = (int) waterY.invoke(p);
            if (y <= sea) return null;
            return new Sample(x, z, y, (double) width.invoke(p), (double) distance.invoke(p),
                    (double) flowX.invoke(p), (double) flowZ.invoke(p));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read Streams plan at " + x + "," + z, e);
        }
    }

    // Follow both directions from the widest sampled point. This is a bounded
    // connected reach estimate, never a claim about the whole source-to-sea route.
    private double trace(Sample point, int direction, int cx, int cz, Set<Long> visited) {
        double length = 0;
        for (int i = 0; i < 1024; i++) {
            double speed = Math.hypot(point.dx, point.dz);
            if (!(speed > 0)) break;
            double dx = direction * point.dx / speed, dz = direction * point.dz / speed;
            Sample next = null;
            for (int offset = -2; offset <= 2; offset++) {
                int x = point.x + (int) Math.round(SAMPLE * dx - offset * dz);
                int z = point.z + (int) Math.round(SAMPLE * dz + offset * dx);
                if (Math.abs(x - cx) > RADIUS || Math.abs(z - cz) > RADIUS) continue;
                Sample candidate = inland(x, z);
                if (candidate != null && (next == null || candidate.distance < next.distance)) next = candidate;
            }
            if (next == null || !visited.add(ChunkPos.asLong(next.x, next.z))) break;
            length += Math.hypot(next.x - point.x, next.z - point.z);
            point = next;
        }
        return length;
    }

    String discover(ChunkPos origin, int limit, int timeoutSeconds) throws Exception {
        int cx = origin.getMinBlockX(), cz = origin.getMinBlockZ();
        // planAt can build an absent plate synchronously. Wait on the probe thread
        // for all plates touching the transects before querying any column.
        Class<?> type = api("Plates");
        Object refs = type.getMethod("touchingBox", int.class, int.class, int.class, int.class)
                .invoke(plates, cx - RADIUS, cz - RADIUS, cx + RADIUS, cz + RADIUS);
        int count = java.lang.reflect.Array.getLength(refs);
        survey.addProperty("surveyPlates", count);
        if (count == 0) throw new IllegalStateException("Reflowing returned no plates for survey area");
        Class<?> plateArray = api("PlateRef").arrayType();
        Method ready = type.getMethod("ready", plateArray);
        if (!(boolean) ready.invoke(plates, refs)) {
            LOG.log(System.Logger.Level.INFO, "Waiting for " + count + " Reflowing plates around " + origin);
            try {
                var future = (CompletableFuture<?>) type.getMethod("whenReady", plateArray).invoke(plates, refs);
                future.get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                throw new IllegalStateException("Reflowing whenReady timed out after " + timeoutSeconds
                        + " seconds for " + count + " plates around " + origin, e);
            } catch (java.util.concurrent.ExecutionException | java.lang.reflect.InvocationTargetException e) {
                throw new IllegalStateException("Reflowing whenReady failed for " + count
                        + " plates around " + origin + ": " + e.getCause(), e);
            }
            if (!(boolean) ready.invoke(plates, refs))
                throw new IllegalStateException("Reflowing survey plates are not ready");
        }
        survey.addProperty("platesReady", true);
        LOG.log(System.Logger.Level.INFO, "Reflowing plates ready=" + count + ", samples=0");
        JsonArray lines = new JsonArray();
        Sample best = null;
        int crossings = 0, sampled = 0, channel = 0;
        // Plan queries only. Defer all FULL chunk requests to the normal probe loop.
        for (boolean alongX : List.of(true, false)) {
            for (int offset = -RADIUS; offset <= RADIUS; offset += 512) {
                JsonArray spans = new JsonArray();
                int span = 0;
                for (int t = -RADIUS; t < RADIUS; t += SAMPLE) {
                    Sample p = inland(cx + (alongX ? t : offset), cz + (alongX ? offset : t));
                    sampled++;
                    if (p != null) {
                        span += SAMPLE;
                        channel++;
                        if (Math.hypot(p.dx, p.dz) > 0 && (best == null || p.width > best.width
                                || p.width == best.width && p.distance < best.distance))
                            best = p;
                    } else if (span > 0) {
                        spans.add(span);
                        span = 0;
                    }
                }
                if (span > 0) spans.add(span);
                crossings += spans.size();
                JsonObject line = new JsonObject();
                line.addProperty("axis", alongX ? "X" : "Z");
                line.addProperty("offset", offset);
                line.add("sampledSpans", spans);
                lines.add(line);
            }
        }
        survey.addProperty("event", "native_streams_survey");
        survey.addProperty("centerX", cx);
        survey.addProperty("centerZ", cz);
        survey.addProperty("seaLevel", sea);
        survey.addProperty("step", SAMPLE);
        survey.addProperty("radius", RADIUS);
        survey.addProperty("samples", sampled);
        survey.addProperty("channelSamples", channel);
        survey.addProperty("crossings", crossings);
        survey.add("lines", lines);
        if (best != null) {
            // The widest transect hit can be at a bank. Move toward the local axis first.
            center = best;
            double speed = Math.hypot(best.dx, best.dz);
            for (int i = -32; i <= 32; i++) {
                int x = best.x - (int) Math.round(i * best.dz / speed);
                int z = best.z + (int) Math.round(i * best.dx / speed);
                if (Math.abs(x - cx) > RADIUS || Math.abs(z - cz) > RADIUS) continue;
                Sample p = inland(x, z);
                if (p != null && p.distance < center.distance && Math.hypot(p.dx, p.dz) > 0) center = p;
            }
            best = center;
            Set<Long> visited = new HashSet<>();
            visited.add(ChunkPos.asLong(best.x, best.z));
            survey.addProperty("tracedBlocks", trace(best, 1, cx, cz, visited) + trace(best, -1, cx, cz, visited));
            survey.addProperty("planWidth", best.width);
            survey.addProperty("plannedFullWidthBlocks", 2 * best.width);
            survey.addProperty("x", best.x);
            survey.addProperty("z", best.z);
            // Prefer chunks nearest the chosen river point, even at negative coordinates.
            List<ChunkPos> nearby = new ArrayList<>();
            for (int x = (best.x >> 4) - 2; x <= (best.x >> 4) + 2; x++)
                for (int z = (best.z >> 4) - 2; z <= (best.z >> 4) + 2; z++)
                    nearby.add(new ChunkPos(x, z));
            Sample anchor = best;
            nearby.sort(java.util.Comparator.comparingDouble(c ->
                    Math.hypot(c.getMinBlockX() + 7.5 - anchor.x, c.getMinBlockZ() + 7.5 - anchor.z)));
            selected.addAll(nearby.subList(0, limit));
        }
        survey.addProperty("status", best == null ? "no_inland_channel" : "selected");
        return survey.toString();
    }

    String inspect(ServerLevel level, List<ChunkPos> chunks, long ticks) {
        if (ticks < 100 || !selected.equals(new HashSet<>(chunks)))
            throw new IllegalStateException("Incomplete native Streams settlement");
        int planned = 0, wet = 0;
        JsonArray positions = new JsonArray();
        for (ChunkPos pos : chunks) {
            positions.add(pos.x + "," + pos.z);
            var chunk = level.getChunk(pos.x, pos.z);
            for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                    Sample plan = inland(x, z);
                    if (plan == null) continue;
                    planned++;
                    if (chunk.getFluidState(new BlockPos(x, plan.y, z)).is(FluidTags.WATER)) wet++;
                }
            }
        }
        // A one-block step along the dominant axis visits each column once.
        double scale = Math.max(Math.abs(center.dx), Math.abs(center.dz));
        boolean centerWet = level.getFluidState(new BlockPos(center.x, center.y, center.z)).is(FluidTags.WATER);
        int steps = centerWet ? 1 : 0;
        boolean clipped = false;
        if (centerWet) for (int sign : new int[] {-1, 1}) {
            for (int i = sign; ; i += sign) {
                int x = center.x - (int) Math.round(i * center.dz / scale);
                int z = center.z + (int) Math.round(i * center.dx / scale);
                if (!selected.contains(new ChunkPos(x >> 4, z >> 4))) {
                    clipped = true;
                    break;
                }
                if (!level.getFluidState(new BlockPos(x, center.y, z)).is(FluidTags.WATER)) break;
                steps++;
            }
        }
        JsonObject result = new JsonObject();
        result.addProperty("event", "native_streams_water");
        result.addProperty("status", centerWet && 2 * wet > planned ? "passed" : "missing_water");
        result.addProperty("centerWet", centerWet);
        result.addProperty("centerY", center.y);
        result.addProperty("wetFraction", planned > 0 ? (double) wet / planned : 0);
        result.addProperty("wetWidthBlocks", steps * Math.hypot(center.dx, center.dz) / scale);
        result.addProperty("widthClipped", clipped);
        result.addProperty("settledTicks", ticks);
        result.addProperty("plannedInlandColumns", planned);
        result.addProperty("waterAtPlannedY", wet);
        result.add("chunks", positions);
        return result.toString();
    }
}
