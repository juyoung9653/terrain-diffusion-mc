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
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/** Per-level state. All entry points run on the server thread, including the probe. */
public final class SubsurfacePrefetch implements BuriedCubes.Ground {
    public interface Access {
        SubsurfacePrefetch bettercubiclod$prefetch();
    }
    public interface OpenFace {
        boolean test(int x, int y, int z, int dx, int dy, int dz);
    }
    private record Range(int x, int z, int low, int high) {
        boolean contains(int cx,int cy,int cz) {
            return x==cx && z==cz && cy>=low && cy<=high;
        }
    }
    private record Lease(UUID id, Range range, long until) {}
    private record Motion(double x, double y, double z, long tick) {}
    private static final int TTL = 1200;
    private static final int PLAYER_RADIUS = 1;
    private static final long[] NONE = {};
    private final CubicServerLevel cubes;
    private final ServerLevel level;
    private final LongOpenHashSet reachable;
    private final OpenFace open;
    private final List<CubeTrackingView> playerViews = new ArrayList<>();
    private final Map<UUID,Lease> descent = new HashMap<>();
    private final Map<UUID,Lease> ahead = new HashMap<>();
    private final Map<UUID,Motion> motion = new HashMap<>();
    private final Map<Range,Lease> structures = new HashMap<>();
    // Lowest surface block in the column and along each of its four shared edges.
    private record Ground(int low, int west, int east, int north, int south) {}
    private final Map<Long,Ground> ground = new HashMap<>();
    private final LongLinkedOpenHashSet promotions = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet finished = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet openings = new LongLinkedOpenHashSet();
    private final LongOpenHashSet priority = new LongOpenHashSet();
    private final SubsurfaceBoundary boundary = new SubsurfaceBoundary();
    private long samples, fastFalls, wetSamples, structureStarts, structureColumns, releasedHeld;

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

    public boolean tracking() { return !playerViews.isEmpty() || !descent.isEmpty(); }

    // BCC registers our exact column requests as viewers too. They must not
    // seed a cave search or release a box of neighbouring held cubes.
    public void forEachPlayerView(Consumer<CubeTrackingView> visit) {
        playerViews.forEach(visit);
    }

    public void releaseNearPlayers(BuriedCubes buried, LongConsumer enqueue) {
        for (var view : playerViews)
            buried.releaseNear(view.centerX(),view.centerY(),view.centerZ(),PLAYER_RADIUS,enqueue);
    }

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
        playerViews.clear();
        for (var p : level.players()) {
            UUID id = p.getUUID();
            if (!p.isAlive() || p.isRemoved() || !cubes.loadsCubes(id)) continue;
            var view=cubes.tracker().viewOf(id);
            if (view!=null && !view.isEmpty()) playerViews.add(view);
            if (p.isSpectator()) {
                // Keep surface filtering and cave visibility, drop both motion leases.
                remove(id);
                continue;
            }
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
                boolean near=nearViewer(x,y,z) || inCorridor(x,y,z);
                if (near) boundary.inspect(cubes,key);
                // Only expand structures touched by the surface or the player's
                // actual corridor. A structure ticket must not start a chain.
                if (near || (inActualView(key) && y>=floorCube(x,z)))
                    extend(x,z,y,y);
            }
        }
    }

    private boolean inActualView(long key) {
        for (var view : playerViews) if (view.contains(key)) return true;
        return false;
    }

    private boolean inCorridor(int x, int y, int z) {
        for (Lease l : descent.values()) if (l.range.contains(x,y,z)) return true;
        for (Lease l : ahead.values()) if (l.range.contains(x,y,z)) return true;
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
        priority.clear();
        if (!tracking()) {
            openings.clear();
            return;
        }
        // Only reorder existing requests. Keep the nearest two rings and BCC's
        // normal work budget intact, even when looking into a huge cavern.
        var it=openings.iterator();
        while (it.hasNext()) {
            long key=it.nextLong();
            if (!pending.contains(key)) {
                it.remove();
                continue;
            }
            int distance=cubes.tracker().priority(key);
            if (distance>2 && distance<=8 && facingOpening(key)) {
                priority.add(key);
                if (priority.size()==4) break;
            }
        }
    }

    private boolean facingOpening(long key) {
        for (var p : level.players()) {
            var view=cubes.tracker().viewOf(p.getUUID());
            if (view==null || !view.contains(key)) continue;
            double x=(CubePos.x(key)<<4)+8-p.getX(), y=(CubePos.y(key)<<4)+8-p.getEyeY();
            double z=(CubePos.z(key)<<4)+8-p.getZ();
            var look=p.getLookAngle();
            double dot=x*look.x+y*look.y+z*look.z;
            if (dot>0 && 4*dot*dot>=x*x+y*y+z*z) return true;
        }
        return false;
    }

    public void opened(long key) {
        if (!tracking()) return;
        if (openings.add(key) && openings.size()>256) openings.removeFirstLong();
    }

    public int schedulePriority(long key, int distance) {
        return priority.contains(key) ? Math.min(2,distance) : distance;
    }

    // Large queues bypass priority sorting and stream nearest-first instead.
    public LongPredicate nearestFirst(LongLinkedOpenHashSet pending, LongPredicate visit) {
        if (priority.isEmpty()) return visit;
        return new LongPredicate() {
            private boolean offered;
            @Override public boolean test(long key) {
                if (!offered && pending.contains(key) && cubes.tracker().priority(key)>2) {
                    offered=true;
                    var it=priority.iterator();
                    while (it.hasNext()) if (!visit.test(it.nextLong())) return false;
                }
                return (offered && priority.contains(key)) || visit.test(key);
            }
        };
    }

    public boolean deferBatch(long key) {
        return tracking() && !cubes.isComing(key) && buried(CubePos.x(key),CubePos.y(key),CubePos.z(key));
    }

    // A resident TD tile is authoritative. Never call fetchHeightmap on this thread.
    private Ground surface(int cx,int cz) {
        long key=ChunkPos.asLong(cx,cz);
        Ground cached=ground.get(key);
        if (cached!=null) return cached;
        var provider=LocalTerrainProvider.peekInstance();
        var settings=WorldOrogenyRiverState.settings();
        if (provider==null || settings==null) return null;
        int size=TerrainDiffusionConfig.tileSize();
        int x=cx<<4,z=cz<<4, left=x-Math.floorMod(x,size), top=z-Math.floorMod(z,size);
        var data=provider.peekHeightmap(top,left,top+size,left+size);
        if (data==null || x-left+16>size || z-top+16>size) return null;
        int min=Integer.MAX_VALUE, west=min, east=min, north=min, south=min;
        var water=data.orogenyWater;
        for (int dx=x;dx<x+16;dx++) for (int dz=z;dz<z+16;dz++) {
            int h=HeightConverter.convertToMinecraftHeight(data.heightmap[dz-top][dx-left],
                    settings.scale(),settings.terrainProfile())-1;
            if (water!=null && water.contains(dx,dz)) {
                int bed=water.surfaceY[dz-water.minZ][dx-water.minX];
                if (bed!=Short.MIN_VALUE) h=Math.min(h,bed);
            }
            min=Math.min(min,h);
            if (dx==x) west=Math.min(west,h);
            if (dx==x+15) east=Math.min(east,h);
            if (dz==z) north=Math.min(north,h);
            if (dz==z+15) south=Math.min(south,h);
        }
        if (ground.size()>=16384) ground.clear();
        Ground result=new Ground(min,west,east,north,south);
        ground.put(key,result);
        return result;
    }

    @Override public int floorCube(int x,int z) {
        Ground owner=surface(x,z);
        if (owner==null) return Integer.MIN_VALUE;
        Ground west=surface(x-1,z), east=surface(x+1,z);
        Ground north=surface(x,z-1), south=surface(x,z+1);
        if (west==null || east==null || north==null || south==null) return Integer.MIN_VALUE;
        // A cliff's first exposed block is one ABOVE the adjoining ground.
        int edge=Math.min(Math.min(west.east,east.west),Math.min(north.south,south.north));
        return Math.min(owner.low,edge+1)>>4;
    }
    @Override public boolean buried(int x,int y,int z) {
        return tracking() && y<floorCube(x,z);
    }
    @Override public boolean nearViewer(int x,int y,int z) {
        for (int i=0;i<playerViews.size();i++) {
            var view=playerViews.get(i);
            if (Math.abs(view.centerX()-x)<=PLAYER_RADIUS && Math.abs(view.centerY()-y)<=PLAYER_RADIUS
                    && Math.abs(view.centerZ()-z)<=PLAYER_RADIUS) return true;
        }
        return false;
    }
    @Override public boolean seenFromInside(int x,int y,int z) {
        long key=CubePos.asLong(x,y,z);
        if (!reachable.contains(key)) return false;
        opened(key);
        return true;
    }
    @Override public boolean opensInto(int x,int y,int z,int dx,int dy,int dz) {
        if (!open.test(x,y,z,dx,dy,dz)) return false;
        opened(CubePos.asLong(x+dx,y+dy,z+dz));
        return true;
    }
}
