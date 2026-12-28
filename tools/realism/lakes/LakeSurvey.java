package com.github.xandergos.terraindiffusionmc.world.river;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverTiles.*;

/** Reuse immutable native terrain from a completed run. Never produce missing inputs. */
public final class LakeSurvey implements InfiniteRiverPlanner.Terrain {
    private final Tile[] tiles = new Tile[36];
    private final SurfaceRiverTiles store;
    private int tx, tz;

    private LakeSurvey(Path root, Settings settings) throws IOException {
        store = new SurfaceRiverTiles(root, settings, (x, z, n, s, m, r) -> {
            throw new IllegalStateException("Missing saved terrain at " + x + ", " + z);
        }, false);
    }

    private Tile at(int x, int z) {
        return tiles[(Math.floorDiv(z, SIDE) - tz) * 6 + Math.floorDiv(x, SIDE) - tx];
    }
    public int resolution() { return store.settings.resolution(); }
    public int meters(int x, int z) {
        return at(x, z).meters()[Math.floorMod(z, SIDE) * SIDE + Math.floorMod(x, SIDE)];
    }
    public double runoff(int x, int z) {
        return at(x, z).runoff()[Math.floorMod(z, SIDE) / SPACING * WEIGHT_SIDE + Math.floorMod(x, SIDE) / SPACING];
    }

    private void scan(int left, int top) throws IOException {
        tx = left / SIDE - 2;
        tz = top / SIDE - 2;
        for (int i = 0; i < tiles.length; i++) tiles[i] = store.get(tx + i % 6, tz + i / 6);
        int scale = store.settings.scale();
        long start = System.nanoTime();
        var map = SurfaceLakes.plan(left, top, CORE, scale, this,
                store.version >= DELTAS, store.version >= CONNECTED);
        double millis = (System.nanoTime() - start) * 1e-6;
        int wet = 0, land = 0;
        for (int z = top; z < top + CORE; z++) for (int x = left; x < left + CORE; x++) {
            int height = meters(x,z);
            if (height > 0) land++;
            if (map.surface(x * scale + scale/2, z * scale + scale/2, 62 + height * scale / resolution()) > 0) wet++;
        }
        System.out.printf(Locale.ROOT, "C,%d,%d,%d,%d,%.3f,%d%n", left, top, land, wet, millis, map.bytes());
        for (var lake : map.lakes()) {
            double error = lake.runoff() + lake.rain() - lake.evaporation() - lake.recharge() - lake.outflow();
            if (Math.abs(error) > 1e-6) throw new AssertionError(lake);
            int depth = lake.stageMeters() - meters(Math.floorDiv(lake.x(),scale),Math.floorDiv(lake.z(),scale));
            System.out.printf(Locale.ROOT, "L,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.0f,%.3f,%.3f,%.3f,%.3f,%.3f%n",
                    lake.x(),lake.z(),lake.waterY(),lake.area(),depth,lake.spillX(),lake.spillZ(),lake.stageMeters(),
                    lake.sillMeters(),lake.catchment(),lake.storage(),lake.runoff(),lake.rain(),lake.evaporation(),
                    lake.recharge(),lake.outflow());
        }
    }

    public static void main(String[] args) throws IOException {
        var probe = new LakeSurvey(Path.of(args[0]), new Settings(Long.parseLong(args[1]),
                Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5])));
        for (int i = 6; i < args.length; i+=2) probe.scan(Integer.parseInt(args[i]), Integer.parseInt(args[i+1]));
        if (probe.store.generated != 0) throw new AssertionError();
    }
}
