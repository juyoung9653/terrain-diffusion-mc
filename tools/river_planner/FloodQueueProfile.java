import com.github.xandergos.terraindiffusionmc.world.river.DrainagePlanner;
import java.lang.management.ManagementFactory;
import java.util.Random;

/** Compile this same driver against each planner. Compare every digest before interpreting timing or allocation. */
public final class FloodQueueProfile {
    private static final int SIDE = 129;
    private static long digest;

    private static void run(int kind) {
        var random = new Random(9163 + kind);
        double[] heights = new double[SIDE * SIDE], runoff = heights.clone();
        boolean[] ocean = new boolean[heights.length];
        for (int i=0; i<heights.length; i++) {
            heights[i] = switch (kind) {
                case 0 -> random.nextBoolean() ? -0.0 : 0.0;
                case 1 -> random.nextInt(27)-18;
                default -> Math.sin(i%SIDE * .06)*35 + random.nextDouble()*4 - i/SIDE * .06;
            };
            ocean[i] = i%SIDE==0 && heights[i]<=0;
            runoff[i] = (i%4)*.25;
        }
        var plan = DrainagePlanner.plan(-5,-8,4,SIDE,SIDE,heights,runoff,
                new DrainagePlanner.Settings(0,64,1,3),ocean);
        long hash = 7919;
        for (int i=0; i<heights.length; i++) {
            hash = hash * 31 + Double.doubleToRawLongBits(plan.drainageLevel(i));
            hash = hash * 31 + plan.downstream(i);
            hash = hash * 31 + plan.terminal(i).ordinal();
            hash = hash * 31 + Double.doubleToRawLongBits(plan.accumulation(i));
            hash = hash * 31 + Double.doubleToRawLongBits(plan.renderedAccumulation(i));
            hash = hash * 31 + (plan.channel(i) ? 1 : 0);
        }
        digest ^= hash;
    }

    public static void main(String[] args) {
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        long thread = Thread.currentThread().threadId();
        for (int t=0; t<12; t++) run(t%3);
        for (int kind=0; kind<3; kind++) {
            digest = 0;
            long allocated = bean.getThreadAllocatedBytes(thread), start = System.nanoTime();
            for (int t=0; t<11; t++) run(kind);
            System.out.printf(java.util.Locale.ROOT,"%d %016x %d %.3f%n",kind,digest,
                    (bean.getThreadAllocatedBytes(thread)-allocated)/11, (System.nanoTime()-start)/11e6);
        }
    }
}
