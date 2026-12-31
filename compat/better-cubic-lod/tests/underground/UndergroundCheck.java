import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.server.BuriedCubes;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel.Column;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import dev.juyoung.bettercubiclod.SubsurfacePrefetch;
import java.util.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureStart.Piece;

public final class UndergroundCheck {
    private static final class CustomWriter {}

    private static Set<Long> box(int x0,int x1,int y0,int y1,int z0,int z1) {
        Set<Long> keys=new HashSet<>();
        for (int x=x0; x<=x1; x++) for (int y=y0; y<=y1; y++) for (int z=z0; z<=z1; z++)
            keys.add(CubePos.asLong(x,y,z));
        return keys;
    }

    private static void expect(ServerLevel level, long[] keys, Set<Long> expected) {
        Set<Long> actual=new HashSet<>();
        for (long key : keys) assert actual.add(key) : "duplicate";
        assert actual.equals(expected) : "selection " + actual.size() + " expected " + expected.size();
        var tracker=level.bcc$cubic().tracker();
        Set<Long> wanted=new HashSet<>();
        tracker.forEachWanted(key->wanted.add(key));
        assert wanted.equals(expected) : "stale or missing view " + wanted.size();
    }

    private static void movement() {
        var level = new ServerLevel();
        var id = new UUID(0L,1L);
        assert SubsurfacePrefetch.depth(0,false)==80;
        assert SubsurfacePrefetch.depth(-0.1,true)==96;
        assert SubsurfacePrefetch.depth(-3.5,false)==164;
        assert SubsurfacePrefetch.depth(-50,false)==256;
        expect(level,SubsurfacePrefetch.sample(level,id,8,84,-8,0,0,0,false),box(0,0,0,5,-1,-1));
        // Approaching an X edge keeps the current and predicted columns.
        expect(level,SubsurfacePrefetch.sample(level,id,15.9,84,-8,0.2,0,0,false),box(0,1,0,5,-1,-1));
        // Diagonal across zero on both axes. Old forecasts must be retired.
        var both = box(-1,-1,-1,5,-1,-1);
        both.addAll(box(0,0,-1,5,0,0));
        expect(level,SubsurfacePrefetch.sample(level,id,-0.1,84,-0.1,0.3,0,0.3,true),both);
        expect(level,SubsurfacePrefetch.sample(level,id,8,84,-8,0,-3.5,0,false),box(0,0,-4,5,-1,-1));
        SubsurfacePrefetch.release(level,id);
        expect(level,new long[0],Set.of());
    }

    private static void structures(boolean custom, boolean surface) {
        var level = new ServerLevel();
        var cols=level.bcc$cubic().columns;
        var owner=new Column();
        var ref=new Column();
        cols.put(ChunkPos.asLong(0,-2),owner);
        cols.put(ChunkPos.asLong(1,-1),ref);
        ref.refs.put("start",Set.of(ChunkPos.asLong(0,-2)));
        // Empty intervening cubes in this 3x3 footprint must stay deferred for
        // a separable structure. An indivisible writer needs all 90 cubes.
        var bounds=new BoundingBox(15,-30,-17,32,115,0);
        var entrance=new Piece(new BoundingBox(15,75,-17,16,89,-16));
        var cellar=new Piece(new BoundingBox(31,-30,-1,32,-17,0));
        var roof=new Piece(new BoundingBox(31,110,-1,32,115,0));
        var pieces=List.of(entrance,cellar,roof);
        var start=new StructureStart(custom ? new CustomWriter() : new StructureStart.Vanilla(),bounds,pieces);
        owner.starts.put("start",start);
        int y=surface?5:-2;
        var expected=custom ? box(0,2,-2,7,-2,0)
                : surface ? box(0,1,4,5,-2,-1) : box(1,2,-2,-2,-1,0);
        // No neighbouring world is loaded on a miss.
        expect(level,SubsurfacePrefetch.structure(level,1,-1,8,8),Set.of());
        expect(level,SubsurfacePrefetch.structure(level,1,-1,y,y),expected);
        long active=SubsurfacePrefetch.stats(level).get("activeStructures");
        expect(level,SubsurfacePrefetch.structure(level,1,-1,y,y),expected);
        assert SubsurfacePrefetch.stats(level).get("activeStructures")==active;
        assert owner.starts.get("start")==start && start.getPieces().equals(pieces);
        assert cols.size()==2;
    }

    private static void cliffs() {
        var level = new ServerLevel();
        // Plane at Y=160 and a single exposed edge at Y=63 east of the target.
        for (short[] row : LocalTerrainProvider.TILE.heightmap) Arrays.fill(row,(short)161);
        LocalTerrainProvider.TILE.heightmap[36][48]=64;
        SubsurfacePrefetch.sample(level,new UUID(0L,2L),40,164,40,0,0,0,false);
        var prefetch=level.bcc$cubic().bettercubiclod$prefetch();
        assert prefetch.floorCube(2,2)==4; // Y=64 is the first exposed wall block.
        assert !prefetch.buried(2,4,2);
        assert prefetch.buried(2,3,2);
        assert prefetch.floorCube(3,2)==3;
        assert prefetch.floorCube(6,6)==10;
        assert prefetch.deferBatch(CubePos.asLong(6,9,6));
        assert !prefetch.deferBatch(CubePos.asLong(2,9,2)); // descent request
        assert !prefetch.deferBatch(CubePos.asLong(6,10,6));

        var tile=LocalTerrainProvider.TILE;
        tile.heightmap[144][144]=1; // diagonal
        tile.heightmap[134][145]=1; // one block in from east edge
        assert prefetch.floorCube(8,8)==10;
        tile.heightmap[165][159]=-1; // west edge at -2
        tile.heightmap[191][195]=37; // north
        tile.heightmap[240][230]=71; // south
        assert prefetch.floorCube(10,10)==-1;
        assert prefetch.floorCube(12,12)==2;
        assert prefetch.floorCube(14,14)==4;
        tile.orogenyWater=new LocalTerrainProvider();
        tile.orogenyWater.surfaceY=new short[][]{{79}};
        tile.orogenyWater.minX=272;
        tile.orogenyWater.minZ=258;
        assert prefetch.floorCube(16,16)==5;
        assert prefetch.floorCube(17,16)==4;
        tile.orogenyWater=null;
        tile.available=false;
        assert prefetch.floorCube(24,24)==Integer.MIN_VALUE;
        tile.available=true;
        assert prefetch.floorCube(24,24)==10;
    }

    private static void playerRadius() {
        for (short[] row : LocalTerrainProvider.TILE.heightmap) Arrays.fill(row,(short)161);
        var level=new ServerLevel();
        var cubes=level.bcc$cubic();
        var id=new UUID(0,4);
        var planner=cubes.bettercubiclod$prefetch();
        var tracker=cubes.tracker();
        var player=CubeTrackingView.of(0,5,0,12,8,-4,45);
        tracker.update(id,player);
        level.players.add(new ServerLevel.Player(id,8,88,8,88,true,false,false,false));
        planner.tick();
        // One narrow request away from the player's own column, like a structure.
        var ticket=cubes.addTemporaryViewer(CubeTrackingView.of(8,5,0,0,0,5,5),50);
        var origins=new ArrayList<CubeTrackingView>();
        planner.forEachPlayerView(origins::add);
        assert origins.equals(List.of(player));
        var held=new BuriedCubes(planner);
        var legacy=new BuriedCubes(planner);
        var near=box(-1,1,4,6,-1,1);
        var far=box(5,11,2,8,-3,3);
        int immediate=0;
        for (long key : box(-3,3,2,8,-3,3)) {
            if (!held.hold(key)) {
                assert near.contains(key);
                immediate++;
            }
        }
        assert immediate==27;
        for (long key : far) {
            assert held.hold(key);
            assert legacy.hold(key);
        }
        var oldReleased=new LongOpenHashSet();
        tracker.forEachCenter((x,y,z)->legacy.releaseNear(x,y,z,3,oldReleased::add));
        assert oldReleased.size()==343;
        var pending=new LongLinkedOpenHashSet();
        planner.releaseNearPlayers(held,pending::add);
        assert pending.isEmpty();
        planner.promote(held,pending);
        assert held.isHeld(CubePos.asLong(1,2,0)); // beside descent, not on it
        assert !held.isHeld(CubePos.asLong(0,2,0));
        assert held.isHeld(CubePos.asLong(8,5,1)); // beside structure
        cubes.removeTemporaryViewer(ticket);

        // Moving into the held region as a spectator releases just the player box.
        SubsurfacePrefetch.sample(level,id,15.9,88,8,0.2,0,0,false);
        level.players.set(0,new ServerLevel.Player(id,136,88,8,88,true,false,false,true));
        var spectator=CubeTrackingView.of(8,5,0,12,8,-4,45);
        tracker.update(id,spectator);
        planner.tick();
        assert planner.tracking() && planner.buried(8,2,0);
        assert SubsurfacePrefetch.stats(level).get("activeDescent")==0;
        origins.clear();
        tracker.forEachView(origins::add);
        assert origins.equals(List.of(spectator)) : "stale movement viewer";
        pending.clear();
        planner.releaseNearPlayers(held,pending::add);
        assert new HashSet<Long>(pending).equals(box(7,9,4,6,-1,1));
        assert held.isHeld(CubePos.asLong(8,2,0));
        level.players.clear();
        planner.tick();
        assert !planner.tracking();
        System.out.println("Held cube release: temporary center 343 -> 0, player 27");
    }

    private static void cavern() {
        var level=new ServerLevel();
        var cubes=level.bcc$cubic();
        var id=new UUID(0,3);
        level.players.add(new ServerLevel.Player(id,8,88,8,88,true,false,false,true));
        cubes.tracker().update(id,CubeTrackingView.of(0,5,0,8,4,-4,45));
        boolean[] open={false};
        var reachable=new LongOpenHashSet();
        var planner=new SubsurfacePrefetch(cubes,reachable,(x,y,z,dx,dy,dz)->
                open[0] && x==4 && y==5 && z==0 && dx==1);
        planner.tick();
        var held=new BuriedCubes(planner);
        cubes.buried=held;
        long front=CubePos.asLong(5,5,0), rear=CubePos.asLong(-4,5,0);
        long near=CubePos.asLong(1,5,0), wall=CubePos.asLong(4,5,1);
        assert held.hold(front) && held.hold(wall);
        assert planner.deferBatch(front) && planner.deferBatch(wall);
        var pending=new LongLinkedOpenHashSet();
        pending.add(near);
        reachable.add(rear);
        assert !held.hold(rear);
        pending.add(rear);
        open[0]=true;
        held.releaseOpenedInto(CubePos.asLong(4,5,0),pending::add);
        assert held.isHeld(wall) && !held.isHeld(front) && pending.contains(front);
        assert !planner.deferBatch(front) && planner.deferBatch(wall);
        planner.promote(held,pending);
        assert planner.schedulePriority(front,5)==2;
        assert planner.schedulePriority(rear,4)==4;
        assert planner.schedulePriority(near,1)==1;
        var order=new ArrayList<Long>();
        var visit=planner.nearestFirst(pending,key->order.add(key));
        cubes.tracker().forEachNearestFirst(key->!pending.contains(key) || visit.test(key));
        assert order.equals(List.of(near,front,rear)) : order;
        order.clear();
        var limited=planner.nearestFirst(pending,key->{order.add(key);return key!=front;});
        cubes.tracker().forEachNearestFirst(key->!pending.contains(key) || limited.test(key));
        assert order.equals(List.of(near,front));
        pending.remove(front);
        planner.promote(held,pending);
        assert planner.schedulePriority(front,5)==5;
    }

    public static void main(String[] args) {
        if (!UndergroundCheck.class.desiredAssertionStatus()) throw new AssertionError("Use -ea");
        movement();
        for (boolean custom : new boolean[]{false,true})
            for (boolean surface : new boolean[]{false,true}) structures(custom,surface);
        cliffs();
        playerRadius();
        cavern();
        int windows=0;
        for (int lo=-4;lo<46;lo++) for (int hi=lo;hi<46;hi++) {
            int mid=(lo+hi)>>1;
            var view=CubeTrackingView.of(60,mid,-64,0,hi-mid,lo,hi);
            Set<Long> actual=new HashSet<>();
            view.forEach(key->actual.add(key));
            assert actual.equals(box(60,60,lo,hi,-64,-64));
            windows++;
        }
        System.out.println("PASS movement, cliffs, rivers, cave priority, 4 structure cases, "+windows+" vertical windows");
    }
}
