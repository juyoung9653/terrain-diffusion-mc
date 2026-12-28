package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.world.AsyncStructureLocate;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.PathPoint;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.Segment;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverPlan;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverService;
import com.github.xandergos.terraindiffusionmc.world.structure.PolicyStructureStart;
import com.github.xandergos.terraindiffusionmc.world.structure.StructurePlacementRuntime;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureTerrain;
import com.github.xandergos.terraindiffusionmc.world.structure.UnifiedVillagePlacement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** A cold/warm seam and village probe. All waits run on the diagnostic worker. */
final class InfiniteRiverAudit {
    record Survey(List<ChunkPos> sites, List<List<PathPoint>> curves, Map<BlockPos, Integer> expected,
                  java.util.Set<BlockPos> stillWater, RealismAudit realism) {}
    private record Tile(int x, int z) {}
    private record Crossing(int x, int z, int nextX, int nextZ, int water, int nextWater, double width) {}
    private static final Comparator<Segment> ORDER = Comparator.comparingInt(Segment::x1)
            .thenComparingInt(Segment::z1).thenComparingInt(Segment::x2).thenComparingInt(Segment::z2);

    static Survey run(ServerLevel level, String window, Map<String, Object> report) throws Exception {
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures())
            throw new AssertionError("structures disabled");
        int size = SurfaceRiverService.tileSize(level);
        boolean modern = ((Number) report.get("version")).intValue() >= 10;
        int[] w = Arrays.stream(window.split(",")).mapToInt(Integer::parseInt).toArray();
        var order = new ArrayList<Tile>();
        for (int z = 0; z < w[3]; z++) for (int x = 0; x < w[2]; x++) order.add(new Tile(w[0]+x, w[1]+z));
        if (Boolean.getBoolean("td.surfaceReverse")) Collections.reverse(order);
        report.put("tileSize", size);
        report.put("order", order);
        var tiles = new LinkedHashMap<Tile, SurfaceRiverPlan>();
        var paths = new TreeMap<Segment, List<PathPoint>>(ORDER);
        int shared = 0;
        for (var tile : order) {
            int x = tile.x * size, z = tile.z * size;
            var plan = SurfaceRiverService.prepare(level, x, z).get(300, TimeUnit.SECONDS);
            tiles.put(tile, plan);
            for (var s : plan.segments()) {
                var path = plan.path(s);
                var existing = paths.putIfAbsent(s, path);
                if (existing != null) {
                    if (!existing.equals(path)) throw new AssertionError("disagreement at tile overlap " + s);
                    shared++;
                }
            }
            System.out.println("[TD-SURFACE] " + tile + " segments=" + plan.segments().size()
                    + " " + SurfaceRiverService.metrics(level));
        }
        report.put("plan", paths.keySet());
        report.put("curves", paths.values());
        report.put("sharedCurves", shared);
        var crossings = new ArrayList<Crossing>();
        for (var entry : paths.entrySet()) {
            var path = entry.getValue();
            for (int i = 1; i < path.size(); i++) {
                var a = path.get(i-1);
                var b = path.get(i);
                int x = (int) Math.round(a.x()), z = (int) Math.round(a.z());
                int steps = Math.max(1, (int) Math.ceil(2 * Math.hypot(b.x()-a.x(), b.z()-a.z())));
                for (int j = 1; j <= steps; j++) {
                    double f = j / (double) steps;
                    int xx = (int) Math.round(a.x() + f*(b.x()-a.x()));
                    int zz = (int) Math.round(a.z() + f*(b.z()-a.z()));
                    var from = new Tile(Math.floorDiv(x, size), Math.floorDiv(z, size));
                    var to = new Tile(Math.floorDiv(xx, size), Math.floorDiv(zz, size));
                    if (!from.equals(to) && tiles.containsKey(from) && tiles.containsKey(to)) {
                        var s = entry.getKey();
                        if (!path.equals(tiles.get(from).path(s)) || !path.equals(tiles.get(to).path(s)))
                            throw new AssertionError("unmatched seam " + s);
                        var left = SurfaceRiverService.column(level, x, z);
                        var right = SurfaceRiverService.column(level, xx, zz);
                        // Lake fill deliberately has no current marker. Keep river seam evidence separate.
                        if (modern && (RealismAudit.lake(left) || RealismAudit.lake(right))) {
                            x = xx;
                            z = zz;
                            continue;
                        }
                        if (!left.active() || !right.active() || left.waterY() <= left.groundY()
                                || right.waterY() <= right.groundY() || left.waterY() < right.waterY()
                                || left.waterY() > right.waterY() + 1)
                            throw new AssertionError("broken river at " + x + "," + z + " " + left + " -> " + right);
                        crossings.add(new Crossing(x, z, xx, zz, left.waterY(), right.waterY(), left.halfWidth()*2));
                    }
                    x = xx;
                    z = zz;
                }
            }
        }
        report.put("crossings", crossings);
        System.out.println("[TD-SURFACE] seam crossings " + crossings);
        var sorted = crossings.stream().filter(c -> c.water > 62)
                .sorted(Comparator.comparingDouble(Crossing::width).reversed()).toList();
        var sites = new LinkedHashSet<ChunkPos>();
        for (boolean eastWest : List.of(true, false)) {
            sorted.stream().filter(c -> (Math.floorDiv(c.x,size) != Math.floorDiv(c.nextX,size)) == eastWest)
                    .findFirst().ifPresent(c -> {
                        sites.add(new ChunkPos(c.x >> 4, c.z >> 4));
                        sites.add(new ChunkPos(c.nextX >> 4, c.nextZ >> 4));
                    });
        }
        if (sites.isEmpty()) throw new AssertionError("no inland crossing in selected window");
        var points = new ArrayList<List<Integer>>();
        String requested = System.getProperty("td.surfaceSamples", "");
        if (!requested.isEmpty()) {
            int[] coordinates = Arrays.stream(requested.split(",")).mapToInt(Integer::parseInt).toArray();
            for (int k = 0; k < coordinates.length; k += 2) {
                int x = coordinates[k], z = coordinates[k + 1];
                if (!tiles.containsKey(new Tile(Math.floorDiv(x, size), Math.floorDiv(z, size))))
                    throw new IllegalArgumentException("Sample outside river survey: " + x + ", " + z);
                points.add(List.of(x, z));
                sites.add(new ChunkPos(x >> 4, z >> 4));
            }
        }
        report.put("samplePoints", points);
        var expected = new HashMap<BlockPos,Integer>();
        var stillWater = new LinkedHashSet<BlockPos>();
        for (var site : sites) {
            for (int x = site.getMinBlockX(); x <= site.getMaxBlockX(); x++)
                for (int z = site.getMinBlockZ(); z <= site.getMaxBlockZ(); z++) {
                    var c = SurfaceRiverService.column(level,x,z);
                    if (modern && RealismAudit.lake(c)) stillWater.add(new BlockPos(x,0,z));
                    else if (c.active() && c.waterY() > c.groundY())
                        expected.put(new BlockPos(x,c.waterY(),z),c.groundY());
                }
        }
        report.put("plannedWetColumns", expected.size());
        report.put("village", village(level, sites.getFirst(), size));
        var realism = modern ? RealismAudit.prepare(level, w, size, sites) : null;
        if (modern) report.put("stillWaterInRiverChunks", stillWater.size());
        return new Survey(List.copyOf(sites), List.copyOf(paths.values()), expected, stillWater, realism);
    }

    private static Map<String, Object> village(ServerLevel level, ChunkPos center, int size) throws Exception {
        var state = level.getChunkSource().getGeneratorState();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var config = StructurePlacementConfig.snapshotFor(registry);
        var set = state.possibleStructureSets().stream().map(h -> h.value())
                .filter(s -> s.placement() instanceof UnifiedVillagePlacement).findFirst().orElseThrow();
        var villages = (UnifiedVillagePlacement) set.placement();
        int step = villages.spacing();
        var candidates = new ArrayList<ChunkPos>();
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++)
            candidates.add(villages.getPotentialStructureChunk(level.getSeed(), center.x+x*step, center.z+z*step));
        candidates.sort(Comparator.comparingDouble(p -> Math.hypot(p.x-center.x, p.z-center.z)));
        int tried = 0;
        for (var owner : candidates) {
            var chunk = AsyncStructureLocate.getChunk(level, owner.x, owner.z);
            tried++;
            for (var start : chunk.getAllStarts().values()) {
                if (!start.isValid() || start.getPieces().size() <= 1
                        || set.structures().stream().noneMatch(e -> e.structure().value() == start.getStructure())
                        || !StructurePlacementRuntime.shapes(start,level.registryAccess())) continue;
                String id = registry.getKey(start.getStructure()).toString();
                System.out.println("[TD-SURFACE] found " + id + " at " + owner + " after " + tried + " owners");
                var context = StructurePieceSerializationContext.fromLevel(level);
                var copy = StructureStart.loadStaticStart(context, start.createTag(context,owner), level.getSeed());
                if (copy == null || !copy.isValid() || copy.getStructure() != start.getStructure()
                        || !copy.getChunkPos().equals(owner) || copy.getPieces().size() != start.getPieces().size()
                        || ((PolicyStructureStart)(Object) start).terrainDiffusion$policyVersion()
                            != StructurePlacementRuntime.CURRENT_TERRAIN_POLICY
                        || ((PolicyStructureStart)(Object) copy).terrainDiffusion$policyVersion()
                            != StructurePlacementRuntime.CURRENT_TERRAIN_POLICY)
                    throw new AssertionError("village round-trip failed " + id);
                // Vanilla jigsaw assembly may reserve extra *air* above a piece. On load
                // PoolElementStructurePiece reconstructs its box from the template. Check
                // every actual footprint, floor and terrain plan, retaining both heights.
                int headroom = 0;
                for (int i = 0; i < copy.getPieces().size(); i++) {
                    var a = start.getPieces().get(i).getBoundingBox();
                    var b = copy.getPieces().get(i).getBoundingBox();
                    if (a.minX() != b.minX() || a.minZ() != b.minZ() || a.minY() != b.minY()
                            || a.maxX() != b.maxX() || a.maxZ() != b.maxZ() || a.maxY() < b.maxY())
                        throw new AssertionError("changed piece " + i + " " + a + " -> " + b);
                    if (a.maxY() != b.maxY()) headroom++;
                }
                System.out.println("[TD-SURFACE] saved bounds " + start.getBoundingBox() + " -> "
                        + copy.getBoundingBox() + " pieces with extra headroom=" + headroom);
                var generator = level.getChunkSource().getGenerator();
                var found = level.getServer().submit(() -> generator.findNearestMapStructure(level,
                        HolderSet.direct(registry.wrapAsHolder(start.getStructure())),
                        new BlockPos(owner.getMiddleBlockX(),64,owner.getMiddleBlockZ()), 0, false))
                        .get(180,TimeUnit.SECONDS);
                if (found == null || !new ChunkPos(found.getFirst()).equals(owner))
                    throw new AssertionError("native locate missed " + id + " at " + owner);
                var plan = StructureTerrain.plan(start, config.resolve(id), generator, level.getChunkSource().randomState(),level);
                var after = StructureTerrain.plan(copy, config.resolve(id), generator, level.getChunkSource().randomState(),level);
                if (plan == null || !plan.equals(after)) throw new AssertionError("terrain plan changed " + id);
                var foundations = new TreeMap<Long, List<BlockPos>>();
                var prepared = new java.util.HashSet<Tile>();
                int count = 0;
                for (var p : plan.columns().entrySet()) {
                    if (!p.getValue().foundation()) continue;
                    int x = (int)(p.getKey() >> 32), z = p.getKey().intValue();
                    if (prepared.add(new Tile(Math.floorDiv(x,size), Math.floorDiv(z,size))))
                        SurfaceRiverService.prepare(level,x,z).get(300, TimeUnit.SECONDS);
                    if (SurfaceRiverService.column(level,x,z).active())
                        throw new AssertionError("river inside foundation at " + x + "," + z);
                    foundations.computeIfAbsent(ChunkPos.asLong(x>>4,z>>4), k -> new ArrayList<>())
                            .add(new BlockPos(x, p.getValue().target()-1, z));
                    count++;
                }
                var sample = foundations.entrySet().stream().max(Comparator.comparingInt(e -> e.getValue().size()))
                        .orElseThrow(() -> new AssertionError("no foundation in " + id));
                var at = new ChunkPos(sample.getKey());
                var full = level.getServer().submit(() -> level.getChunkSource()
                        .getChunk(at.x,at.z,ChunkStatus.FULL,true)).get(300,TimeUnit.SECONDS);
                var supports = new ArrayList<List<Object>>();
                for (var p : sample.getValue().stream().sorted().toList()) {
                    var block = full.getBlockState(p);
                    if (!block.blocksMotion() || !full.getFluidState(p).isEmpty())
                        throw new AssertionError("missing/drowned village support " + p + " " + block);
                    supports.add(List.of(p.getX(), p.getY(), p.getZ(),
                            net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString()));
                }
                var result = new LinkedHashMap<String,Object>();
                result.put("id", id);
                result.put("owner", List.of(owner.x,owner.z));
                result.put("bounds", copy.getBoundingBox().toString());
                result.put("pieces", start.getPieces().size());
                result.put("foundationColumns", count);
                result.put("supportChunk", List.of(at.x,at.z));
                result.put("support", sample.getValue().size());
                result.put("locate", true);
                result.put("roundTrip", true);
                System.out.println("[TD-SURFACE] village checks " + result);
                result.put("supportSites", supports);
                return result;
            }
        }
        throw new AssertionError("no adapted village in " + tried + " owners " + StructurePlacementRuntime.diagnostics());
    }
}
