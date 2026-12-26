package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;

import java.util.function.IntBinaryOperator;

public final class SurfaceRiverStructureRulesTest {
    private static final RiverGeometry.Column CHANNEL = new RiverGeometry.Column(true, 72, 77, 83, 4, 68);
    private static final RiverGeometry.Column BANK = new RiverGeometry.Column(true, 79, Integer.MIN_VALUE, 81, 4, 76);
    private static final RiverGeometry.Column DRY = new RiverGeometry.Column(false, 82, Integer.MIN_VALUE, 82, 0, 82);

    private record View(StructureRiverView.Bank bank, IntBinaryOperator dryHeight) implements StructureRiverView {
        @Override public boolean touchesChunk(int cx, int cz) { return false; }
        @Override public RiverGeometry.Column column(int x, int z) { return DRY; }
        @Override public Bank bank(int x, int z) { return bank; }
        @Override public int ground(int x, int z) { return dryHeight.applyAsInt(x, z); }
    }

    public static void main(String[] args) {
        check(!SurfaceRiverStructureRules.intersects(DRY, 0, 100, true), "dry terrain keeps native placement");
        check(SurfaceRiverStructureRules.intersects(CHANNEL, 76, 84, false), "water or its cut overlaps the piece");
        check(SurfaceRiverStructureRules.intersects(CHANNEL, 56, 60, false), "deepest possible liner support is protected");
        check(!SurfaceRiverStructureRules.intersects(CHANNEL, 37, 55, false), "fixed underground room clears the liner");
        check(!SurfaceRiverStructureRules.intersects(CHANNEL, 84, 91, false), "rigid bridge clears the cut");
        check(SurfaceRiverStructureRules.intersects(CHANNEL, 84, 91, true), "terrain-projected piece can move down");
        check(SurfaceRiverStructureRules.intersects(BANK, 81, 89, false), "raised bank affects the first floor");
        check(!SurfaceRiverStructureRules.stableBankGrade(CHANNEL, 77, 1), "wet grade endpoint is unsafe");
        check(SurfaceRiverStructureRules.stableBankGrade(BANK, 80, 2), "both possible dry grades support an adjoining path");
        check(!SurfaceRiverStructureRules.stableBankGrade(BANK, 78, 1), "bank detail could leave an unwalkable step");

        var near = new StructureRiverView.Bank(12, 77);
        check(SurfaceRiverStructureRules.landingHeight(79, 63, 4, near) == 80, "dry low landing gains freeboard");
        check(SurfaceRiverStructureRules.landingHeight(77, 63, 4, near) == 77, "deep bank avoids a raised platform");
        check(SurfaceRiverStructureRules.landingHeight(79, 63, 0, near) == 79, "respects configured fill budget");
        check(SurfaceRiverStructureRules.landingHeight(63, 63, 4, near) == 63, "sea-level landing keeps its native Y");
        check(SurfaceRiverStructureRules.landingHeight(79, 63, 4, StructureRiverView.NO_BANK) == 79, "far land keeps its native Y");

        var riverEdge = new StructureRiverView.Bank(48, 77);
        check(SurfaceRiverStructureRules.villageBand(new View(riverEdge, (x,z)->80), -218, -72) == 0, "flat dry terrace preferred");
        check(SurfaceRiverStructureRules.villageBand(new View(riverEdge, (x,z)->80+x), 0, 0) == 1, "ravine or steep bank no preference");
        check(SurfaceRiverStructureRules.villageBand(new View(riverEdge, (x,z)->78), 0, 0) == 1, "low flood zone no preference");
        IntBinaryOperator unexpectedHeight = (x,z)->{ throw new AssertionError("unneeded height sample"); };
        check(SurfaceRiverStructureRules.villageBand(new View(near, unexpectedHeight), 0, 0) == 2, "close bank loses to native dry land");
        check(SurfaceRiverStructureRules.villageBand(new View(StructureRiverView.NO_BANK, unexpectedHeight), 0, 0) == 1, "no distant terrain sample");
        System.out.println("SurfaceRiverStructureRulesTest: PASS");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
