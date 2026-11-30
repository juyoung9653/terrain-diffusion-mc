package com.github.xandergos.terraindiffusionmc.pipeline;

/** Focused safety checks for the pre-density freshwater outline raster. */
public final class FreshwaterPlanOutlineTest {
    private static final int PAD = FreshwaterPlanOutline.HALO;
    private static final short LEVEL = 69;

    public static void main(String[] args) {
        roundsOnlyABroadSheet();
        roundsAShortBlindArmButNotAnIndependentDitch();
        leavesSmallAndRaisedWaterUntouched();
        doesNotCrossADivideOrForeignPlane();
        overlappingNegativeRequestsAgree();
        System.out.println("FreshwaterPlanOutlineTest: PASS");
    }

    private static void roundsAShortBlindArmButNotAnIndependentDitch() {
        Grid backed = grid(80, -42, -23), ditch = grid(80, -42, -23);
        for (Grid g : new Grid[] {backed, ditch}) {
            for (short[] row : g.heights) java.util.Arrays.fill(row, (short) (LEVEL - 63));
            fillWater(g, 32, 50, 42, 43, LEVEL);
        }
        fillWater(backed, 40, 58, 35, 46, LEVEL);
        FreshwaterPlanOutline.apply(backed.heights, backed.water, PAD, backed.x0, backed.z0, 1, 7);
        FreshwaterPlanOutline.apply(ditch.heights, ditch.water, PAD, ditch.x0, ditch.z0, 1, 7);
        require(backed.water[44][33] == LEVEL && backed.water[42][31] == LEVEL,
                "round the terminal corners of a proven shallow arm");
        require(ditch.water[44][33] == 0 && ditch.water[42][31] == 0,
                "a separate narrow ditch does not prove a pond connection");
    }

    private static void roundsOnlyABroadSheet() {
        Grid grid = grid(64, -12, -12);
        fillWater(grid, 12, 30, 12, 47, LEVEL);
        short[][] beforeWater = copy(grid.water), beforeHeights = copy(grid.heights);
        FreshwaterPlanOutline.apply(grid.heights, grid.water, PAD, grid.x0, grid.z0, 1, 91357L);
        int added = added(grid.water, beforeWater);
        require(added > 0, "a broad shallow sheet must receive a rounded cove");
        require(allAttached(grid.water, beforeWater), "every new wet cell must stay connected to the original sheet");
        require(unchangedWaterFloor(grid.heights, beforeHeights, beforeWater), "original wet floors must not move");
        require(interiorOnly(grid.water, beforeWater), "halo must remain immutable");
    }

    private static void leavesSmallAndRaisedWaterUntouched() {
        Grid small = grid(64, 0, 0);
        fillWater(small, 18, 22, 18, 22, LEVEL);
        short[][] before = copy(small.water);
        FreshwaterPlanOutline.apply(small.heights, small.water, PAD, 0, 0, 1, 7);
        require(equal(before, small.water), "a small pool is not a shore outline source");

        Grid tidal = grid(64, 0, 0);
        fillWater(tidal, 12, 30, 12, 47, (short) 63);
        before = copy(tidal.water);
        for (short[] row : tidal.heights) java.util.Arrays.fill(row, (short) 1);
        FreshwaterPlanOutline.apply(tidal.heights, tidal.water, PAD, 0, 0, 1, 7);
        require(equal(before, tidal.water), "tidal water is not a freshwater donor");

        Grid mudflat = grid(64, 0, 0);
        fillWater(mudflat, 12, 30, 12, 47, LEVEL);
        for (short[] row : mudflat.heights) java.util.Arrays.fill(row, (short) (LEVEL - 63));
        before = copy(mudflat.water);
        FreshwaterPlanOutline.apply(mudflat.heights, mudflat.water, PAD, 0, 0, 1, 7);
        require(equal(before, mudflat.water), "already flush dry mudflats must not be flooded");

        Grid raised = grid(64, 0, 0);
        fillWater(raised, 12, 30, 12, 47, LEVEL);
        for (int z = 12; z < 48; z++) raised.heights[z][31] = 12; // boundary 75
        before = copy(raised.water);
        FreshwaterPlanOutline.apply(raised.heights, raised.water, PAD, 0, 0, 1, 11);
        for (int z = PAD; z < raised.n - PAD; z++)
            require(raised.water[z][31] == 0, "a raised bank must remain dry");
        for (int z = PAD; z < raised.n - PAD; z++) for (int x = 31; x < raised.n - PAD; x++)
            require(raised.water[z][x] == before[z][x], "a continuous raised margin cannot be crossed");
    }

    private static void doesNotCrossADivideOrForeignPlane() {
        Grid divide = grid(64, 0, 0);
        fillWater(divide, 12, 30, 12, 47, LEVEL);
        // A compatible sheet beyond a narrow divider must not be merged by a cove.
        fillWater(divide, 34, 46, 12, 47, LEVEL);
        short[][] before = copy(divide.water);
        FreshwaterPlanOutline.apply(divide.heights, divide.water, PAD, 0, 0, 1, 19);
        for (int z = PAD; z < divide.n - PAD; z++)
            require(divide.water[z][31] == 0 && divide.water[z][32] == 0 && divide.water[z][33] == 0,
                    "a low dry divide must not be bridged");
        require(allOriginalLevelsRetained(divide.water, before), "existing divide waters remain original");

        Grid foreign = grid(64, 0, 0);
        fillWater(foreign, 12, 30, 12, 47, LEVEL);
        fillWater(foreign, 35, 47, 12, 47, (short) 71);
        before = copy(foreign.water);
        FreshwaterPlanOutline.apply(foreign.heights, foreign.water, PAD, 0, 0, 1, 23);
        for (int z = PAD; z < foreign.n - PAD; z++)
            for (int x = 31; x < 35; x++)
                require(foreign.water[z][x] == 0, "a different water plane must keep its divide");
        require(allOriginalLevelsRetained(foreign.water, before), "foreign plane must not be overwritten");
    }

    private static void overlappingNegativeRequestsAgree() {
        // Each request has an immutable halo. Their output rectangles overlap
        // across the shoreline at global X=24, including negative world coordinates.
        Grid left = globalGrid(32 + 2*PAD, -PAD, -PAD), right = globalGrid(32 + 2*PAD, 24-PAD, -PAD);
        short[][] leftBefore = copy(left.water), rightBefore = copy(right.water);
        FreshwaterPlanOutline.apply(left.heights, left.water, PAD, left.x0, left.z0, 1, -3139891342591186162L);
        FreshwaterPlanOutline.apply(right.heights, right.water, PAD, right.x0, right.z0, 1, -3139891342591186162L);
        require(added(left.water, leftBefore) > 0 && added(right.water, rightBefore) > 0,
                "overlapping requests must both see the broad source");
        for (int z = 0; z < 32; z++) for (int x = 24; x < 32; x++) {
            int lx = x - left.x0, lz = z - left.z0, rx = x - right.x0, rz = z - right.z0;
            require(left.water[lz][lx] == right.water[rz][rx], "water seam at " + x + ',' + z);
            require(left.heights[lz][lx] == right.heights[rz][rx], "height seam at " + x + ',' + z);
        }
    }

    private static Grid globalGrid(int n, int x0, int z0) {
        Grid g = grid(n, x0, z0);
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            int gx = x0 + x, gz = z0 + z;
            if (gx <= 24 && gz >= -4 && gz <= 36) g.water[z][x] = LEVEL;
        }
        return g;
    }

    private static Grid grid(int n, int x0, int z0) { return new Grid(n, x0, z0); }
    private static void fillWater(Grid g, int x0, int x1, int z0, int z1, short level) {
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) g.water[z][x] = level;
    }
    private static int added(short[][] after, short[][] before) {
        int count = 0;
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after[z].length; x++)
            if (before[z][x] == 0 && after[z][x] != 0) count++;
        return count;
    }
    private static boolean allAttached(short[][] after, short[][] before) {
        boolean[][] seen = new boolean[after.length][after.length];
        int[] queue = new int[after.length * after.length]; int head = 0, tail = 0;
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after.length; x++)
            if (before[z][x] != 0) { seen[z][x] = true; queue[tail++] = z * after.length + x; }
        while (head < tail) {
            int point = queue[head++], x = point % after.length, z = point / after.length;
            for (int k = 0; k < 4; k++) {
                int nx = x + new int[] {1, -1, 0, 0}[k], nz = z + new int[] {0, 0, 1, -1}[k];
                if (nx >= 0 && nz >= 0 && nx < after.length && nz < after.length && !seen[nz][nx] && after[nz][nx] != 0) {
                    seen[nz][nx] = true; queue[tail++] = nz * after.length + nx;
                }
            }
        }
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after.length; x++)
            if (after[z][x] != 0 && !seen[z][x]) return false;
        return true;
    }
    private static boolean unchangedWaterFloor(short[][] after, short[][] beforeHeights, short[][] originalWater) {
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after[z].length; x++)
            if (originalWater[z][x] != 0 && after[z][x] != beforeHeights[z][x]) return false;
        return true;
    }
    private static boolean allOriginalLevelsRetained(short[][] after, short[][] original) {
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after[z].length; x++)
            if (original[z][x] != 0 && after[z][x] != original[z][x]) return false;
        return true;
    }
    private static boolean interiorOnly(short[][] after, short[][] before) {
        for (int z = 0; z < after.length; z++) for (int x = 0; x < after[z].length; x++)
            if ((x < PAD || z < PAD || x >= after.length - PAD || z >= after.length - PAD)
                    && after[z][x] != before[z][x]) return false;
        return true;
    }
    private static short[][] copy(short[][] rows) {
        short[][] copy = new short[rows.length][];
        for (int i = 0; i < rows.length; i++) copy[i] = rows[i].clone();
        return copy;
    }
    private static boolean equal(short[][] a, short[][] b) {
        for (int z = 0; z < a.length; z++) for (int x = 0; x < a[z].length; x++) if (a[z][x] != b[z][x]) return false;
        return true;
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static final class Grid {
        final int n, x0, z0; final short[][] heights, water;
        Grid(int n, int x0, int z0) { this.n = n; this.x0 = x0; this.z0 = z0; heights = new short[n][n]; water = new short[n][n];
            for (short[] row : heights) java.util.Arrays.fill(row, (short) 7); }
    }
}
