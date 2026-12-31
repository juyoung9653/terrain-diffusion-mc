package dev.fallingcloud.bettercubicchunks.server;

import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeViewTracker;
import dev.juyoung.bettercubiclod.SubsurfacePrefetch;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** No world generation or disk access. BCC's tracker receives each actual request. */
public final class CubicServerLevel implements SubsurfacePrefetch.Access {
    public static final class Column {
        public final Map<String, StructureStart> starts = new HashMap<>();
        public final Map<String, Set<Long>> refs = new HashMap<>();
        public Map<String, StructureStart> getAllStarts() { return starts; }
        public Map<String, Set<Long>> getAllReferences() { return refs; }
        public StructureStart getStartForStructure(String name) { return starts.get(name); }
    }

    public final Map<Long, Column> columns = new HashMap<>();
    private final ServerLevel level;
    private final CubeViewTracker tracker = new CubeViewTracker();
    private final SubsurfacePrefetch prefetch;

    public CubicServerLevel(ServerLevel level) {
        this.level = level;
        this.prefetch = new SubsurfacePrefetch(this, new LongOpenHashSet(), (x,y,z,a,b,c) -> false);
    }

    public SubsurfacePrefetch bettercubiclod$prefetch() { return prefetch; }
    public ServerLevel level() { return level; }
    public CubeViewTracker tracker() { return tracker; }
    public BuriedCubes buried;
    public boolean isComing(long key) { return tracker.isWanted(key) && (buried==null || !buried.isHeld(key)); }
    public Column columnAt(int x, int z) { return columns.get(ChunkPos.asLong(x,z)); }
    public boolean loadsCubes(UUID id) { return true; }
    public CubeStatus statusOf(long key) { return CubeStatus.EMPTY; }
    public UUID addTemporaryViewer(CubeTrackingView view, long ttl) {
        UUID id = UUID.randomUUID();
        updateTemporaryViewer(id,view,ttl);
        return id;
    }
    public void updateTemporaryViewer(UUID id, CubeTrackingView view, long ttl) {
        assert ttl > 0;
        tracker.update(id,view);
    }
    public void removeTemporaryViewer(UUID id) { tracker.remove(id); }
}
