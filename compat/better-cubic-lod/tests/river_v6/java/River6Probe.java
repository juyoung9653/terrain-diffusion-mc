package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.google.gson.Gson;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.ICubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = "terrain_diffusion_mc", bus = EventBusSubscriber.Bus.GAME)
public final class River6Probe {
    private static final long SEED = Long.getLong("td.river6.Seed", 2167454744120196420L);
    private static final int CENTER_X = Integer.getInteger("td.river6.CenterX", -1889);
    private static final int CENTER_Z = Integer.getInteger("td.river6.CenterZ", -1983);
    private static final Integer EXPECTED_BED = Integer.getInteger("td.river6.BedY");
    private static final Integer EXPECTED_WATER = Integer.getInteger("td.river6.WaterY");
    private static final int SETTLED_TICKS = 120;
    private static final int SLAB_SCOUT_COLUMNS = 4;

    private record Point(int x, int z, int bed, int top, int distance) {}
    private record Plan(Point first, Point ordinary, int radius, List<Point> slabSites) {
        List<Point> sites() {
            var sites = new ArrayList<Point>();
            sites.add(first);
            sites.add(ordinary);
            sites.addAll(slabSites);
            return sites;
        }
    }
    private record Window(ChunkPos column, int low, int high, UUID ticket) {}
    private record Sample(int x, int z, int bed, int top, String bedBlock, String surfaceBlock,
                          String bedBiome, boolean source, boolean uninterrupted, double flowX, double flowZ,
                          double liveFlowX, double liveFlowY, double liveFlowZ) {}
    private record Land(int x, int y, int z, String block) {}
    private record Slab(int x, int y, int z, int waterY, String block, boolean generated, boolean source,
                        double flowX, double flowZ, double liveFlowX, double liveFlowY, double liveFlowZ) {}
    private record Capture(List<Sample> water, List<Land> land, List<Slab> underwaterSlabs,
                           int missingCurrents, int tick) {}

    private River6Probe() {}

    @SubscribeEvent
    public static void load(LevelEvent.Load event) {
        if (Boolean.getBoolean("td.river6.probe") && event.getLevel() instanceof ServerLevel level) {
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, level.getServer());
        }
    }

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        if (!Boolean.getBoolean("td.river6.probe")) return;
        var worker = new Thread(() -> run(event.getServer()), "td-river6-probe");
        worker.setDaemon(true);
        worker.start();
    }

    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }

    private static CubicServerLevel cubic(ServerLevel level) {
        return Objects.requireNonNull(((ICubicServerLevel) (Object) level).bcc$cubic(), "Cubic overworld is inactive");
    }

    private static Plan plan(int seaLevel, boolean requireSlabs) {
        for (int radius : new int[] {64, 128, 256, 384}) {
            var wet = new ArrayList<Point>();
            var inland = new ArrayList<Point>();
            var steps = new ArrayList<Point>();
            for (int cz = (CENTER_Z - radius) >> 4; cz <= (CENTER_Z + radius) >> 4; cz++) {
                for (int cx = (CENTER_X - radius) >> 4; cx <= (CENTER_X + radius) >> 4; cx++) {
                    var tile = LocalTerrainProvider.getOrogenyWaterTile(cx << 4, cz << 4);
                    if (tile == null) continue;
                    for (int z = cz << 4; z < (cz + 1) << 4; z++) {
                        for (int x = cx << 4; x < (cx + 1) << 4; x++) {
                            int dist = (x - CENTER_X) * (x - CENTER_X) + (z - CENTER_Z) * (z - CENTER_Z);
                            if (dist > radius * radius) continue;
                            int r = z - tile.minZ, c = x - tile.minX;
                            int bed = tile.surfaceY[r][c], top = tile.waterY[r][c];
                            if (bed == Short.MIN_VALUE || top <= bed || tile.isLake[r][c]) continue;
                            var point = new Point(x, z, bed, top, dist);
                            wet.add(point);
                            if (top > seaLevel) inland.add(point);
                            int step = bed + 1;
                            if (requireSlabs && top > step && (tile.surfaceY[r-1][c] >= step || tile.surfaceY[r+1][c] >= step
                                    || tile.surfaceY[r][c-1] >= step || tile.surfaceY[r][c+1] >= step)) steps.add(point);
                        }
                    }
                }
            }
            if (wet.isEmpty()) continue;
            var first = wet.stream().min(Comparator.comparingInt(Point::distance)).orElseThrow();
            var ordinary = inland.stream().filter(p -> separate(first, p))
                    .min(Comparator.comparingInt(Point::distance)).orElse(null);
            if (ordinary == null) continue;
            if (!requireSlabs) return new Plan(first, ordinary, radius, List.of());
            var selected = new ArrayList<Point>();
            var columns = new HashSet<ChunkPos>();
            columns.add(new ChunkPos(first.x >> 4, first.z >> 4));
            columns.add(new ChunkPos(ordinary.x >> 4, ordinary.z >> 4));
            steps.sort(Comparator.comparingInt(Point::distance));
            for (var step : steps) {
                if (columns.add(new ChunkPos(step.x >> 4, step.z >> 4))) selected.add(step);
                if (selected.size() == SLAB_SCOUT_COLUMNS) return new Plan(first, ordinary, radius, selected);
            }
        }
        throw new IllegalStateException("Could not find two selected river reaches within 384 blocks");
    }

    private static boolean separate(Point a, Point b) {
        int dx = a.x - b.x, dz = a.z - b.z;
        return dx * dx + dz * dz >= 32 * 32;
    }

    private static Window request(ServerLevel level, Point point) {
        var column = new ChunkPos(point.x >> 4, point.z >> 4);
        var tile = LocalTerrainProvider.getOrogenyWaterTile(column.getMinBlockX(), column.getMinBlockZ());
        int minY = point.bed, maxY = point.top;
        for (int z = column.getMinBlockZ(); z <= column.getMaxBlockZ(); z++) {
            for (int x = column.getMinBlockX(); x <= column.getMaxBlockX(); x++) {
                int r = z - tile.minZ, c = x - tile.minX;
                int bed = tile.surfaceY[r][c];
                if (bed == Short.MIN_VALUE) bed = LocalTerrainProvider.getOrogenyBaseGroundY(x, z);
                minY = Math.min(minY, bed);
                maxY = Math.max(maxY, Math.max(bed, tile.waterY[r][c]));
            }
        }
        int low = Math.max(level.getMinSection(), (minY >> 4) - 1);
        int high = Math.min(level.getMaxSection() - 1, (maxY >> 4) + 2);
        int center = (low + high) >> 1;
        var view = CubeTrackingView.of(column.x, center, column.z, 0, high - center, low, high);
        require(view.size() == high - low + 1, "Wrong cube window");
        return new Window(column, low, high, cubic(level).addTemporaryViewer(view, 36000));
    }

    private static boolean full(ServerLevel level, List<Window> windows) {
        var cubes = cubic(level);
        for (var window : windows) {
            var chunk = level.getChunkSource().getChunkNow(window.column.x, window.column.z);
            if (chunk == null || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.FULL)) return false;
            int midY = ((window.low + window.high) >> 1) << 4;
            if (!level.getChunkSource().isPositionTicking(window.column.toLong())
                    || !level.isPositionEntityTicking(new BlockPos(window.column.getMiddleBlockX(), midY,
                            window.column.getMiddleBlockZ()))) return false;
            for (int y = window.low; y <= window.high; y++) {
                if (cubes.statusOf(CubePos.asLong(window.column.x, y, window.column.z)) != CubeStatus.FULL) return false;
            }
        }
        return true;
    }

    private static String name(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static boolean sameHorizontalFlow(double expectedX, double expectedZ, double actualX, double actualZ) {
        return Math.abs(expectedX - actualX) < 1e-9 && Math.abs(expectedZ - actualZ) < 1e-9;
    }

    private static boolean grass(String block) {
        return block.equals("minecraft:grass_block") || block.equals("terrain_slabs:grass_slab");
    }

    private static Capture capture(ServerLevel level, List<Window> windows) {
        require(full(level, windows), "Sampled before cubic FULL");
        var water = new ArrayList<Sample>();
        var land = new ArrayList<Land>();
        var slabs = new ArrayList<Slab>();
        int missing = 0;
        for (var window : windows) {
            var column = window.column;
            var chunk = Objects.requireNonNull(level.getChunkSource().getChunkNow(column.x, column.z));
            var tile = LocalTerrainProvider.getOrogenyWaterTile(column.getMinBlockX(), column.getMinBlockZ());
            for (int dz = 0; dz < 16; dz++) {
                for (int dx = 0; dx < 16; dx++) {
                    int x = column.getBlockX(dx), z = column.getBlockZ(dz);
                    int r = z - tile.minZ, c = x - tile.minX;
                    var entry = SurfaceRiverCurrents.get(chunk, dx, dz);
                    int plannedWater = tile.waterY[r][c];
                    if (entry == null) {
                        if (plannedWater != Short.MIN_VALUE && !tile.isLake[r][c]) missing++;
                        if (plannedWater == Short.MIN_VALUE) {
                            int y = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, dx, dz);
                            var pos = new BlockPos(x, y, z);
                            var state = chunk.getBlockState(pos);
                            if (state.isSolid() && state.getFluidState().isEmpty()
                                    && !chunk.getFluidState(pos.above()).is(FluidTags.WATER)) {
                                land.add(new Land(x, y, z, name(state)));
                            }
                        }
                        continue;
                    }
                    var bed = new BlockPos(x, entry.bedY(), z);
                    var top = bed.atY(entry.waterY());
                    var fluid = chunk.getFluidState(top);
                    var surfaceFlow = fluid.getFlow(level, top);
                    boolean uninterrupted = true;
                    for (int y = entry.bedY() + 1; y <= entry.waterY(); y++) {
                        var pos = bed.atY(y);
                        var state = chunk.getBlockState(pos);
                        var atY = state.getFluidState();
                        uninterrupted &= atY.is(FluidTags.WATER);
                        if (y < entry.waterY() && state.getBlock() instanceof SlabBlock
                                && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                                && state.getValue(BlockStateProperties.WATERLOGGED)) {
                            var generated = state.getBlock().getStateDefinition().getProperty("generated");
                            var slabFlow = atY.getFlow(level, pos);
                            slabs.add(new Slab(x, y, z, entry.waterY(), name(state),
                                    generated != null && Boolean.TRUE.equals(state.getValues().get(generated)),
                                    atY.is(FluidTags.WATER) && atY.isSource(), entry.flowX(), entry.flowZ(),
                                    slabFlow.x, slabFlow.y, slabFlow.z));
                        }
                    }
                    var biome = chunk.getNoiseBiome(x >> 2, entry.bedY() >> 2, z >> 2)
                            .unwrapKey().orElseThrow().location().toString();
                    water.add(new Sample(x, z, entry.bedY(), entry.waterY(), name(chunk.getBlockState(bed)),
                            name(chunk.getBlockState(top)), biome, fluid.is(FluidTags.WATER) && fluid.isSource(),
                            uninterrupted, entry.flowX(), entry.flowZ(), surfaceFlow.x, surfaceFlow.y, surfaceFlow.z));
                }
            }
        }
        return new Capture(water, land, slabs, missing, level.getServer().getTickCount());
    }

    private static void run(MinecraftServer server) {
        var level = server.overworld();
        Path receipt = server.getWorldPath(LevelResource.ROOT).resolve("river6-cubic.json");
        Map<String, Object> report = new LinkedHashMap<>();
        List<Window> windows = new ArrayList<>();
        List<ChunkPos> held = new ArrayList<>();
        try {
            var profile = WorldOrogenyRiverState.settings();
            require(profile != null && profile.seed() == SEED && profile.scale() == 5 && profile.version() == 6
                    && profile.forestEcology() && WorldOrogenyRiverState.enabled(level),
                    "Unexpected river profile " + profile);
            require(level.dimensionTypeRegistration().unwrapKey().orElseThrow().location().toString()
                    .equals("bettercubiclod:terrain_diffusion_scale_5"), "Wrong world dimension");
            require(ModList.get().isLoaded("bettercubiclod") && !ModList.get().isLoaded("streamsreflowing"),
                    "Wrong mod lane");
            var methodNames = Arrays.stream(CubicServerLevel.class.getDeclaredMethods()).map(method -> method.getName()).toList();
            var currentHooks = methodNames.stream().filter(name -> name.contains("terrainDiffusion$sendCurrents")
                    || name.contains("terrainDiffusion$lateCurrents")).toList();
            require(currentHooks.stream().anyMatch(name -> name.contains("terrainDiffusion$sendCurrents"))
                    && currentHooks.stream().anyMatch(name -> name.contains("terrainDiffusion$lateCurrents")),
                    "The two BCC river current send hooks were not applied");
            report.put("currentHooks", currentHooks);
            report.put("playerViewHooks", methodNames.stream().filter(name -> name.contains("bettercubiclod$caveOrigins")
                    || name.contains("bettercubiclod$playerRadius")).toList());
            report.put("profile", Map.of("version", profile.version(), "seed", profile.seed(), "scale", profile.scale(),
                    "terrainProfile", profile.terrainProfile(), "forestEcology", profile.forestEcology()));
            boolean requireSlabs = Boolean.getBoolean("td.river6.requireUnderwaterSlab");
            report.put("requiresUnderwaterSlab", requireSlabs);
            var plan = plan(level.getSeaLevel() - 1, requireSlabs);
            report.put("plan", plan);
            System.out.println("[RIVER6] Selected " + plan);
            var source = level.getChunkSource();
            server.submit(() -> {
                for (var point : plan.sites()) {
                    var column = new ChunkPos(point.x >> 4, point.z >> 4);
                    if (level.setChunkForced(column.x, column.z, true)) held.add(column);
                }
            }).get(120, TimeUnit.SECONDS);
            for (var column : held) {
                source.getChunkFuture(column.x, column.z, ChunkStatus.FULL, true).get(180, TimeUnit.SECONDS)
                        .orElseThrow(() -> new IllegalStateException("Missing column " + column));
            }
            server.submit(() -> {
                for (var point : plan.sites()) windows.add(request(level, point));
            }).get(120, TimeUnit.SECONDS);
            var deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            while (!server.submit(() -> full(level, windows)).get(120, TimeUnit.SECONDS)) {
                require(System.nanoTime() < deadline, "Timed out waiting for cubic FULL");
                Thread.sleep(100);
            }
            var before = server.submit(() -> capture(level, windows)).get(120, TimeUnit.SECONDS);
            report.put("before", before);
            deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            while (server.submit(server::getTickCount).get(90, TimeUnit.SECONDS) < before.tick + SETTLED_TICKS) {
                require(System.nanoTime() < deadline, "Timed out waiting for settled fluid ticks");
                Thread.sleep(100);
            }
            var after = server.submit(() -> capture(level, windows)).get(120, TimeUnit.SECONDS);
            report.put("after", after);
            var wetChunks = new HashSet<ChunkPos>();
            for (var row : after.water) {
                require(row.source && row.uninterrupted && (row.flowX != 0 || row.flowZ != 0), "Invalid current " + row);
                require(!row.bedBlock.endsWith(":air") && !row.bedBlock.equals("minecraft:water"), "Missing bed " + row);
                require(!grass(row.bedBlock) && !grass(row.surfaceBlock), "Grass exposed to flowing river water " + row);
                require(sameHorizontalFlow(row.flowX, row.flowZ, row.liveFlowX, row.liveFlowZ),
                        "Surface source flow differs from the current " + row);
                wetChunks.add(new ChunkPos(row.x >> 4, row.z >> 4));
            }
            require(after.water.size() >= 8 && wetChunks.size() == windows.size() && !after.land.isEmpty(),
                    "Missing actual wet or dry control samples");
            require(!requireSlabs || after.underwaterSlabs.stream().anyMatch(slab -> slab.generated && slab.source),
                    "No generated source-water slab strictly below the river surface");
            for (var slab : after.underwaterSlabs) {
                require(!grass(slab.block), "Submerged grass slab in flowing river water " + slab);
                require(slab.source && sameHorizontalFlow(slab.flowX, slab.flowZ, slab.liveFlowX, slab.liveFlowZ),
                        "Submerged slab source flow differs from the current " + slab);
            }
            if (EXPECTED_BED != null && EXPECTED_WATER != null) {
                var target = after.water.stream().filter(row -> row.x == CENTER_X && row.z == CENTER_Z)
                        .findFirst().orElseThrow(() -> new IllegalStateException("No current at the original screenshot position"));
                report.put("target", target);
                require(target.bed == EXPECTED_BED && target.top == EXPECTED_WATER
                        && target.bedBlock.equals("minecraft:dirt"), "Reported river bed was not corrected " + target);
            }
            server.submit(() -> server.saveEverything(true, true, true)).get(120, TimeUnit.SECONDS);
            report.put("status", "success");
        } catch (Exception failure) {
            report.put("status", "failed");
            report.put("error", failure.toString());
            failure.printStackTrace();
        } finally {
            try {
                Files.writeString(receipt, new Gson().toJson(report));
            } catch (Exception failure) {
                failure.printStackTrace();
            }
            server.execute(() -> {
                windows.forEach(window -> cubic(level).removeTemporaryViewer(window.ticket));
                held.forEach(column -> level.setChunkForced(column.x, column.z, false));
                server.halt(false);
            });
        }
    }
}
