package dev.juyoung.bettercubiclod;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.BuriedCubes;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.ICubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import java.util.*;

/** Per-level state. All entry points run on the server thread, including the probe. */
public final class SubsurfacePrefetch implements BuriedCubes.Ground {
    public interface Access {
        SubsurfacePrefetch bettercubiclod$prefetch();
    }
    public interface OpenFace {
        boolean test(int x, int y, int z, int dx, int dy, int dz);
    }
    private record Range(int x, int z, int low, int high) {}
    private record Lease(UUID id, Range range, long until) {}
    private record Motion(double x, double y, double z, long tick) {}
    private static final int TTL = 1200;
    private static final long[] NONE = {};
    private final CubicServerLevel cubes;
    private final ServerLevel level;
    private final LongOpenHashSet reachable;
    private final OpenFace open;
    private final Map<UUID,Lease> descent = new HashMap<>();
    private final Map<UUID,Lease> ahead = new HashMap<>();
    private final Map<UUID,Motion> motion = new HashMap<>();
    private final Map<Range,Lease> structures = new HashMap<>();
    private final Map<Long,Integer> ground = new HashMap<>();
    private final LongLinkedOpenHashSet promotions = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet finished = new LongLinkedOpenHashSet();
    private final SubsurfaceBoundary boundary = new SubsurfaceBoundary();
    private long samples, fastFalls, wetSamples, structureStarts, structureColumns, releasedHeld;
    private int lowestPlayer = Integer.MAX_VALUE;

    public SubsurfacePrefetch(CubicServerLevel cubes, LongOpenHashSet reachable, OpenFace open) {
        this.cubes = cubes;
        this.level = cubes.level();
        this.reachable = reachable;
        this.open = open;
    }

    private static SubsurfacePrefetch state(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Expected the server thread");
        var cubes = ((ICubicServerLevel)(Object)level).bcc$cubic();
        if (cubes == null || !TerrainDimensions.isCubicTerrain(level)) return null;
        return ((Access)(Object)cubes).bettercubiclod$prefetch();
    }

    /** 80 blocks at walking speed; extend the lookahead for falling and diving. */
    public static int depth(double vy, boolean wet) {
        int base = wet ? 96 : 80;
        if (vy >= -0.45) return base;
        // Project the next 32 ticks using gravity and drag. Leave an extra section
        // for collision, even if the first few positions still look safe.
        double distance = 0;
        for (int i = 0; i < 32; i++) {
            distance -= vy;
            vy = (vy - (wet ? 0.02 : 0.08)) * (wet ? 0.8 : 0.98);
        }
        return Math.clamp((int)Math.ceil(distance + 48), base, 256);
    }

    public static long[] sample(ServerLevel level, UUID id, double x, double y, double z,
                                double vx, double vy, double vz, boolean wet) {
        var s = state(level);
        return s == null ? NONE : s.follow(id,x,y,z,vx,vy,vz,wet,true);
    }

    public static void release(ServerLevel level, UUID id) {
        var s = state(level);
        if (s != null) s.remove(id);
    }

    public static long[] structure(ServerLevel level, int x, int z, int lo, int hi) {
        var s = state(level);
        return s == null ? NONE : s.extend(x,z,lo,hi);
    }

    public static Map<String,Long> stats(ServerLevel level) {
        var s = state(level);
        if (s == null) return Map.of();
        return Map.of("samples",s.samples,"fastFalls",s.fastFalls,"wetSamples",s.wetSamples,
                "structureStarts",s.structureStarts,"structureColumns",s.structureColumns,
                "waterTicks",s.boundary.waterTicks,"lightChecks",s.boundary.lightChecks,
                "releasedHeld",s.releasedHeld,"activeDescent",(long)s.descent.size(),
                "activeStructures",(long)s.structures.size());
    }

    public boolean tracking() { return !descent.isEmpty(); }

    private void remove(UUID id) {
        Lease lease = descent.remove(id);
        if (lease != null) cubes.removeTemporaryViewer(lease.id);
        removeAhead(id);
        motion.remove(id);
    }

    private void removeAhead(UUID id) {
        Lease extra=ahead.remove(id);
        if (extra!=null) cubes.removeTemporaryViewer(extra.id);
    }

    private Lease request(Lease old, Range r) {
        long now = level.getGameTime();
        if (old != null && old.range.equals(r) && old.until > now + TTL/2) return old;
        int mid = (r.low + r.high) >> 1;
        var view = CubeTrackingView.of(r.x,mid,r.z,0,r.high-mid,r.low,r.high);
        UUID id;
        if (old == null) id = cubes.addTemporaryViewer(view, TTL);
        else {
            id = old.id;
            cubes.updateTemporaryViewer(id, view, TTL);
        }
        view.forEach(promotions::add);
        return new Lease(id,r,now+TTL);
    }

    private long[] follow(UUID id, double x, double y, double z,
                          double vx, double vy, double vz, boolean wet, boolean report) {
        int depth = depth(vy,wet);
        int top = Math.clamp(((int)Math.floor(y)) >> 4,level.getMinSection(),level.getMaxSection()-1);
        int bottom = Math.clamp(((int)Math.floor(y-depth)) >> 4,level.getMinSection(),top);
        int cx = (int)Math.floor(x) >> 4;
        int cz = (int)Math.floor(z) >> 4;
        int tx = (int)Math.floor(x + Math.clamp(vx*10, -12, 12)) >> 4;
        int tz = (int)Math.floor(z + Math.clamp(vz*10, -12, 12)) >> 4;
        boolean crossing=tx!=cx || tz!=cz;
        if (crossing) ahead.put(id,request(ahead.get(id),new Range(tx,tz,bottom,top)));
        else removeAhead(id);
        var range = new Range(cx,cz,bottom,top);
        descent.put(id,request(descent.get(id),range));
        samples++;
        if (depth > (wet ? 96 : 80)) fastFalls++;
        if (wet) wetSamples++;
        if (!report) return NONE;
        int count=top-bottom+1;
        long[] result = new long[crossing ? 2*count : count];
        for (int i=bottom; i<=top; i++) {
            result[i-bottom]=CubePos.asLong(cx,i,cz);
            if (crossing) result[count+i-bottom]=CubePos.asLong(tx,i,tz);
        }
        return result;
    }

    public void tick() {
        long now = level.getGameTime();
        lowestPlayer = Integer.MAX_VALUE;
        for (var p : level.players()) {
            UUID id = p.getUUID();
            if (!p.isAlive() || p.isRemoved() || !cubes.loadsCubes(id)) continue;
            double x=p.getX(), y=p.getY(), z=p.getZ();
            var delta=p.getDeltaMovement();
            var last = motion.put(id,new Motion(x,y,z,now));
            double vx=delta.x,vy=delta.y,vz=delta.z;
            // The server does not always receive a velocity update with a position packet.
            if (last != null && now == last.tick+1 && Math.abs(y-last.y) < 16
                    && Math.abs(x-last.x) < 16 && Math.abs(z-last.z) < 16) {
                vx=x-last.x;
                vz=z-last.z;
                vy=Math.min(vy,y-last.y);
            }
            lowestPlayer=Math.min(lowestPlayer,p.getBlockY() >> 4);
            follow(id,x,y,z,vx,vy,vz,p.isInWater(),false);
        }
        for (var it=descent.entrySet().iterator();it.hasNext();) {
            var entry=it.next();
            Motion m=motion.get(entry.getKey());
            if (entry.getValue().until<=now || (m!=null && m.tick!=now)) {
                cubes.removeTemporaryViewer(entry.getValue().id);
                removeAhead(entry.getKey());
                motion.remove(entry.getKey());
                it.remove();
            }
        }
        structures.values().removeIf(lease -> lease.until<=now);
        for (int count=0; count<8 && !finished.isEmpty(); count++) {
            long key=finished.removeFirstLong();
            int x=CubePos.x(key),y=CubePos.y(key),z=CubePos.z(key);
            if (cubes.statusOf(key)!=CubeStatus.FULL) continue;
            if (tracking()) {
                boolean near=inCorridor(x,y,z);
                if (near) boundary.inspect(cubes,key);
                // Only expand structures touched by the surface or the player's
                // actual corridor. A structure ticket must not start a chain.
                if (near || (lowestPlayer!=Integer.MAX_VALUE && inActualView(key) && y>=floorCube(x,z)))
                    extend(x,z,y,y);
            }
        }
    }

    private boolean inActualView(long key) {
        for (var p : level.players()) {
            var view=cubes.tracker().viewOf(p.getUUID());
            if (view!=null && view.contains(key)) return true;
        }
        return false;
    }

    private boolean inCorridor(int x, int y, int z) {
        for (Lease l : descent.values()) {
            Range r=l.range;
            if (Math.abs(r.x-x)<=1 && Math.abs(r.z-z)<=1 && y>=r.low && y<=r.high+1) return true;
        }
        return false;
    }

    private long[] extend(int x,int z,int lo,int hi) {
        var keys=new LongOpenHashSet();
        int starts=SubsurfaceStructures.collect(cubes,x,z,lo,hi,keys);
        if (keys.isEmpty()) return NONE;
        int added=0;
        // Use separate runs so an empty gap between buildings stays deferred.
        for (long key : keys) {
            int cx=CubePos.x(key), cy=CubePos.y(key), cz=CubePos.z(key);
            if (keys.contains(CubePos.asLong(cx,cy-1,cz))) continue;
            int end=cy;
            while (keys.contains(CubePos.asLong(cx,end+1,cz))) end++;
            Range range=new Range(cx,cz,cy,end);
            Lease prior=structures.get(range);
            structures.put(range,request(prior,range));
            if (prior==null) added++;
        }
        if (added>0) {
            structureColumns+=added;
            structureStarts+=starts;
        }
        return keys.toLongArray();
    }

    public void completed(long key) {
        if (tracking() && finished.size()<4096) finished.add(key);
    }

    public void promote(BuriedCubes buried, LongLinkedOpenHashSet pending) {
        while (!promotions.isEmpty()) {
            long key=promotions.removeFirstLong();
            if (buried!=null && buried.isHeld(key) && cubes.tracker().isWanted(key)) {
                buried.forget(key);
                pending.add(key);
                releasedHeld++;
            }
        }
    }

    // A resident TD tile is authoritative. Never call fetchHeightmap on this thread.
    private int surface(int cx,int cz) {
        long key=ChunkPos.asLong(cx,cz);
        Integer cached=ground.get(key);
        if (cached!=null) return cached;
        var provider=LocalTerrainProvider.peekInstance();
        var settings=WorldOrogenyRiverState.settings();
        if (provider==null || settings==null) return Integer.MAX_VALUE;
        int size=TerrainDiffusionConfig.tileSize();
        int x=cx<<4,z=cz<<4, left=x-Math.floorMod(x,size), top=z-Math.floorMod(z,size);
        var data=provider.peekHeightmap(top,left,top+size,left+size);
        if (data==null || x-left+16>size || z-top+16>size) return Integer.MAX_VALUE;
        int min=Integer.MAX_VALUE;
        var water=data.orogenyWater;
        for (int dx=x;dx<x+16;dx++) for (int dz=z;dz<z+16;dz++) {
            int h=HeightConverter.convertToMinecraftHeight(data.heightmap[dz-top][dx-left],
                    settings.scale(),settings.terrainProfile())-1;
            if (water!=null && water.contains(dx,dz)) {
                int bed=water.surfaceY[dz-water.minZ][dx-water.minX];
                if (bed!=Short.MIN_VALUE) h=Math.min(h,bed);
            }
            min=Math.min(min,h>>4);
        }
        if (ground.size()>=16384) ground.clear();
        ground.put(key,min);
        return min;
    }

    @Override public int floorCube(int x,int z) {
        int min=surface(x,z);
        // A missing owner or neighbour is unknown terrain, not a solid wall.
        if (min==Integer.MAX_VALUE) return Integer.MIN_VALUE;
        for (int i=x-1;i<=x+1;i++) for (int j=z-1;j<=z+1;j++)
            if (i!=x || j!=z) {
                int adjacent=surface(i,j);
                if (adjacent==Integer.MAX_VALUE) return Integer.MIN_VALUE;
                min=Math.min(min,adjacent);
            }
        // Leave both vertical sides of cliff faces and the first two cave
        // sections below the lowest exposed ground to BCC's normal pipeline.
        return min-2;
    }
    @Override public boolean buried(int x,int y,int z) {
        return tracking() && y<floorCube(x,z);
    }
    @Override public boolean nearViewer(int x,int y,int z) {
        return cubes.tracker().isNearViewer(x,y,z,3);
    }
    @Override public boolean seenFromInside(int x,int y,int z) {
        return reachable.contains(CubePos.asLong(x,y,z));
    }
    @Override public boolean opensInto(int x,int y,int z,int dx,int dy,int dz) {
        return open.test(x,y,z,dx,dy,dz);
    }
}
