package com.github.xandergos.terraindiffusionmc.world.structure;

import java.nio.file.Files;
import java.nio.file.Path;

public final class SettlementRiverPlanTest {
    public static void main(String[] args) throws Exception {
        Path file = Files.createTempDirectory(Path.of(args[0]), "native-river-").resolve(SettlementRiverPlan.FILE);
        if (SettlementRiverPlan.load(file, 71, 2) != SettlementRiverPlan.EMPTY) throw new AssertionError();
        Files.writeString(file, "TD_SETTLEMENT_RIVERS_V1,71,2,-1024,-1024,1024,1024\n"
                + "x1,z1,y1,w1,x2,z2,y2,w2\n-280,-512,73,12,-280,512,70,12\n");
        var plan = SettlementRiverPlan.load(file, 71, 2);
        if (plan.band(-280, 0) != 2 || plan.band(-304, -3) != 2 || plan.band(-352, 0) != 0
                || plan.band(-640, 0) != 1 || plan.band(-200, -16) != 0 || plan.band(-140, 0) != 0
                || plan.band(-139, 0) != 1 || !plan.covers(896, -896) || plan.covers(897, -896))
            throw new AssertionError("taper, dry-bank, search or coverage boundary");
        try {
            SettlementRiverPlan.load(file, 71, 1);
            throw new AssertionError("accepted wrong world scale");
        } catch (IllegalStateException expected) {}
        System.out.println("SettlementRiverPlanTest: PASS");
    }
}
