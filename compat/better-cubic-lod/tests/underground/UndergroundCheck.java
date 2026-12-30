import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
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
        assert prefetch.floorCube(2,2)==1;
        assert !prefetch.buried(2,3,2);
        assert prefetch.buried(2,0,2);
        assert prefetch.floorCube(6,6)==8;
    }

    public static void main(String[] args) {
        if (!UndergroundCheck.class.desiredAssertionStatus()) throw new AssertionError("Use -ea");
        movement();
        for (boolean custom : new boolean[]{false,true})
            for (boolean surface : new boolean[]{false,true}) structures(custom,surface);
        cliffs();
        int windows=0;
        for (int lo=-4;lo<46;lo++) for (int hi=lo;hi<46;hi++) {
            int mid=(lo+hi)>>1;
            var view=CubeTrackingView.of(60,mid,-64,0,hi-mid,lo,hi);
            Set<Long> actual=new HashSet<>();
            view.forEach(key->actual.add(key));
            assert actual.equals(box(60,60,lo,hi,-64,-64));
            windows++;
        }
        System.out.println("PASS movement, cliffs, 4 structure cases, "+windows+" vertical windows");
    }
}
