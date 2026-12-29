package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;

/** Diagnostic-only, bounded writer history plus two read-only samples per watched XYZ. */
final class HabitatAudit implements HabitatTrace.Sink {
    private record Entry(int seq, int x, int y, int z, String stage, String detail) {}
    private record Current(String phase, int cx, int cz, List<Integer> moving,
                           List<Integer> water, List<Integer> ice) {}
    private final List<Current> currents = new ArrayList<>();
    private static final int LIMIT = 65_536;
    private static HabitatAudit instance;
    private final Set<Long> columns = new HashSet<>();
    private final Set<Long> soilChunks = new HashSet<>();
    private final Set<Long> landSeen = new HashSet<>(), shelfSeen = new HashSet<>();
    private final Map<Long,Integer> caves = new HashMap<>();
    private final List<List<Integer>> points = new ArrayList<>();
    private final List<Entry> rows = new ArrayList<>();
    private int dropped;
    private volatile Set<Long> reefOrigins;

    // Watch origin-based plant events only. These do not change the fixed XYZ sampling contract.
    static void watchReefOrigins(List<ChunkPos> selected) {
        var audit = instance;
        if (audit == null) return;
        var origins = new HashSet<Long>();
        for (var pos : selected) origins.add(ChunkPos.asLong(pos.getMinBlockX(),pos.getMinBlockZ()));
        audit.reefOrigins = Set.copyOf(origins);
    }

    static void begin(ServerLevel level) {
        if (!Boolean.getBoolean("td.streamsProbe.habitatTrace")) return;
        var audit = new HabitatAudit();
        String[] values = System.getProperty("td.habitatWatch").split(",");
        boolean soil = Boolean.getBoolean("td.habitatSoil");
        if (soil && values.length > 27) throw new IllegalArgumentException("At most nine soil windows");
        if (values.length % 3 != 0 || values.length > 384) throw new IllegalArgumentException("Invalid watch list");
        for (int i = 0; i < values.length; i += 3) {
            int x = Integer.parseInt(values[i]), y = Integer.parseInt(values[i+1]), z = Integer.parseInt(values[i+2]);
            if (level.isOutsideBuildHeight(y)) throw new IllegalArgumentException("Invalid watch height " + y);
            audit.points.add(List.of(x, y, z));
            if (y < 0) audit.caves.put(ChunkPos.asLong(x, z), y);
            audit.columns.add(ChunkPos.asLong(x, z));
            audit.columns.add(ChunkPos.asLong(x & ~15, z & ~15));
            if (soil) for (int dx=-1;dx<=1;dx++) for (int dz=-1;dz<=1;dz++)
                audit.soilChunks.add(ChunkPos.asLong((x>>4)+dx,(z>>4)+dz));
        }
        instance = audit;
        HabitatTrace.install(audit);
    }

    @Override public boolean watches(int x, int z) {
        long key = ChunkPos.asLong(x, z);
        return columns.contains(key) || reefOrigins != null && reefOrigins.contains(key);
    }

    @Override public int caveY(int x, int z) {
        return caves.getOrDefault(ChunkPos.asLong(x, z), Integer.MIN_VALUE);
    }

    @Override public boolean watchesSoil(int x, int z) {
        return !soilChunks.isEmpty() && soilChunks.contains(ChunkPos.asLong(x>>4,z>>4));
    }

    @Override public synchronized void record(int x, int y, int z, String stage, String detail) {
        if (stage.equals("soil.compare")) {
            if (!watchesSoil(x,z)) return;
            var seen = detail.startsWith("land ") ? landSeen : shelfSeen;
            if (!seen.add(ChunkPos.asLong(x,z))) return;
        } else if (!watches(x,z) && !(stage.startsWith("plant.") && watches(x & ~15,z & ~15))) return;
        if (rows.size() == LIMIT) { dropped++; return; }
        rows.add(new Entry(rows.size()+1, x, y, z, stage, detail));
    }

    static void sample(ServerLevel level, Collection<ChunkPos> active, String phase) {
        var audit = instance;
        if (audit == null) return;
        // The river probe has its own witness reader. For a ticking survey, observe marked
        // current columns only in the chunks the caller has already promoted.
        if (active != null) for (var pos : active) {
            var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) throw new IllegalStateException("Missing survey chunk " + pos);
            var moving = new ArrayList<Integer>();
            var water = new ArrayList<Integer>();
            var ice = new ArrayList<Integer>();
            for (int i = 0; i < 256; i++) {
                int lx = i & 15, lz = i >> 4;
                var flow = SurfaceRiverCurrents.get(chunk, lx, lz);
                if (flow == null || flow.flowX() == 0 && flow.flowZ() == 0) continue;
                moving.add(i);
                var block = chunk.getBlockState(new BlockPos(pos.getMinBlockX() + lx,
                        flow.waterY(), pos.getMinBlockZ() + lz));
                if (block.getFluidState().is(FluidTags.WATER)) water.add(i);
                if (block.is(BlockTags.ICE)) ice.add(i);
            }
            audit.currents.add(new Current(phase, pos.x, pos.z, moving, water, ice));
        }
        for (var point : audit.points) {
            int x = point.get(0), y = point.get(1), z = point.get(2);
            if (active != null && !active.contains(new ChunkPos(x >> 4, z >> 4))) continue;
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) throw new IllegalStateException("Missing watched chunk " + point);
            int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            var blocks = new ArrayList<String>();
            for (int dy = -2; dy <= 3; dy++)
                blocks.add(chunk.getBlockState(new BlockPos(x, y+dy, z)).toString());
            audit.record(x,y,z,"sample." + phase, "y-2..y+3=" + blocks + " topY=" + top
                    + " top=" + chunk.getBlockState(new BlockPos(x,top,z)));
        }
    }

    static void finish(Map<String,Object> report) {
        var audit = instance;
        if (audit == null) return;
        HabitatTrace.install(null);
        instance = null;
        synchronized (audit) {
            report.put("habitatWatch", audit.points);
            report.put("habitatTrace", List.copyOf(audit.rows));
            report.put("habitatCurrents", List.copyOf(audit.currents));
            report.put("habitatDropped", audit.dropped);
        }
    }
}
