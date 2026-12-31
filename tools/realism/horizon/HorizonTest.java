package com.github.xandergos.terraindiffusionmc.client.horizon;

import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static com.github.xandergos.terraindiffusionmc.client.horizon.HorizonMesh.*;

public final class HorizonTest {
    private static void previewRequiresOptIn() {
        var flags = new Properties();
        var off = new HorizonOptions(false, false, false);
        assert HorizonOptions.read(flags).equals(off);
        flags.setProperty("td.realism.horizon.trace", "true");
        flags.setProperty("td.realism.horizon.voxy", "true");
        assert HorizonOptions.read(flags).equals(off) : "diagnostics must not change Voxy rendering";
        flags.setProperty("td.realism.horizon.panorama", "true");
        for (String value : List.of("false", "", "invalid")) {
            flags.setProperty("td.realism.horizon", value);
            assert HorizonOptions.read(flags).equals(off);
        }
        flags.setProperty("td.realism.horizon", "true");
        assert HorizonOptions.read(flags).equals(new HorizonOptions(true, false, true));
        flags.remove("td.realism.horizon.panorama");
        flags.remove("td.realism.horizon.voxy");
        assert HorizonOptions.read(flags).equals(new HorizonOptions(true, true, false));
        flags.setProperty("td.realism.horizon.voxy", "false");
        assert HorizonOptions.read(flags).equals(new HorizonOptions(true, false, false));
    }

    public static void main(String[] args) {
        previewRequiresOptIn();
        Terrain ocean = (x, z) -> new Sample(-20, 1, 5);
        Terrain wooded = (x, z) -> new Sample(80, .8f, 8);
        Terrain partial = (x, z) -> x < 0 ? wooded.at(x, z) : null;
        var bounds = List.of(new Bounds(-7, 72, 490, 7, 105, 510),
                new Bounds(-8, -45, 480, 8, 20, 496), new Bounds(-3, 75, 12, 3, 95, 18));
        var empty = HorizonMesh.build(0, 80, 0, 192, 13, (x, z) -> null, bounds);
        assert empty.cells().isEmpty() && empty.shapes().isEmpty() && empty.ray(0) == null;
        var limited = HorizonMesh.build(0, 80, 0, 192, 13, partial, bounds);
        assert limited.cells().stream().allMatch(c -> c.x() + c.size() < 0);
        var frame = HorizonMesh.build(0, 80, 0, 192, 13, wooded, bounds);
        var replay = HorizonMesh.build(0, 80, 0, 192, 13, wooded, bounds);
        assert frame.cells().equals(replay.cells()) && frame.shapes().equals(replay.shapes());
        assert frame.cells().size() > limited.cells().size();
        assert frame.shapes().stream().filter(s -> !s.tree()).count() == 1 : "only known above-ground starts";
        assert frame.shapes().stream().anyMatch(Shape::tree);
        assert frame.shapes().stream().noneMatch(s -> s.tree() && Math.abs(s.x())<=17 && Math.abs(s.z()-500)<=20)
                : "trees inside a confirmed building";
        assert frame.ray(0) != null && frame.ray(0).crownColor() == 0xffbf865b;
        assert frame.ray(-1) == frame.ray(RAYS - 1);
        Set<Integer> steps = new HashSet<>();
        Set<Long> coverage = new HashSet<>();
        for (var cell : frame.cells()) {
            steps.add(cell.size());
            assert outside(0, 0, 192, cell.x(), cell.z(), cell.size());
            for (int x = cell.x(); x < cell.x() + cell.size(); x += 16)
                for (int z = cell.z(); z < cell.z() + cell.size(); z += 16)
                    assert coverage.add(((long)x << 32) ^ (z & 0xffffffffL)) : "overlapping previews";
        }
        assert steps.equals(Set.of(16, 32, 64));
        assert coverage.size() == (RANGE / 8) * (RANGE / 8) - 24 * 24;
        var sea = HorizonMesh.build(-151, 80, 32, 192, 14, ocean, bounds);
        assert sea.shapes().isEmpty() && sea.cells().stream().allMatch(c -> c.nw() == 63 && c.se() == 63);
        // Identical elevations, different climate. Coverage must interpolate without
        // changing mesh heights, and a frozen-looking coastal slope is still dry land.
        int[] shades = new int[3];
        for (int k = 0; k < shades.length; k++) {
            var sample = new Sample(63, 0, -2, false, k * .5f);
            var strip = HorizonMesh.build(0, 80, 0, 192, 13,
                    (x,z) -> x >= 192 && x <= 208 && z >= 0 && z <= 16 ? sample : null, List.of());
            var cell = strip.cells().getFirst();
            assert cell.nw() == 63 && cell.ne() == 63;
            shades[k] = cell.color() & 255;
        }
        assert shades[0] < shades[1] && shades[1] < shades[2] : "snow transition lost";
        var ridge = HorizonMesh.build(0, 80, 0, 192, 13, (x, z) -> new Sample((z & 31) == 16 ? 120 : 75, 0, 0), List.of());
        var border = ridge.cells().stream().filter(c -> c.x() == 688 && c.z() == 0).findFirst().orElseThrow();
        assert border.se() == 75 && border.sw() == 120 : "coarse edge mismatch";
        var noTrees = HorizonMesh.build(0,80,0,192,13,wooded,bounds,new Options(false,true,false));
        assert noTrees.shapes().size() == 1 && !noTrees.shapes().getFirst().tree();
        var noBuildings = HorizonMesh.build(0,80,0,192,13,wooded,bounds,new Options(true,false,false));
        assert noBuildings.shapes().stream().allMatch(Shape::tree);
        var reduced = HorizonMesh.build(0,80,0,192,13,wooded,bounds,new Options(false,false,true));
        assert reduced.cells().size() < frame.cells().size()/2 && reduced.shapes().isEmpty();
        var lake = HorizonMesh.build(0,80,0,192,13,(x,z) -> new Sample(85,1,16,true),bounds);
        assert lake.shapes().isEmpty() && lake.cells().stream().allMatch(c -> c.se()==85);
        var giant = HorizonMesh.build(0,80,0,192,13,wooded,List.of(new Bounds(100,65,300,380,116,400)));
        assert giant.shapes().stream().allMatch(Shape::tree) : "village-sized rectangle became a single building";
        var upload = new HorizonTriangles(frame);
        assert upload.vertices.length % 12 == 0;
        assert new HorizonTriangles(noBuildings).buildings == null;
        if (Boolean.getBoolean("td.realism.horizon.trace")) {
            assert upload.buildings.equals(new HorizonTriangles.BuildingBatch(1,0,80,500));
            var two = HorizonMesh.build(0,80,0,192,13,wooded,
                    List.of(bounds.getFirst(), new Bounds(-606,77,-7,-594,92,7)));
            assert new HorizonTriangles(two).buildings.equals(new HorizonTriangles.BuildingBatch(2,0,80,500));
        } else assert upload.buildings == null;
        assert java.util.Arrays.equals(upload.vertices,new HorizonTriangles(replay).vertices);
        var remote = new HorizonTriangles(HorizonMesh.build(-29_700_123,100,26_000_004,352,13,wooded,List.of()));
        for (int i=0; i<remote.vertices.length; i+=4) {
            assert Math.abs(remote.vertices[i]) <= RANGE+64 && Math.abs(remote.vertices[i+2]) <= RANGE+64;
        }
        Terrain ridgeEdge = (x,z) -> x<=0 ? new Sample(150,.66f,5) : null;
        var joined = new HorizonField(0,0,ridgeEdge,wooded);
        assert joined.known>0 && joined.estimated>0;
        assert joined.at(-16,0).y()==150 && joined.at(0,0).y()==150;
        assert joined.at(16,0).y()==140 && joined.at(32,0).y()==130 && joined.at(112,0).y()==80;
        assert new HorizonField(0,0,ridgeEdge,null).at(16,0)==null;
        float[] weighted = new float[7*4];
        for (int i=0; i<4; i++) {
            weighted[i]=(i%2==0?-10:20)*(i+1);
            weighted[24+i]=i+1;
        }
        var prior = new HorizonField.Prior(weighted,-1,-1,2,2,255);
        assert prior.at(-128,-128)==-100;
        assert Math.abs(prior.at(-1,-1)-149.0196f)<.01f;
        assert Float.isNaN(prior.at(222,222));
        weighted[24]=0;
        assert Float.isNaN(new HorizonField.Prior(weighted,-1,-1,2,2,255).at(-127,-127));
        System.out.printf("PASS steps=%s cells=%d details=%d terrainCoverage=%d%n",steps, frame.cells().size(),
                frame.shapes().size(), coverage.size());
    }
}
