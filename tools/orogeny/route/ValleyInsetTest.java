import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

public final class ValleyInsetTest {
    private static final int WIDTH = 32, HEIGHT = 15, FIRST_WET = 6, CHANNEL = 3;

    private record Reach(OrogenyWaterTile tile, short[][] ground, boolean[][] selected) {
        int adjust() { return ValleyInset.adjust(tile, ground, selected); }
    }

    private static Reach reach(boolean downhill) {
        var t = new OrogenyWaterTile(-16, -8, WIDTH, HEIGHT);
        short[][] ground = new short[HEIGHT][WIDTH];
        for (short[] row : ground) Arrays.fill(row, downhill ? (short) 83 : (short) 80);
        for (int x = 0; x < WIDTH; x++) {
            int top = downhill ? x < 5 ? 83 : x < 20 ? 82 : 81 : 80;
            for (int z = FIRST_WET; z < FIRST_WET + CHANNEL; z++) {
                t.waterY[z][x] = (short) top;
                t.surfaceY[z][x] = (short) (top - 3);
                t.downstreamX[z][x] = 1;
                t.channelWidth[z][x] = CHANNEL;
            }
        }
        return new Reach(t, ground, new boolean[HEIGHT][WIDTH]);
    }

    private static void enoughDropForAnInset() {
        var r = reach(true);
        r.ground()[FIRST_WET - 1][14] = 81;
        r.selected()[FIRST_WET][14] = true;
        short[][] original = Arrays.stream(r.ground()).map(short[]::clone).toArray(short[][]::new);
        check(r.adjust() == 36, "only twelve three-block sections lower to contain the notch");
        var t = r.tile();
        for (int x = 0; x < WIDTH; x++) {
            int expected = x < 5 ? 83 : x < 8 ? 82 : 81;
            for (int z = 0; z < HEIGHT; z++) {
                if (z < FIRST_WET || z >= FIRST_WET + CHANNEL) {
                    check(t.surfaceY[z][x] == NONE, "dry banks entirely original");
                    continue;
                }
                check(t.waterY[z][x] == expected && t.surfaceY[z][x] == expected - 3,
                        "six-step approach lowers the water and bed together");
            }
        }
        check(Arrays.deepEquals(r.ground(), original), "native terrain input is unchanged");
    }

    private static void sameWaterNearbyRoute() {
        var r = reach(false);
        r.ground()[FIRST_WET - 1][14] = 79;
        r.selected()[FIRST_WET][14] = true;
        check(r.adjust() == 0, "short diversion can leave water heights unchanged");
        check(r.tile().waterY[FIRST_WET][14] == NONE && r.tile().waterY[FIRST_WET + CHANNEL][14] == 80,
                "short diversion avoids the natural hollow");
        for (int x = 0; x < WIDTH; x++) for (int z = 0; z < HEIGHT; z++) {
            int top = r.tile().waterY[z][x];
            if (top == NONE) check(r.tile().surfaceY[z][x] == NONE, "old channel and dry banks are untouched");
            else check(top == 80 && r.tile().surfaceY[z][x] == 77, "diversion retains depth and level");
        }
        check(r.tile().waterY[FIRST_WET][0] == 80 && r.tile().waterY[FIRST_WET][WIDTH - 1] == 80, "both ends fixed");
    }

    private static void flatAndInfeasible() {
        var flat = reach(false);
        short[][] original = Arrays.stream(flat.tile().waterY).map(short[]::clone).toArray(short[][]::new);
        check(flat.adjust() == 0 && Arrays.deepEquals(flat.tile().waterY, original), "flat control remains identical");

        var blocked = reach(false);
        for (int z = 0; z < HEIGHT; z++) blocked.ground()[z][14] = 78;
        blocked.selected()[FIRST_WET][14] = true;
        check(blocked.adjust() == -1 && Arrays.deepEquals(blocked.tile().waterY, original),
                "an unavoidable low section is reported; no unsafe path is substituted");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        enoughDropForAnInset();
        sameWaterNearbyRoute();
        flatAndInfeasible();
        System.out.println("Natural-bank inset checks passed");
    }
}
