package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceScaleAudit;
import com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Only compiled by surface/probe.init.gradle. Exercise real entity ticks and saved chunk markers. */
@EventBusSubscriber(modid = "terrain_diffusion_mc", bus = EventBusSubscriber.Bus.GAME)
public final class SurfaceRiverProbe {
    private record Sample(int x, int z, int bed, int water, String material, boolean ice, double vx, double vz) {}
    private static final Map<String, Object> report = new LinkedHashMap<>();
    private static ChunkPos target;
    private static final List<ChunkPos> sites = new ArrayList<>(), forced = new ArrayList<>();
    private static final java.util.Set<BlockPos> centers = new java.util.HashSet<>();
    private static Map<BlockPos, Integer> expected;
    private static RealismAudit realism;
    private static BiomeSurvey biomeSurvey;
    private static int tickingTicks, elapsed;
    private static ItemEntity item;
    private static Vec3 origin, direction;

    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if (System.getProperty("td.surfaceWindow") != null && event.getLevel() instanceof ServerLevel level)
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, level.getServer());
    }

    @SubscribeEvent public static void start(ServerStartedEvent event) {
        String phase = System.getProperty("td.surfaceAudit");
        if (phase == null) return;
        var level = event.getServer().overworld();
        report.put("phase", phase);
        report.put("seed", level.getSeed());
        report.put("scale", WorldScaleManager.getCurrentScale());
        report.put("naturalProfile", WorldScaleManager.naturalTerrainProfile());
        try {
            if (!WorldSurfaceRiverState.enabled(level)) throw new AssertionError("surface rivers disabled");
            report.put("version", WorldSurfaceRiverState.version(level));
            var active = level.getChunkSource().getGenerator().getBiomeSource();
            var td = TerrainDiffusionBiomeSources.find(active);
            report.put("habitatRevision", td == null ? 0 : td.habitatRevision());
            HabitatAudit.begin(level);
            if (Boolean.getBoolean("td.streamsProbe.habitatTrace"))
                report.put("habitatCodec", HabitatCodecAudit.check(level.registryAccess()));
            if (td != null && td.independentBiomes()) {
                report.put("biomeSource", active.getClass().getName());
                report.put("independentPalette", active.possibleBiomes().stream()
                        .map(b -> b.unwrapKey().orElseThrow().location().toString()).sorted().toList());
            }
            report.put("structures", level.getServer().getWorldData().worldGenOptions().generateStructures());
            String surveyFile = System.getProperty("td.biomeSurvey");
            if (surveyFile != null) {
                if (td == null || !td.independentBiomes()) throw new AssertionError("independent biomes required");
                biomeSurvey = BiomeSurvey.begin(level, report, surveyFile);
                return;
            }
            String window = System.getProperty("td.surfaceWindow");
            if (window != null) {
                Thread.ofPlatform().daemon().name("td-river-tile-audit").start(() -> {
                    try {
                        var survey = InfiniteRiverAudit.run(level, window, report);
                        level.getServer().execute(() -> {
                            try {
                                sites.addAll(survey.sites());
                                expected = survey.expected();
                                target = sites.getFirst();
                                report.put("chunk", List.of(target.x, target.z));
                                realism = survey.realism();
                                forceSites(level, survey.curves());
                                centers.removeAll(survey.stillWater());
                                if (realism != null) for (var pos : realism.extraSites())
                                    if (level.setChunkForced(pos.x, pos.z, true)) forced.add(pos);
                            } catch (Throwable failure) {
                                finish(level, failure);
                            }
                        });
                    } catch (Throwable failure) {
                        level.getServer().execute(() -> finish(level, failure));
                    }
                });
                return;
            }
            var plan = SurfaceRiverService.plan(level);
            List<RiverGeometry.Segment> segments = plan.segments();
            report.put("plan", segments);
            var curves = segments.stream().map(plan::path).toList();
            report.put("curves", curves);
            report.put("longestMainstem", plan.longestMainstem());
            report.put("longestCenterline", plan.longestCenterline());
            if (phase.equals("fresh")) report.put("projected", SurfaceScaleAudit.measure(level));
            Map<Integer, Integer> water = new java.util.HashMap<>();
            for (var s : segments) {
                if (s.water1() < s.water2()) throw new AssertionError("uphill segment " + s);
                water.merge(s.source(), s.water1(), SurfaceRiverProbe::sameHeight);
                water.merge(s.target(), s.water2(), SurfaceRiverProbe::sameHeight);
            }
            var widest = segments.stream().filter(s -> Math.min(s.water1(), s.water2()) > 62)
                    .max(Comparator.comparingDouble(s -> Math.min(s.width1(), s.width2())))
                    .orElseThrow(() -> new AssertionError("no inland channel"));
            target = new ChunkPos(widest.x1() >> 4, widest.z1() >> 4);
            report.put("chunk", List.of(target.x, target.z));
            sites.add(target);
            // Include the highest headwater and the largest departure from a straight reach.
            var high = segments.stream().max(Comparator.comparingInt(RiverGeometry.Segment::water1)).orElseThrow();
            var head = new ChunkPos(high.x1() >> 4, high.z1() >> 4);
            if (!sites.contains(head)) sites.add(head);
            ChunkPos bend = null;
            double best = -1;
            for (var s : segments) {
                double dx = s.x2() - s.x1(), dz = s.z2() - s.z1();
                for (var p : plan.path(s)) {
                    var pos = new ChunkPos((int) Math.round(p.x()) >> 4, (int) Math.round(p.z()) >> 4);
                    double offset = Math.abs(dx * (p.z()-s.z1()) - dz * (p.x()-s.x1())) / Math.hypot(dx, dz);
                    if (p.water() > 62 && !sites.contains(pos) && offset > best) {
                        best = offset;
                        bend = pos;
                    }
                }
            }
            if (bend != null) sites.add(bend);
            forceSites(level, curves);
        } catch (Throwable failure) {
            finish(level, failure);
        }
    }

    // Count actual channel axes too. A current-only check could miss skipped columns.
    private static void forceSites(ServerLevel level, List<List<RiverGeometry.PathPoint>> curves) {
        for (var path : curves) {
            for (int i = 1; i < path.size(); i++) {
                var a = path.get(i-1);
                var b = path.get(i);
                if (b.water() > a.water() + 1e-8) throw new AssertionError("uphill curve " + a);
                int steps = Math.max(1, (int) Math.ceil(2 * Math.hypot(b.x()-a.x(), b.z()-a.z())));
                for (int j = 0; j <= steps; j++) {
                    double f = (double) j / steps;
                    int x = (int) Math.round(a.x() + (b.x()-a.x()) * f);
                    int z = (int) Math.round(a.z() + (b.z()-a.z()) * f);
                    if (sites.contains(new ChunkPos(x >> 4, z >> 4))) centers.add(new BlockPos(x, 0, z));
                }
            }
        }
        report.put("sites", sites.stream().map(pos -> List.of(pos.x, pos.z)).toList());
        for (var pos : sites) if (level.setChunkForced(pos.x, pos.z, true)) forced.add(pos);
        System.out.println("[TD-SURFACE] " + curves.size() + " segments, sites " + sites);
    }

    private static int sameHeight(int a, int b) {
        if (a != b) throw new AssertionError("junction levels differ");
        return a;
    }

    private static List<Sample> measure(ServerLevel level, ChunkPos target) {
        var chunk = level.getChunkSource().getChunkNow(target.x, target.z);
        if (chunk == null) throw new AssertionError("missing forced chunk");
        var samples = new ArrayList<Sample>();
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
            var entry = SurfaceRiverCurrents.get(chunk, x, z);
            if (entry == null) continue;
            var pos = new BlockPos(target.getMinBlockX()+x, entry.waterY(), target.getMinBlockZ()+z);
            var bed = level.getBlockState(pos.atY(entry.bedY()));
            if (!bed.blocksMotion()) throw new AssertionError("open bed " + pos);
            // The vanilla freeze feature can replace the top water block after carving.
            // Still require liquid (and downstream flow) everywhere beneath that single cap.
            boolean ice = level.getBlockState(pos).is(Blocks.ICE);
            int liquidTop = entry.waterY() - (ice ? 1 : 0);
            Vec3 flow = Vec3.ZERO;
            for (int y = entry.bedY()+1; y <= liquidTop; y++) {
                if (!level.getFluidState(pos.atY(y)).is(FluidTags.WATER))
                    throw new AssertionError("dry current " + pos.atY(y));
                flow = level.getFluidState(pos.atY(y)).getFlow(level, pos.atY(y));
                if (!(flow.x*entry.flowX() + flow.z*entry.flowZ() > 0))
                    throw new AssertionError("missing/reversed current " + pos.atY(y) + " " + flow);
            }
            samples.add(new Sample(pos.getX(), pos.getZ(), entry.bedY(), entry.waterY(),
                    BuiltInRegistries.BLOCK.getKey(bed.getBlock()).toString(), ice, flow.x, flow.z));
        }
        if (samples.isEmpty()) throw new AssertionError("no surface markers in " + target);
        return samples;
    }

    private static List<Sample> measureSites(ServerLevel level) {
        var samples = new ArrayList<Sample>();
        for (var site : sites) samples.addAll(measure(level, site));
        var missing = new java.util.HashSet<>(centers);
        for (var s : samples) missing.remove(new BlockPos(s.x, 0, s.z));
        if (!missing.isEmpty()) throw new AssertionError("unmarked channel center " + missing.iterator().next());
        if (expected != null) {
            for (var s : samples) {
                var pos = new BlockPos(s.x, s.water, s.z);
                if (!Integer.valueOf(s.bed).equals(expected.get(pos)))
                    throw new AssertionError("channel does not match the plan " + pos);
            }
            if (expected.size() != samples.size())
                throw new AssertionError("planned " + expected.size() + " wet columns, got " + samples.size());
        }
        return samples;
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        if (target == null && biomeSurvey == null) return;
        var level = event.getServer().overworld();
        try {
            if (biomeSurvey != null) {
                if (biomeSurvey.tick(level)) finish(level, null);
                return;
            }
            if (++elapsed > 2400) throw new AssertionError("chunk tick timeout");
            for (var pos : sites) if (!level.getChunkSource().isPositionTicking(pos.toLong())
                    || !level.isPositionEntityTicking(new BlockPos(pos.getMiddleBlockX(), 64, pos.getMiddleBlockZ()))) return;
            if (realism != null) for (var pos : realism.extraSites())
                if (!level.getChunkSource().isPositionTicking(pos.toLong())
                        || !level.isPositionEntityTicking(new BlockPos(pos.getMiddleBlockX(), 64, pos.getMiddleBlockZ()))) return;
            if (tickingTicks++ == 0) {
                HabitatAudit.sample(level, null, "initial");
                if (realism != null) realism.start(level,report);
                var samples = measureSites(level);
                report.put("initialCount", samples.size());
                var best = samples.stream().filter(s -> !s.ice && (s.x >> 4) == target.x && (s.z >> 4) == target.z)
                        .max(Comparator.comparingDouble(s ->
                        32 * (s.water - s.bed) - Math.hypot(s.x - target.getMiddleBlockX(), s.z - target.getMiddleBlockZ()))).orElseThrow();
                origin = new Vec3(best.x + .5, best.water + .25, best.z + .5);
                direction = new Vec3(best.vx, 0, best.vz).normalize();
                item = new ItemEntity(level, origin.x, origin.y, origin.z, new ItemStack(Items.FLINT));
                item.setDeltaMovement(Vec3.ZERO);
                if (!level.addFreshEntity(item)) throw new AssertionError("item spawn failed");
            }
            if (tickingTicks == 21) {
                double projection = item.position().subtract(origin).dot(direction);
                report.put("projection", projection);
                if (item.isRemoved() || !(projection > 0)) throw new AssertionError("no downstream displacement");
                item.discard();
            }
            if (tickingTicks >= 101) {
                HabitatAudit.sample(level, null, "tick100");
                report.put("tickingTicks", tickingTicks - 1);
                report.put("samples", measureSites(level));
                report.put("checkedCenters", centers.size());
                if (realism != null) realism.finish(level,report);
                if (WorldSurfaceRiverState.version(level) >= 3) {
                    report.put("metrics", SurfaceRiverService.metrics(level));
                    report.put("placementDiagnostics", com.github.xandergos.terraindiffusionmc.world.structure
                            .StructurePlacementRuntime.diagnostics());
                }
                finish(level, null);
            }
        } catch (Throwable failure) {
            finish(level, failure);
        }
    }

    private static void finish(ServerLevel level, Throwable failure) {
        var server = level.getServer();
        if (biomeSurvey != null) {
            try { biomeSurvey.close(level); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            biomeSurvey = null;
        }
        try {
            HabitatAudit.finish(report);
            if (item != null && !item.isRemoved()) item.discard();
            for (var pos : forced) level.setChunkForced(pos.x, pos.z, false);
            target = null;
            if (failure != null) {
                report.put("failure", failure.toString());
                failure.printStackTrace();
            }
            report.put("success", failure == null);
            var path = server.getWorldPath(LevelResource.ROOT).resolve("surface-" + report.get("phase") + ".json");
            Files.writeString(path, new GsonBuilder().setPrettyPrinting().create().toJson(report));
        } catch (Exception error) {
            error.printStackTrace();
        } finally {
            server.halt(false);
        }
    }
}
