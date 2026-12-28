package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.PreviewRiverTile;
import com.github.xandergos.terraindiffusionmc.world.river.InfiniteRiverPlanner;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** Atlas worker only. Prepare one guaranteed input during the previous tile's
 * local erosion and disk write. The planner still chooses all reads and their order. */
public final class PreviewRiverInputs {
    private record Tile(int x, int z) {}
    private final LocalTerrainProvider provider;
    private final int side;
    private final LinkedHashSet<Tile> upcoming = new LinkedHashSet<>();
    private final HashMap<Tile, Future<PreviewRiverTile>> pending = new HashMap<>();
    private int reused;

    public PreviewRiverInputs(LocalTerrainProvider provider, int x, int z, int size, int core, int side) {
        this.provider = provider;
        this.side = side;
        // InfiniteRiverPlanner.drainage calls spill on every grid point inside
        // the 384-pixel flood margin. Spill always reads the centre, even at sea.
        int pad = InfiniteRiverPlanner.HALO - 384;
        for (int cz = Math.floorDiv(z, core) * core; cz < z + size; cz += core)
            for (int cx = Math.floorDiv(x, core) * core; cx < x + size; cx += core)
                for (int tz = Math.floorDiv(cz - pad, side) * side; tz < cz + core + pad; tz += side)
                    for (int tx = Math.floorDiv(cx - pad, side) * side; tx < cx + core + pad; tx += side)
                        upcoming.add(new Tile(tx, tz));
    }

    public int reused() { return reused; }

    public BroadEcologyClimate sample(int x, int z, short[] heights) {
        Tile here = new Tile(x, z);
        upcoming.remove(here);
        Future<PreviewRiverTile> job = pending.remove(here);
        if (job == null) job = provider.requestPreviewRiverTile(x, z, side);
        else reused++;
        // Spill probes sometimes visit other rows first. Keep up to four
        // inputs (~4 MiB) so an out-of-order visit doesn't stop the pipeline.
        if (pending.size() < 4 && !upcoming.isEmpty()) {
            Tile next = upcoming.removeFirst();
            pending.put(next, provider.requestPreviewRiverTile(next.x, next.z, side));
        }
        try {
            var input = job.get();
            heights(input.terrain(), heights);
            return input.climate();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("River preview interrupted");
        } catch (ExecutionException failure) {
            throw new IllegalStateException("Could not sample river tile at " + x + ", " + z, failure.getCause());
        }
    }

    /** Same crop, local terrain and metre rounding as LocalTerrainProvider.sampleRiverTile. */
    static void heights(RealisticTerrain.Input terrain, short[] meters) {
        float[] elevation = terrain.apply(RealisticTerrain.Settings.DEFAULT);
        if (ElevationDetail.atNativeResolution())
            elevation = ElevationDetail.interior(elevation, terrain.height(), terrain.width(),
                    terrain.z0(), terrain.x0(), terrain.metersPerPixel(), terrain.metersPerPixel(), terrain.seed());
        LocalTerrainProvider.copyRiverHeights(elevation, meters);
    }
}
