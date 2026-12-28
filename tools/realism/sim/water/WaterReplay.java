package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry.*;
import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionException;

/** Read the same survey window as InfiniteRiverAudit before loading any extra viewer tiles. */
public final class WaterReplay {
    record Point(int x, int z) {}
    record Request(SurfaceRiverTiles.Settings settings, List<Point> order, int[][] chunks,
                   List<Point> lake, int size, Map<String, int[]> sites) {}
    record Grid(int[] ground, Integer[] water, int[] original, String[] bed) {}
    record Wet(int x, int z, int bed, int water, double vx, double vz) {}

    private static final class MissingInput extends RuntimeException {
        MissingInput(int x, int z) { super("저장한 지형이 없습니다. X " + x + ", Z " + z); }
    }

    private static SurfaceRiverAtlas.Core core(SurfaceRiverAtlas atlas, int x, int z) {
        long key = atlas.key(x, z);
        var ready = atlas.cached(key);
        return ready != null ? ready : atlas.request(key).join();
    }

    private static Grid grid(SurfaceRiverAtlas atlas, int[] center, int size) {
        int n = size * size;
        var grid = new Grid(new int[n], new Integer[n], new int[n], new String[n]);
        for (int i = 0; i < n; i++) {
            int x = center[0] - size/2 + i%size, z = center[1] - size/2 + i/size;
            var owner = core(atlas, x, z);
            var sample = owner.plan().sample(x, z, owner.ground(x, z));
            var c = owner.combine(x, z, sample.column());
            grid.original[i] = c.originalGroundY();
            grid.ground[i] = c.groundY();
            if (c.waterY() <= c.groundY()) continue;
            grid.water[i] = c.waterY();
            // SurfaceRiverService sends lake overrides to fillLake, not bedV7.
            if (!c.active() || c != sample.column()) continue;
            int depth = c.waterY() - c.groundY();
            double speed = SurfaceRiverHydraulics.speedV5(sample);
            // Assume solid support. ROCK and ORIGINAL require the pre-carving block.
            grid.bed[i] = switch (SurfaceRiverChannel.material(atlas.seed(), x, z, sample, depth, speed)) {
                case CLAY -> "minecraft:clay";
                case SAND -> "minecraft:sand";
                case GRAVEL -> "minecraft:gravel";
                case COARSE_DIRT -> "minecraft:coarse_dirt";
                case ROCK, ORIGINAL -> null;
            };
        }
        return grid;
    }

    // Sample all 256 cells per saved chunk to catch new channels as well as missing ones.
    // The game quantizes each component to signed bytes (SurfaceRiverCurrents.record).
    private static List<Wet> river(SurfaceRiverAtlas atlas, int[][] chunks) {
        var wet = new ArrayList<Wet>();
        for (var chunk : chunks) for (int i = 0; i < 256; i++) {
            int x = 16 * chunk[0] + i%16, z = 16 * chunk[1] + i/16;
            var owner = core(atlas, x, z);
            var s = owner.plan().sample(x, z, owner.ground(x, z));
            var c = owner.combine(x, z, s.column());
            if (c != s.column() || !c.active() || c.waterY() <= c.groundY()) continue;
            double length = Math.hypot(s.downstreamX(), s.downstreamZ());
            double speed = SurfaceRiverHydraulics.speedV5(s);
            double vx = length > 0 ? Math.round(s.downstreamX()/length * speed * 127)/127.0 : 0;
            double vz = length > 0 ? Math.round(s.downstreamZ()/length * speed * 127)/127.0 : 0;
            wet.add(new Wet(x, z, c.groundY(), c.waterY(), vx, vz));
        }
        return wet;
    }

    private static Map<String, Object> replay(SurfaceRiverAtlas atlas, Request r) {
        var curves = new TreeMap<Segment, List<PathPoint>>(Comparator.comparingInt(Segment::x1)
                .thenComparingInt(Segment::z1).thenComparingInt(Segment::x2).thenComparingInt(Segment::z2));
        int shared = 0, conflicts = 0;
        for (var tile : r.order) {
            var plan = core(atlas, tile.x * atlas.span(), tile.z * atlas.span()).plan();
            for (var s : plan.segments()) {
                var path = plan.path(s);
                var previous = curves.putIfAbsent(s, path);
                if (previous != null) {
                    shared++;
                    if (!path.equals(previous)) conflicts++;
                }
            }
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("plan", curves.keySet());
        result.put("curves", curves.values());
        result.put("sharedCurves", shared);
        result.put("conflicts", conflicts);
        result.put("tileSize", atlas.span());
        result.put("samples", river(atlas, r.chunks));
        var lake = new ArrayList<Wet>();
        for (var p : r.lake) {
            var c = core(atlas, p.x, p.z).column(p.x, p.z);
            if (c.waterY() > c.groundY() && c.halfWidth() == 0)
                lake.add(new Wet(p.x, p.z, c.groundY(), c.waterY(), 0, 0));
        }
        result.put("lake", lake);
        result.put("lakes", atlas.knownLakes());
        var sites = new LinkedHashMap<String, Grid>();
        var skipped = new LinkedHashMap<String, String>();
        for (var entry : r.sites.entrySet()) {
            try {
                sites.put(entry.getKey(), grid(atlas, entry.getValue(), r.size));
            } catch (CompletionException e) {
                if (!(e.getCause() instanceof MissingInput missing)) throw e;
                skipped.put(entry.getKey(), missing.getMessage());
            }
        }
        result.put("sites", sites);
        result.put("skipped", skipped);
        result.put("metrics", atlas.metrics());
        return result;
    }

    public static void main(String[] args) throws Exception {
        var gson = new Gson();
        var request = gson.fromJson(Files.readString(Path.of(args[0])), Request.class);
        var tiles = new SurfaceRiverTiles(Path.of(args[1]), request.settings, (x,z,n,s,m,w) -> {
            throw new MissingInput(x, z);
        }, false);
        try (var atlas = new SurfaceRiverAtlas(tiles, HeightConverter::convertToMinecraftHeight);
             var output = Files.newBufferedWriter(Path.of(args[2]))) {
            gson.toJson(replay(atlas, request), output);
        }
    }
}
