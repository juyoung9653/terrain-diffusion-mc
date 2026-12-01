import com.github.xandergos.terraindiffusionmc.world.river.DrainagePlanner;
import java.util.Arrays;
import java.util.Random;

/** Standalone JDK test: no Minecraft or Gradle classpath required. */
public final class DrainagePlannerTest {
    private static final DrainagePlanner.Settings SETTINGS = new DrainagePlanner.Settings(10, 3, 1, 20);
    public static void main(String[] args) {
        branchedSlopeAccumulatesAtConfluence();
        flatPlateauIsAcyclicAndDeterministic();
        dryCellStillReceivesUpstreamFlow();
        deepDepressionRejectsItsEntireUpstreamRoute();
        boundaryIsExternalNotOceanChannel();
        belowSeaInlandNeedsExplicitOceanMask();
        shallowCoastalLandConnectsToActualOcean();
        inputsAreNotAliasedAndOriginsDoNotAffectTopology();
        everyCatchmentConservesRainfall();
        frozenQueueResults();
        System.out.println("DrainagePlannerTest: OK");
    }

    /** Original queue comparison inputs: signed zeros, integer pits, and a noisy slope. */
    private static void frozenQueueResults() {
        // Generated with the original queue comparison and StrictMath for a reproducible slope.
        long[] expected = {0x5dbf523c64df9787L, 0xe55217b458bb77f5L, 0xf90ba68a56176e6cL};
        int side = 129;
        for (int kind = 0; kind < expected.length; kind++) {
            var random = new Random(9163 + kind);
            double[] heights = new double[side * side];
            double[] runoff = new double[heights.length];
            boolean[] ocean = new boolean[heights.length];
            for (int i = 0; i < heights.length; i++) {
                heights[i] = switch (kind) {
                    case 0 -> random.nextBoolean() ? -0.0 : 0.0;
                    case 1 -> random.nextInt(27) - 18;
                    default -> StrictMath.sin(i % side * .06) * 35 + random.nextDouble() * 4 - i / side * .06;
                };
                ocean[i] = i % side == 0 && heights[i] <= 0;
                runoff[i] = (i % 4) * .25;
            }
            var plan = DrainagePlanner.plan(-5, -8, 4, side, side, heights, runoff,
                    new DrainagePlanner.Settings(0, 64, 1, 3), ocean);
            long hash = 7919;
            for (int i = 0; i < heights.length; i++) {
                hash = hash * 31 + Double.doubleToRawLongBits(plan.drainageLevel(i));
                hash = hash * 31 + plan.downstream(i);
                hash = hash * 31 + plan.terminal(i).ordinal();
                hash = hash * 31 + Double.doubleToRawLongBits(plan.accumulation(i));
                hash = hash * 31 + Double.doubleToRawLongBits(plan.renderedAccumulation(i));
                hash = hash * 31 + (plan.channel(i) ? 1 : 0);
            }
            check(hash == expected[kind], "drainage fingerprint changed for terrain " + kind);
        }
    }

    private static void branchedSlopeAccumulatesAtConfluence() {
        // Two high arms meet at the centre, then descend to an actual ocean outlet.
        double[] g = {30, 30, 30, 30, 30,  30, 28, 26, 28, 30,  30, 26, 22, 30, 30,  30, 30, 30, 18, 30,  30, 30, 30, 30, 5};
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 5, 5, g, null, SETTINGS);
        int join = at(2, 2, 5), stem = at(3, 3, 5);
        check(p.terminal(join) == DrainagePlanner.Terminal.OCEAN, "tributaries reach ocean");
        check(p.downstream(join) == stem, "joined flow enters mainstem");
        check(p.accumulation(join) >= 3, "confluence accumulates tributaries");
        check(p.accumulation(stem) >= p.accumulation(join), "mainstem widens downstream");
        check(p.channel(join) && p.channel(stem), "threshold identifies joined mainstem");
    }

    private static void flatPlateauIsAcyclicAndDeterministic() {
        double[] g = new double[25]; Arrays.fill(g, 50);
        DrainagePlanner.Plan a = DrainagePlanner.plan(0, 0, 1, 5, 5, g, null, SETTINGS);
        DrainagePlanner.Plan b = DrainagePlanner.plan(0, 0, 1, 5, 5, g, null, SETTINGS);
        for (int i = 0; i < g.length; i++) {
            check(a.downstream(i) == b.downstream(i), "flat routing is repeatable");
            int cursor = i;
            for (int steps = 0; cursor >= 0 && steps <= g.length; steps++) cursor = a.downstream(cursor);
            check(cursor < 0, "flat routing has no cycle");
        }
    }

    private static void dryCellStillReceivesUpstreamFlow() {
        double[] g = {40,40,40,40,40, 40,30,40,40,40, 40,40,20,40,40, 40,40,40,15,40, 40,40,40,40,5};
        double[] r = new double[25]; Arrays.fill(r, 1); r[at(2,2,5)] = 0;
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 5, 5, g, r, new DrainagePlanner.Settings(10, 1, 1, 20));
        check(p.accumulation(at(2,2,5)) > 0, "zero-local-runoff cell receives upstream accumulation");
    }

    private static void deepDepressionRejectsItsEntireUpstreamRoute() {
        double[] g = {50,50,50,50,50, 50,50,50,50,50, 50,50,20,50,50, 50,50,50,50,50, 50,50,50,50,5};
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 5, 5, g, null, new DrainagePlanner.Settings(10, 1, 1, 2));
        check(!p.channel(at(2,2,5)), "overfilled depression is rejected");
        check(p.renderedAccumulation(at(2,2,5)) == 0, "rejected basin contributes no rendered flow");
    }

    private static void boundaryIsExternalNotOceanChannel() {
        double[] g = {30,30,30, 30,20,30, 30,30,30};
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 3, 3, g, null, new DrainagePlanner.Settings(10, 1, 1, 20));
        check(p.terminal(4) == DrainagePlanner.Terminal.EXTERNAL, "finite boundary is external");
        check(!p.channel(4), "external drainage cannot become an ocean channel");
    }

    private static void belowSeaInlandNeedsExplicitOceanMask() {
        double[] g = {30,30,30, 30,0,30, 30,30,30};
        boolean[] notOcean = new boolean[9];
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 3, 3, g, null,
                new DrainagePlanner.Settings(10, 1, 1, 0), notOcean);
        check(p.terminal(4) == DrainagePlanner.Terminal.EXTERNAL,
                "below-sea inland cell without ocean mask is not an ocean root");
        check(!p.channel(4), "below-sea inland cell is not rendered as an ocean channel");
    }

    private static void shallowCoastalLandConnectsToActualOcean() {
        // The ocean root is explicit.  The 62-high shore is land despite
        // matching sea level, so it must remain a channel-capable connector.
        double[] g = {90,90,90,90,90, 90,63,62,60,90, 90,90,90,90,90};
        boolean[] ocean = new boolean[15]; ocean[at(3,1,5)] = true;
        DrainagePlanner.Plan p = DrainagePlanner.plan(0, 0, 1, 5, 3, g, null,
                new DrainagePlanner.Settings(62, 1, 1, 1), ocean);
        int upstream = at(1,1,5), shore = at(2,1,5), root = at(3,1,5);
        check(p.terminal(upstream) == DrainagePlanner.Terminal.OCEAN
                && p.terminal(shore) == DrainagePlanner.Terminal.OCEAN
                && p.terminal(root) == DrainagePlanner.Terminal.OCEAN,
                "coastal chain reaches only the actual ocean root");
        check(p.downstream(upstream) == shore && p.downstream(shore) == root,
                "coastal chain does not route to preview boundary");
        check(p.channel(upstream) && p.channel(shore) && !p.channel(root),
                "shallow land connector renders while actual ocean root does not");
    }

    private static void inputsAreNotAliasedAndOriginsDoNotAffectTopology() {
        double[] g = {30,30,30, 30,20,30, 30,11,5}; double[] r = {1,1,1, 1,2,1, 1,1,1};
        DrainagePlanner.Plan a = DrainagePlanner.plan(-99, -17, 2, 3, 3, g, r, SETTINGS);
        DrainagePlanner.Plan b = DrainagePlanner.plan(99, 17, 2, 3, 3, g, r, SETTINGS);
        g[4] = -999; r[4] = 999;
        check(a.ground(4) == 20 && a.accumulation(4) != 999 * 4, "plan does not alias inputs");
        for (int i = 0; i < 9; i++) check(a.downstream(i) == b.downstream(i), "negative origin preserves topology");
    }

    private static void everyCatchmentConservesRainfall() {
        checkCatchments(2, 1, 3, new double[]{4, 30}, new boolean[]{true, false});
        double[] plateau = new double[25];
        Arrays.fill(plateau, 32);
        checkCatchments(5, 5, 2, plateau, new boolean[25]);

        // The left and right slopes have separate ocean outlets. The centre pit
        // exercises physical accumulation even where the renderer's fill limit applies.
        int width = 9, height = 7;
        double[] ground = new double[width * height];
        boolean[] ocean = new boolean[ground.length];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                ground[at(x, z, width)] = 10 + 3 * Math.min(x, width - 1 - x) + Math.abs(z - 3);
            }
        }
        ground[at(4, 3, width)] = -12;
        ocean[at(0, 3, width)] = ocean[at(width - 1, 3, width)] = true;
        checkCatchments(width, height, 4, ground, ocean);
    }

    private static void checkCatchments(int width, int height, int spacing, double[] ground, boolean[] ocean) {
        double[] rain = new double[ground.length];
        for (int i = 0; i < rain.length; i++) rain[i] = (i % 7) * 0.25;
        DrainagePlanner.Plan plan = DrainagePlanner.plan(-13, 9, spacing, width, height, ground, rain, SETTINGS, ocean);
        double[] observed = new double[rain.length];
        double input = 0, discharge = 0;
        int oceanRoots = 0, externalRoots = 0;
        // Trace each parcel independently, so the oracle does not reuse the planner's accumulation order.
        for (int start = 0; start < rain.length; start++) {
            double parcel = rain[start] * spacing * spacing;
            input += parcel;
            int cell = start;
            for (int steps = 0; ; steps++) {
                check(steps < rain.length, "cycle in production catchment");
                observed[cell] += parcel;
                int next = plan.downstream(cell);
                if (next == -1) {
                    boolean marineOutlet = ocean[cell] && ground[cell] <= SETTINGS.seaLevel();
                    int x = cell % width, z = cell / width;
                    check(marineOutlet || x == 0 || x == width-1 || z == 0 || z == height-1,
                            "inland route ends without an outlet");
                    check(plan.terminal(start) == (marineOutlet ? DrainagePlanner.Terminal.OCEAN : DrainagePlanner.Terminal.EXTERNAL),
                            "route reports the wrong outlet");
                    break;
                }
                check(next >= 0 && next < rain.length && next != cell
                                && Math.abs(cell % width - next % width) <= 1
                                && Math.abs(cell / width - next / width) <= 1,
                        "route leaves its eight neighbours");
                cell = next;
            }
        }
        for (int i = 0; i < rain.length; i++) {
            check(plan.accumulation(i) == observed[i], "catchment disagrees with routed rainfall at " + i);
            if (plan.downstream(i) == -1) {
                discharge += plan.accumulation(i);
                if (plan.terminal(i) == DrainagePlanner.Terminal.OCEAN) oceanRoots++;
                else externalRoots++;
            }
        }
        check(discharge == input, "total rainfall and outlet discharge differ");
        check(oceanRoots == plan.diagnostics().oceanRoots() && externalRoots == plan.diagnostics().externalRoots(),
                "outlet counts differ from production diagnostics");
    }

    private static int at(int x, int z, int width) { return x + z * width; }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
