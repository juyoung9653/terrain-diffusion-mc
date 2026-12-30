import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

public final class ValleyRouteTest {
    private static final int SIZE_X = 96, SIZE_Z = 64, ORIGINAL_CENTER = 31;

    private record Site(OrogenyWaterTile tile, short[][] ground) {}

    private static Site site(int width, boolean winding) {
        var tile = new OrogenyWaterTile(-48, -32, SIZE_X, SIZE_Z);
        short[][] ground = new short[SIZE_Z][SIZE_X];
        for (int x = 0; x < SIZE_X; x++) {
            int water = 88 - x * 6 / (SIZE_X - 1);
            int valley = ORIGINAL_CENTER + (winding ? (int) Math.round(11 * Math.sin(x * 2 * Math.PI / (SIZE_X - 1))) : 0);
            for (int z = 0; z < SIZE_Z; z++) {
                int relief = winding ? Math.min(12, Math.max(0, Math.abs(z - valley) - width / 2)) : 0;
                ground[z][x] = (short) (water - 1 + relief);
            }
            for (int i = 0; i < width; i++) {
                int z = ORIGINAL_CENTER - width / 2 + i;
                tile.waterY[z][x] = (short) water;
                tile.surfaceY[z][x] = (short) (water - depth(i, width));
                tile.downstreamX[z][x] = 1;
                tile.channelWidth[z][x] = width;
                tile.channelOffset[z][x] = width == 1 ? 0 : Math.abs(i - width / 2) / (float) (width / 2);
            }
            tile.surfaceY[ORIGINAL_CENTER - width / 2 - 1][x] = (short) (water - 2);
        }
        return new Site(tile, ground);
    }

    private static int depth(int offset, int width) {
        return offset == 0 || offset == width - 1 ? 2 : 3;
    }

    private static int cuts(Site site) {
        int count = 0;
        for (int z = 0; z < SIZE_Z; z++) for (int x = 0; x < SIZE_X; x++) {
            if (site.tile().waterY[z][x] != NONE) count += Math.max(0, site.ground()[z][x] - site.tile().surfaceY[z][x]);
        }
        return count;
    }

    private static int aboveGround(Site site) {
        int count = 0;
        for (int z = 0; z < SIZE_Z; z++) for (int x = 0; x < SIZE_X; x++) {
            if (site.tile().waterY[z][x] > site.ground()[z][x]) count++;
        }
        return count;
    }

    private static void verify(Site site, int width, boolean moving) {
        int priorRow = -1, priorDirection = 0, priorWater = 88;
        boolean moved = false;
        for (int x = 0; x < SIZE_X; x++) {
            int row = -1, water = NONE, count = 0;
            for (int z = 0; z < SIZE_Z; z++) {
                int top = site.tile().waterY[z][x];
                if (top == NONE) continue;
                if (row < 0) {
                    row = z;
                    water = top;
                }
                check(top == water && z == row + count, "continuous cross-section");
                check(top - site.tile().surfaceY[z][x] == depth(count, width), "original channel depth");
                check(site.tile().channelWidth[z][x] == width, "original flow width");
                count++;
            }
            check(count == width && priorWater - water >= 0 && priorWater - water <= 1, "width and descending water");
            moved |= row != ORIGINAL_CENTER - width / 2;
            if (x == 0 || x == SIZE_X - 1) {
                check(row == ORIGINAL_CENTER - width / 2 && water == (x == 0 ? 88 : 82), "fixed endpoint");
            }
            if (x > 0) {
                int direction = row - priorRow;
                check(Math.abs(direction) <= 1 && Math.abs(direction - priorDirection) <= 1, "no abrupt reverse curves");
                check(site.tile().downstreamX[priorRow][x - 1] == 1
                        && site.tile().downstreamZ[priorRow][x - 1] == direction, "actual flow direction");
                priorDirection = direction;
            }
            priorRow = row;
            priorWater = water;
        }
        check(moved == moving, "flat control remains straight, valley is followed");
    }

    private static void curvedValley() {
        for (int width : new int[]{3, 5, 7}) {
            Site site = site(width, true);
            short[][] raw = Arrays.stream(site.ground()).map(short[]::clone).toArray(short[][]::new);
            int before = cuts(site);
            ValleyRoute.route(site.tile(), site.ground());
            verify(site, width, true);
            check(Arrays.deepEquals(site.ground(), raw), "the original terrain input stays unchanged");
            check(cuts(site) * 2 < before, "less than half the original valley excavation");
            int oldBank = ORIGINAL_CENTER - width / 2 - 1;
            check(site.tile().surfaceY[oldBank][24] == NONE, "old bank is restored to original ground");
            System.out.printf("Width %d valley excavation %d -> %d blocks%n", width, before, cuts(site));
        }
    }

    private static void rejectUnreachableOutlet() {
        Site site = site(5, true);
        for (int z = ORIGINAL_CENTER - 2; z <= ORIGINAL_CENTER + 2; z++) site.tile().waterY[z][SIZE_X - 1] += 8;
        short[][] old = Arrays.stream(site.tile().waterY).map(short[]::clone).toArray(short[][]::new);
        ValleyRoute.route(site.tile(), site.ground());
        check(Arrays.deepEquals(site.tile().waterY, old), "uphill outlet makes the plan ineligible");
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }

    public static void main(String[] args) {
        curvedValley();
        for (int width : new int[]{1, 2, 5}) {
            Site flat = site(width, false);
            int before = aboveGround(flat);
            ValleyRoute.route(flat.tile(), flat.ground());
            verify(flat, width, false);
            int above = aboveGround(flat);
            check(above * 4 < before, "water level does not use excavation savings to stand above the plain");
            System.out.printf("Width %d plain source columns above ground %d -> %d%n", width, before, above);
        }
        rejectUnreachableOutlet();
        System.out.println("Valley route checks passed");
    }
}
