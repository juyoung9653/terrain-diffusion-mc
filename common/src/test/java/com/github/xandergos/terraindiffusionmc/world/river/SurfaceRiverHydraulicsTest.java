package com.github.xandergos.terraindiffusionmc.world.river;

import java.util.List;
import java.util.Map;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverHydraulics.Sediment.*;

/** Offline controls for flow and surface sediment selection. */
public final class SurfaceRiverHydraulicsTest {
    public static void main(String[] args) {
        double still = SurfaceRiverHydraulics.speed(0, 2, 0);
        double run = SurfaceRiverHydraulics.speed(.02, 2, 0);
        double rapid = SurfaceRiverHydraulics.speed(.10, 2, 0);
        require(still > 0 && still < run && run < rapid, "slope did not strengthen current");
        require(SurfaceRiverHydraulics.speed(.10, 2, .95) < rapid, "outer edge current did not weaken");
        require(SurfaceRiverHydraulics.speed(.02, 4, 0) > run, "deeper center current did not strengthen");
        require(SurfaceRiverHydraulics.speed(8, 30, 0) <= .95, "current escaped its upper bound");
        require(SurfaceRiverHydraulics.speed(Double.NaN, 2, 0) == 0, "nonfinite gradient produced current");
        require(SurfaceRiverHydraulics.speed(.02, 0, 0) == 0, "dry cell produced current");

        require(SurfaceRiverHydraulics.bed(0, 1, .9, .20) == CLAY, "protected silty edge");
        require(SurfaceRiverHydraulics.bed(.005, 1, .9, .61) == SAND, "sandy shallow edge");
        require(SurfaceRiverHydraulics.bed(.02, 2, 0, .53) == GRAVEL, "moving channel gravel");
        require(SurfaceRiverHydraulics.bed(.10, 2, 0, .53) == ROCK, "rapid did not expose rock");
        require(SurfaceRiverHydraulics.bank(.10, 0, .10) == ORIGINAL, "unchanged bank was repainted");
        require(SurfaceRiverHydraulics.bank(.10, 2, .82) == GRAVEL, "newly exposed steep bank");

        double largestStep = 0;
        for (int z = -32; z < 32; z++) for (int x = -48; x < 48; x++) {
            double patch = SurfaceRiverHydraulics.patch(919, x, z);
            require(patch >= 0 && patch <= 1, "patch out of bounds");
            require(patch == SurfaceRiverHydraulics.patch(919, x, z), "patch changed on repeat");
            largestStep = Math.max(largestStep, Math.abs(patch - SurfaceRiverHydraulics.patch(919, x + 1, z)));
        }
        require(largestStep < .13, "a sediment patch changed abruptly between columns");
        require(SurfaceRiverHydraulics.patch(919, 21, -38) != SurfaceRiverHydraulics.patch(920, 21, -38),
                "seed did not change the patches");
        testScaledCrossSection();
        testBendAndSediment();
        testConfinedChannel();
        testConfluence();
        testNaturalBed();
        testGentleShore();
        testHigherNeighbour();
        testMouthSide();
        testShapedBed();
        testRapidAndPool();
        testConfluenceDeposits();
        testV7RetainsHigherNeighbour();
        testOffsetRapids();
        testInlandBanks();
        testInlandEnd();
        System.out.println("Surface river hydraulics: flow bounds, sediment controls and patch continuity passed");
    }

    private static void testInlandEnd() {
        for (int drop : new int[]{0, 5}) for (int scale = 1; scale <= 6; scale++) {
            var s = new RiverGeometry.Segment(1, 2, 32, 16, 32, 48, 75 + drop, 75, 5, 5);
            var wet = SurfaceRiverPlan.region(0, 0, 96, scale, List.of(s), Map.of(s, points(s)),
                    32, 32, Map.of(s, new SurfaceRiverPlan.ReachHydraulics(5, 5, 0, 0, null, true)),
                    true, true, true, true, true, true, 42);
            var normal = SurfaceRiverPlan.region(0, 0, 96, scale, List.of(s), Map.of(s, points(s)),
                    32, 32, Map.of(s, new SurfaceRiverPlan.ReachHydraulics(5, 5)),
                    true, true, true, true, true, true, 42);
            float previous = 0;
            for (int z = 16; z <= 52; z++) {
                var sample = wet.sample(32, z, 78);
                var control = normal.sample(32, z, 78);
                require(depth(sample) >= 1 && depth(sample) <= depth(control), "dry or scoured terminal");
                require(sample.column().waterY() == control.column().waterY() && sample.inlandMix() >= previous,
                        "terminal gradient");
                if (drop != 0) require(depth(sample) == depth(control), "rapid lost its water column");
                if (z < 32) require(sample.equals(control), "upstream changed");
                if (z >= 48) require((drop != 0 || depth(sample) == 1) && SurfaceRiverHydraulics.speedV5(sample) < .02,
                        "current at a closed bank");
                previous = sample.inlandMix();
            }
        }
    }

    private static void testScaledCrossSection() {
        double shallow = SurfaceRiverHydraulics.speedV2(.020, 1, 3, 1, 0, 0);
        double deep = SurfaceRiverHydraulics.speedV2(.020, 4, 3, 1, 0, 0);
        double wide = SurfaceRiverHydraulics.speedV2(.020, 4, 10, 1, 0, 0);
        require(shallow < deep && deep < wide, "scoured deeper or wider water has no additional current");
        for (int scale = 1; scale <= 6; scale++) {
            require(wide == SurfaceRiverHydraulics.speedV2(.020, 4 * scale, 10 * scale, scale, 0, 0),
                    "world scale changed the same native cross-section");
            require(SurfaceRiverHydraulics.patch(919, 21, -38, 1)
                    == SurfaceRiverHydraulics.patch(919, 21 * scale, -38 * scale, scale), "patch scale mismatch");
        }
        require(wide < SurfaceRiverHydraulics.speedV2(.070, 4, 10, 1, 0, 0), "steep water did not speed up");
        require(SurfaceRiverHydraulics.speedV2(.020, 4, 10, 1, .95, 0) < wide, "near bank keeps center speed");
        require(SurfaceRiverHydraulics.speedV2(8, 30, 36, 6, -.9, 1) <= .95, "rapid speed not bounded");
        require(SurfaceRiverHydraulics.speedV2(Double.NaN, 4, 10, 1, 0, 0) == 0
                && SurfaceRiverHydraulics.speedV2(.020, 0, 10, 1, 0, 0) == 0, "invalid or dry column got a current");
    }

    private static void testBendAndSediment() {
        double inside = SurfaceRiverHydraulics.speedV2(.023, 3, 5, 1, .72, .82);
        double outside = SurfaceRiverHydraulics.speedV2(.023, 3, 5, 1, -.72, .82);
        require(inside < outside, "bend does not slow inner point bar");
        require(inside == SurfaceRiverHydraulics.speedV2(.023, 3, 5, 1, -.72, -.82), "bend sign not symmetric");
        double flat = SurfaceRiverHydraulics.speedV2(.005, 2, 6, 1, .55, .05);
        double steep = SurfaceRiverHydraulics.speedV2(.100, 2, 6, 1, .55, .05);
        int fineInner = 0, fineOuter = 0, fineFlat = 0, fineSteep = 0, rockFlat = 0, rockSteep = 0;
        for (int i = 0; i < 100; i++) {
            double patch = (i + .5) / 100;
            if (fine(SurfaceRiverHydraulics.bedV2(.023, inside, .72, .82, patch))) fineInner++;
            if (fine(SurfaceRiverHydraulics.bedV2(.023, outside, -.72, .82, patch))) fineOuter++;
            var flatSediment = SurfaceRiverHydraulics.bedV2(.005, flat, .55, .05, patch);
            var steepSediment = SurfaceRiverHydraulics.bedV2(.100, steep, .55, .05, patch);
            if (fine(flatSediment)) fineFlat++;
            if (fine(steepSediment)) fineSteep++;
            if (flatSediment == ROCK) rockFlat++;
            if (steepSediment == ROCK) rockSteep++;
        }
        require(fineInner > fineOuter + 30, "the inside bend did not accumulate fine bed material");
        require(fineFlat > fineSteep + 25 && rockSteep > rockFlat + 25, "mountain bed did not differ from the plains");
        require(SurfaceRiverHydraulics.bankV2(.055, 2, -.9, .8, .29) == GRAVEL
                && SurfaceRiverHydraulics.bankV2(.055, 2, .9, .8, .29) == ORIGINAL,
                "eroded outer bank did not expose more gravel");
        require(SurfaceRiverHydraulics.bankV2(.008, 0, .9, .8, .99) == ORIGINAL,
                "an uncut bank was repainted");
    }

    private static boolean fine(SurfaceRiverHydraulics.Sediment sediment) {
        return sediment == SAND || sediment == CLAY;
    }

    private static void testConfinedChannel() {
        for (int scale = 1; scale <= 6; scale++) {
            double open = 2 + 7 * Math.sqrt(scale), confined = 2 + 2 * Math.sqrt(scale);
            var wide = new RiverGeometry.Segment(1, 2, 4, 8, 28, 8, 80, 79, open, open);
            var narrow = new RiverGeometry.Segment(1, 2, 4, 8, 28, 8, 80, 79, confined, confined);
            var query = reach(0, 32, scale, narrow, open);
            var narrowColumn = query.sample(15, 8, 80);
            var wideColumn = reach(0, 32, scale, wide, open).sample(15, 8, 80);
            int deep = depth(narrowColumn), shallow = depth(wideColumn);
            require(narrowColumn.column().waterY() == wideColumn.column().waterY(), "confinement changed surface Y");
            require(deep > shallow && deep <= 5 + scale, "same discharge did not deepen the confined bed");
            require(speedV4(narrowColumn) > speedV4(wideColumn), "same discharge did not accelerate the confined water");
            require(narrowColumn.column().sealY() == narrowColumn.column().groundY() - 3, "liner lost its thickness");
            require(query.sample(16, 8, 80).equals(reach(16, 16, scale, narrow, open).sample(16, 8, 80))
                    && narrowColumn.equals(reach(0, 16, scale, narrow, open).sample(15, 8, 80)),
                    "confined channel changed at a region or chunk boundary");
            var bank = query.sample(15, 8 + (int) Math.floor(confined) + 1, 80).column();
            require(bank.active() && bank.waterY() == Integer.MIN_VALUE && bank.groundY() > narrowColumn.column().waterY(),
                    "confinement removed the dry retaining bank");
            var legacy = SurfaceRiverPlan.region(0, 0, 32, scale, List.of(narrow),
                    Map.of(narrow, points(narrow)), 24, 24).sample(15, 8, 80);
            require(legacy.confinement() == 1 && depth(legacy) < deep, "confinement leaked into the old plan");
        }
        var narrow = new RiverGeometry.Segment(1, 2, 4, 8, 28, 8, 80, 79, 4, 4);
        var plan = reach(0, 32, 1, narrow, 9);
        require(depth(plan.sample(4, 8, 95)) == 1, "safe last-block cut no longer keeps a wet center");
        require(!plan.sample(4, 8, 96).column().active(), "confinement overcut a canyon wall");
        require(!plan.sample(4, 8, 75).column().active(), "confinement filled a deep ravine above its limit");
        require(SurfaceRiverHydraulics.speedV4(9, 30, 9, 1, 0, 0, 2.5) <= .95,
                "confined rapid exceeded the current cap");
    }

    private static void testConfluence() {
        var in = new RiverGeometry.Segment(1, 2, 4, 16, 16, 16, 80, 79, 5, 5);
        var out = new RiverGeometry.Segment(2, 3, 16, 16, 16, 4, 79, 78, 5, 5);
        var paths = Map.of(in, points(in), out, points(out));
        var hydraulics = Map.of(in, new SurfaceRiverPlan.ReachHydraulics(7, 7),
                out, new SurfaceRiverPlan.ReachHydraulics(7, 7));
        var first = SurfaceRiverPlan.region(0, 0, 32, 1, List.of(in, out), paths, 24, 24, hydraulics);
        var reverse = SurfaceRiverPlan.region(0, 0, 32, 1, List.of(out, in), paths, 24, 24, hydraulics);
        var approach = first.sample(15, 16, 79);
        var join = first.sample(16, 16, 79);
        var exit = first.sample(16, 15, 79);
        require(join.equals(reverse.sample(16, 16, 79)), "junction depends on segment iteration order");
        require(join.downstreamX() == 0 && join.downstreamZ() == -1, "junction points into the tributary");
        require(approach.downstreamX() > 0 && approach.downstreamZ() < -.9 && exit.downstreamZ() == -1,
                "incoming current did not turn toward the outlet");
        require(approach.column().waterY() >= join.column().waterY()
                && join.column().waterY() >= exit.column().waterY(), "junction water runs uphill");
        require(depth(approach) > 0 && depth(join) > 0 && depth(exit) > 0, "junction has a dry step");
    }

    private static void testNaturalBed() {
        int poolBed = 77;
        require(SurfaceRiverMorphology.rasterDepth(2.8, 79.49, 79, 6) == 79 - poolBed
                        && SurfaceRiverMorphology.rasterDepth(2.8, 79.51, 80, 6) == 80 - poolBed,
                "the bed rose together with the rounded water surface");
        var riffle = new SurfaceRiverPlan.Sample(new RiverGeometry.Column(true, 79, 80, 81, 5, 76),
                0, 1, .025, 0, 0, 1, 1, .8, false);
        var pool = new SurfaceRiverPlan.Sample(new RiverGeometry.Column(true, 76, 80, 81, 5, 73),
                0, 1, .025, 0, 0, 1, 1, -.8, false);
        require(SurfaceRiverHydraulics.speedV5(riffle) > SurfaceRiverHydraulics.speedV5(pool),
                "shallow riffle did not speed up relative to a pool at the same grade");
        var diagonal = new RiverGeometry.Segment(1, 2, 16, 16, 240, 240, 80, 80, 4.35, 4.35);
        var steep = new RiverGeometry.Segment(1, 2, 16, 16, 16, 240, 95, 80, 6.75, 6.75);
        var modern = naturalPlan(diagonal, 3, true);
        var legacy = naturalPlan(diagonal, 3, false);
        var modernSteep = naturalPlan(steep, 3, true);
        int before = 0, after = 0, added = 0, stayed = 0, rocks = 0, wetEdge = 0;
        for (int z = 24; z < 232; z++) {
            before += isolatedDepth(legacy, z);
            after += isolatedDepth(modern, z);
            for (int x = 8; x <= 24; x++) {
                var sample = modernSteep.sample(x, z, 96 - (z - 16) * 15 / 224);
                if (sample.rockLedge()) {
                    require(depth(sample) >= 2 && x != 16, "rock affected the centre or broke the water surface");
                    rocks++;
                }
                if (x == 23) {
                    if (sample.column().waterY() > sample.column().groundY()) added++;
                    else stayed++;
                }
                if (x == 22 && sample.column().waterY() > sample.column().groundY()) wetEdge++;
            }
        }
        require(before > 100 && after < before / 3, "isolated deep diamonds persist along the diagonal");
        require(added > 0 && stayed > 0 && wetEdge == 208, "shoreline scallops lost or entirely replaced the wet edge");
        require(rocks > 0, "steep, wide channel never made a water-covered rock shoulder");
    }

    private static int isolatedDepth(SurfaceRiverPlan plan, int z) {
        int center = depth(plan.sample(z, z, 82));
        if (center < 3) return 0;
        for (int d : new int[]{-1, 1}) {
            if (depth(plan.sample(z+d, z, 82)) >= center || depth(plan.sample(z, z+d, 82)) >= center) return 0;
        }
        return 1;
    }

    private static void testGentleShore() {
        var segment = new RiverGeometry.Segment(1, 2, 16, 16, 16, 240, 80, 80, 4.25, 4.25);
        var old = naturalPlan(segment, 3, true);
        var next = gentlePlan(List.of(segment), Map.of(segment, new SurfaceRiverPlan.ReachHydraulics(4.25, 4.25)));
        int level = 0, shorter = 0, sand = 0, gravel = 0, fartherRelief = 0;
        for (int z = 20; z < 235; z++) {
            var center = next.column(16, z, 86);
            require(center.equals(old.column(16, z, 86)), "gentle shore changed a flat river's core");
            var edge = next.sample(11, z, 86);
            if (edge.column().waterY() == 80) continue;
            require(edge.column().active() && edge.column().groundY() >= 80, "cut exposed the edge to leakage");
            if (edge.column().groundY() == 80) level++;
            require(edge.bankDetail(87) == 0, "positive live terrain detail raised the soft lip");
            var oldThird = old.sample(9, z, 86);
            var third = next.sample(9, z, 86);
            shorter += third.column().groundY() < oldThird.column().groundY() ? 1 : 0;
            var material = SurfaceRiverShore.material(3, 11, z, edge, 86 - edge.column().groundY());
            sand += material == SAND ? 1 : 0;
            gravel += material == GRAVEL ? 1 : 0;
            fartherRelief += next.sample(5, z, 86).bankDetail(87);
        }
        require(level > 100 && shorter > 100, "waterline or outer slope was not softened");
        require(sand > 0 && gravel > 0 && fartherRelief > 0, "shore lost material patches or distant relief");
        var steep = SurfaceRiverShore.bank(3, 11, 16, 1, .5, 8, -.7, .16, 80, 89);
        require(steep.ground() >= 81 && steep.detailWeight() > .95, "steep outer bank lost its lip");
    }

    private static void testHigherNeighbour() {
        var low = new RiverGeometry.Segment(1, 2, 13, 8, 13, 40, 80, 80, 2.5, 2.5);
        var high = new RiverGeometry.Segment(3, 4, 20, 8, 20, 40, 81, 81, 3.25, 3.25);
        var hydraulics = new SurfaceRiverPlan.ReachHydraulics(2.5, 2.5);
        var plan = gentlePlan(List.of(low, high), Map.of(low, hydraulics,
                high, new SurfaceRiverPlan.ReachHydraulics(3.25, 3.25)));
        var lowOnly = gentlePlan(List.of(low), Map.of(low, hydraulics));
        for (int z = 10; z < 38; z++) {
            var bank = plan.column(16, z, 85);
            var water = plan.column(17, z, 85);
            if (bank.waterY() == Integer.MIN_VALUE && water.waterY() == 81
                    && lowOnly.column(16, z, 85).groundY() == 80) {
                require(bank.groundY() >= 81, "lower bank exposed a higher adjoining reach");
                return;
            }
        }
        throw new AssertionError("fixture did not put high water beside a lower bank");
    }

    private static void testMouthSide() {
        var segment = new RiverGeometry.Segment(1, 2, 16, 16, 16, 240, 62, 62, 4.5, 4.5);
        var old = naturalPlan(segment, 3, true);
        var widening = new SurfaceRiverPlan.ReachHydraulics(4.5, 4.5, 0, SurfaceRiverShore.MAX_MOUTH_EXTRA);
        var next = gentlePlan(List.of(segment), Map.of(segment, widening));
        int opened = 0;
        for (int z = 24; z < 236; z++) {
            require(next.column(16, z, 66).equals(old.column(16, z, 66)), "mouth shifted the surface or centre");
            require(next.column(22, z, 66).waterY() == old.column(22, z, 66).waterY(), "both mouth banks widened");
            if (next.column(10, z, 66).waterY() == 62) opened++;
        }
        require(opened > 10, "outlet remained symmetrical");
    }

    private static SurfaceRiverPlan gentlePlan(List<RiverGeometry.Segment> segments,
                                               Map<RiverGeometry.Segment, SurfaceRiverPlan.ReachHydraulics> hydraulics) {
        return detailedPlan(segments, hydraulics, false);
    }

    private static SurfaceRiverPlan detailedPlan(List<RiverGeometry.Segment> segments,
            Map<RiverGeometry.Segment, SurfaceRiverPlan.ReachHydraulics> hydraulics, boolean shaped) {
        var paths = new java.util.HashMap<RiverGeometry.Segment, List<RiverGeometry.PathPoint>>();
        for (var segment : segments) paths.put(segment, points(segment));
        return SurfaceRiverPlan.region(0, 0, 256, 1, segments, paths, 224, 224, hydraulics, true, true, shaped, 3);
    }

    private static void testShapedBed() {
        int sandyInner = 0, sandyOuter = 0;
        for (int z = 0; z < 100; z++) {
            var inside = SurfaceRiverChannel.bed(3, 10, z, 1, 8, 9, 1.1, .020, .67, .67, .37, 0, 0, 0);
            var outside = SurfaceRiverChannel.bed(3, 10, z, 1, 8, 9, 1.1, .020, .67, -.67, .37, 0, 0, 0);
            require(outside.depth() > inside.depth() + 1.2, "deep channel did not move toward the outer bend");
            require(inside.deposit() > outside.deposit(), "point bar failed to favour the inner bend");
            var c = new RiverGeometry.Column(true, 78, 80, 81, 8, 75);
            var bar = new SurfaceRiverPlan.Sample(c, 0, 1, .020, .67, .37, 1, 1.1, 0, false, null, inside.deposit());
            var bare = new SurfaceRiverPlan.Sample(c, 0, 1, .020, -.67, .37, 1, 1.1, 0, false, null, outside.deposit());
            if (SurfaceRiverChannel.material(3, 10, z, bar, 2, .25) == SAND) sandyInner++;
            if (SurfaceRiverChannel.material(3, 10, z, bare, 2, .25) == SAND) sandyOuter++;
        }
        require(sandyInner > sandyOuter + 15, "inner shelf had no wider sand deposit");
    }

    private static void testRapidAndPool() {
        var rapid = new RiverGeometry.Segment(1, 2, 32, 8, 32, 96, 99, 77, 6.2, 6.2);
        var downstream = new RiverGeometry.Segment(2, 3, 32, 96, 32, 160, 77, 77, 6.2, 6.2);
        var h = new SurfaceRiverPlan.ReachHydraulics(6.8, 6.8);
        var hydraulics = Map.of(rapid, h, downstream, h);
        var v6 = detailedPlan(List.of(rapid, downstream), hydraulics, false);
        var v7 = detailedPlan(List.of(rapid, downstream), hydraulics, true);
        int narrowed = 0, widened = 0, rocks = 0;
        int previous = 100;
        for (int z = 10; z <= 145; z++) {
            int original = z < 96 ? 99 - (z - 8) / 4 : 78;
            var center = v7.sample(32, z, original);
            require(depth(center) >= 2 && center.column().waterY() == v6.column(32, z, original).waterY(),
                    "new roughness changed the river surface or pinched the centre");
            require(previous >= center.column().waterY() && previous - center.column().waterY() <= 1,
                    "water level lost the original gradient");
            previous = center.column().waterY();
            for (int x = 23; x <= 41; x++) {
                var before = v6.sample(x, z, original);
                var after = v7.sample(x, z, original);
                if (z < 96 && depth(before) > 0 && depth(after) <= 0) narrowed++;
                if (z > 96 && depth(before) <= 0 && depth(after) > 0) widened++;
                if (after.rockLedge()) {
                    require(x != 32, "rock stood in the main flow");
                    rocks++;
                }
            }
        }
        require(narrowed > 0 && widened > 0 && rocks > 0, "rapid and downstream pool had equal footprints");
        require(depth(v7.sample(32, 101, 78)) > depth(v7.sample(32, 117, 78)),
                "grade change left no deeper downstream pool");
    }

    private static void testConfluenceDeposits() {
        var a = new RiverGeometry.Segment(1, 3, 10, 20, 32, 64, 80, 80, 5, 6);
        var b = new RiverGeometry.Segment(2, 3, 53, 20, 32, 64, 80, 80, 5, 6);
        var out = new RiverGeometry.Segment(3, 4, 32, 64, 36, 100, 80, 79, 7, 7);
        var h = new SurfaceRiverPlan.ReachHydraulics(6.8, 6.8);
        var plan = detailedPlan(List.of(a, b, out), Map.of(a, h, b, h, out, h), true);
        int deposited = 0;
        for (int z = 45; z <= 67; z++) for (int x = 24; x <= 40; x++) {
            var sample = plan.sample(x, z, 82);
            if (sample.deposition() < .4) continue;
            if (depth(sample) <= 2) deposited++;
        }
        require(deposited > 15, "junction formed no shallow deposit between the active branches");
        require(depth(plan.sample(32, 64, 82)) >= 2, "confluence deposit blocked the shared channel");
    }

    private static void testV7RetainsHigherNeighbour() {
        var low = new RiverGeometry.Segment(1, 2, 13, 8, 13, 40, 80, 80, 2.5, 2.5);
        var high = new RiverGeometry.Segment(3, 4, 20, 8, 20, 40, 82, 82, 3.25, 3.25);
        var h = Map.of(low, new SurfaceRiverPlan.ReachHydraulics(2.5, 2.5),
                high, new SurfaceRiverPlan.ReachHydraulics(3.25, 3.25));
        var plan = detailedPlan(List.of(low, high), h, true);
        for (int z = 10; z < 39; z++) {
            var bank = plan.sample(16, z, 80);
            if (bank.shoreWater() != 80 || plan.column(17, z, 80).waterY() != 82) continue;
            require(bank.column().active() && bank.column().groundY() == 82,
                    "a newly adjoining higher reach leaked over the former bank");
            return;
        }
        throw new AssertionError("fixture did not exercise a higher water surface beside the bank");
    }

    private static void testInlandBanks() {
        // Identical toe width and flat native ground. The inner bench should
        // still be below the outer bank six blocks back from the water.
        var inner = SurfaceRiverChannel.inlandBank(0, 0, 0, 1, 6, 8, 0, 1, .6, 0, 0, 80, 83);
        var outer = SurfaceRiverChannel.inlandBank(0, 0, 0, 1, 6, 8, 0, 1, -.6, 0, 0, 80, 83);
        require(inner.ground() == 81 && outer.ground() == 82, "parallel upper bank contours");
        require(SurfaceRiverChannel.inlandBank(0, 0, 0, 1, 16, 8, 0, 1, .6, 0, 0, 80, 83).ground() == 83,
                "low shelf failed to rejoin native ground");
        int raised = 0;
        for (int z = 0; z < 96; z++) {
            var low = SurfaceRiverChannel.inlandBank(0, 0, z, 1, 4, 10, 0, 1, 0, -1, 0, 80, 83);
            require(low.ground() == 80 || low.ground() == 81, "deposit exceeded low shelf");
            if (low.ground() == 81) raised++;
        }
        require(raised > 0 && raised < 96, "shoals failed to break the low contour");
        for (long seed : new long[]{0, -7919, 43}) for (int scale : new int[]{1, 6}) {
            double width = 2 + 3 * Math.sqrt(scale);
            var s = new RiverGeometry.Segment(1, 2, 48, 0, 48, 192, 80, 80, width, width);
            var h = Map.of(s, new SurfaceRiverPlan.ReachHydraulics(width, width));
            var old = SurfaceRiverPlan.region(0, 0, 192, scale, List.of(s), Map.of(s, points(s)),
                    192, 192, h, true, true, true, true, seed);
            var plan = SurfaceRiverPlan.region(0, 0, 192, scale, List.of(s), Map.of(s, points(s)),
                    192, 192, h, true, true, true, true, true, seed);
            int narrower = 0, wider = 0, asymmetric = 0, sand = 0, gravel = 0, original = 0;
            for (int z = 0; z < 192; z++) {
                require(plan.column(48, z, 84).equals(old.column(48, z, 84)), "changed flat channel axis");
                int left = 0;
                for (int side : new int[]{-1, 1}) {
                    int toe = 0;
                    for (int d = 1; d <= width + 4 * Math.sqrt(scale); d++) {
                        int x = 48 + side * d;
                        var sample = plan.sample(x, z, 84);
                        boolean wasWet = old.column(x, z, 84).waterY() == 80;
                        if (depth(sample) > 0) {
                            require(toe == 0 && sample.downstreamZ() > 0, "disconnected or reversed shallows");
                            if (!wasWet) wider++;
                        } else if (toe == 0) {
                            toe = d;
                            int y = sample.column().groundY();
                            require(y >= 80 && y + sample.bankDetail(86) <= 81, "lost low waterline");
                            var cover = SurfaceRiverChannel.bankMaterial(seed, x, z, sample, 84 - y);
                            if (cover == SAND) sand++;
                            if (cover == GRAVEL) gravel++;
                            if (cover == ORIGINAL) original++;
                            if (wasWet) narrower++;
                        }
                    }
                    if (side == -1) left = toe;
                    else if (left != toe) asymmetric++;
                }
            }
            require(narrower > 0 && wider > 0 && asymmetric > 32, "uniform or mirrored river margins");
            require(sand > 0 && gravel > 0 && original > 0, "continuous single-material waterline");
        }
    }

    private static void testOffsetRapids() {
        var edge = new SurfaceRiverShore.Bank(.55, 85, 1, 86);
        var back = new SurfaceRiverShore.Bank(3, 85, 1, 86);
        require(SurfaceRiverChannel.rapidBank(edge, 1, 1, 8, 91, 85).ground() == 86
                        && SurfaceRiverChannel.rapidBank(back, 1, 1, 8, 91, 85).ground() >= 87,
                "exposed spur should rise behind its low toe");
        require(SurfaceRiverChannel.spurWidth(6, .10, 1, 0, 0, 85.35)
                        < SurfaceRiverChannel.spurWidth(6, .10, 1, 0, 0, 85.85),
                "rapid had no local narrowing below its drop");
        for (int scale : new int[]{1, 6}) for (int drop : new int[]{0, 6, 24}) {
            double width = 2 + 4 * Math.sqrt(scale);
            var s = new RiverGeometry.Segment(1, 2, 32, 8, 32, 104, 108, 108 - drop, width, width);
            var h = Map.of(s, new SurfaceRiverPlan.ReachHydraulics(width, width));
            var v7 = SurfaceRiverPlan.region(0, 0, 128, scale, List.of(s), Map.of(s, points(s)),
                    96, 96, h, true, true, true, 3);
            var v8 = SurfaceRiverPlan.region(0, 0, 128, scale, List.of(s), Map.of(s, points(s)),
                    96, 96, h, true, true, true, true, 3);
            int shifts = 0, losses = 0, gains = 0, broken = 0, exposed = 0;
            for (int z = 8; z < 104; z++) {
                int original = (int) Math.round(112 - (z - 8) * drop / 96.);
                var axis = v8.sample(32, z, original);
                require(depth(axis) >= 2 && axis.column().waterY() == v7.column(32, z, original).waterY(),
                        "offset drop moved or cut the wet centre");
                boolean staggered = false;
                for (int x = 13; x <= 51; x++) {
                    var before = v7.sample(x, z, original);
                    var after = v8.sample(x, z, original);
                    if (before.rockLedge() && before.shore() == null)
                        require(depth(before) > 0, "V7 raised a submerged ledge");
                    if (after.exposedRock()) {
                        exposed++;
                        require(drop == 24 && Math.abs(x - 32) >= 2 && Math.abs(after.normalizedOffset()) >= .50
                                        && after.deposition() < .30, "rock entered the central lane or a deposit");
                        int crest = after.column().groundY();
                        // At the fill limit the same shoulder must remain submerged.
                        // The crest can be flush with the water or one block above it.
                        var submerged = v8.sample(x, z, crest - 4 * scale);
                        if (submerged.exposedRock()) submerged = v8.sample(x, z, crest - 1 - 4 * scale);
                        int rise = crest - submerged.column().waterY();
                        require(submerged.rockLedge() && depth(submerged) == 1 && rise >= 0 && rise <= 1,
                                "raised a deep ledge, exceeded the fill limit or created a high rock wall");
                        require(after.bankDetail(original + 2) == 0
                                        && SurfaceRiverChannel.bankMaterial(3, x, z, after, 0) == ROCK,
                                "live terrain raised or covered the rock");
                    }
                    if (drop == 0) require(before.equals(after), "rapid rule changed flat water or its banks");
                    if (depth(before) > 0 && depth(after) == 0) losses++;
                    if (depth(before) == 0 && depth(after) > 0) gains++;
                    if (depth(after) == 0) continue;
                    var current = after.column();
                    if (current.waterY() != axis.column().waterY()) {
                        shifts++;
                        staggered = true;
                    }
                    require(after.downstreamZ() > 0, "rock reversed the current");
                    var next = v8.column(x, z + 1, original);
                    if (next.waterY() > next.groundY())
                        require(current.waterY() - next.waterY() >= 0 && current.waterY() - next.waterY() <= 1,
                                "offset lip ran uphill or skipped a water level");
                    for (int side : new int[]{-1, 1}) {
                        var adjacent = v8.column(x + side, z, original);
                        require(adjacent.waterY() > adjacent.groundY() || adjacent.groundY() >= current.waterY(),
                                "offset water overtopped its bank");
                    }
                }
                if (staggered) broken++;
            }
            if (drop > 0) require(shifts > drop && broken >= drop && losses > 0 && gains > 0,
                    "straight rapid lacks staggered drops, rock spurs or recesses");
            if (drop == 24) require(exposed > 0, "no rock reached the rapid surface");
        }
    }

    private static SurfaceRiverPlan naturalPlan(RiverGeometry.Segment segment, long seed, boolean naturalBed) {
        return SurfaceRiverPlan.region(0, 0, 256, 1, List.of(segment), Map.of(segment, points(segment)),
                224, 224, Map.of(segment, new SurfaceRiverPlan.ReachHydraulics(segment.width1(), segment.width2())),
                naturalBed, seed);
    }

    private static SurfaceRiverPlan reach(int x, int size, int scale, RiverGeometry.Segment segment, double open) {
        return SurfaceRiverPlan.region(x, 0, size, scale, List.of(segment), Map.of(segment, points(segment)),
                24, 24, Map.of(segment, new SurfaceRiverPlan.ReachHydraulics(open, open)));
    }

    private static List<RiverGeometry.PathPoint> points(RiverGeometry.Segment segment) {
        return List.of(new RiverGeometry.PathPoint(segment.x1(), segment.z1(), segment.water1(), segment.width1()),
                new RiverGeometry.PathPoint(segment.x2(), segment.z2(), segment.water2(), segment.width2()));
    }

    private static int depth(SurfaceRiverPlan.Sample sample) {
        var column = sample.column();
        return column.active() && column.waterY() > column.groundY() ? column.waterY() - column.groundY() : 0;
    }

    private static double speedV4(SurfaceRiverPlan.Sample sample) {
        return SurfaceRiverHydraulics.speedV4(sample.slope(), depth(sample), sample.column().halfWidth(),
                sample.scale(), sample.normalizedOffset(), sample.bend(), sample.confinement());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
