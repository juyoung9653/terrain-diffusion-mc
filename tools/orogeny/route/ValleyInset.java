import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Offline alternative that leaves the dry ground intact and moves only the water and bed. */
public final class ValleyInset {
    private static final int APPROACH = 6;
    private static final int REACH_AROUND_ADJUSTMENT = 8;
    private static final int SIDE_STEP = 3;
    private static final int UNREACHABLE = Integer.MAX_VALUE / 2;
    private static final int[] DZ = {-1, 1, 0, 0};
    private static final int[] DX = {0, 0, -1, 1};

    private record Section(int row, int water, int[] depth, float[] width, float[] offset, byte[] dx, byte[] dz) {}
    private record Reach(int first, int width, Section[] sections) {
        int length() { return sections.length; }
    }

    private ValleyInset() {}

    /** Returns the number of lowered source columns, or -1 when the original reach must be kept. */
    public static int adjust(OrogenyWaterTile tile, short[][] ground, boolean[][] selected) {
        if (ground.length != tile.height || selected.length != tile.height || tile.fitsBanks()) return -1;
        for (int z = 0; z < tile.height; z++) {
            if (ground[z].length != tile.width || selected[z].length != tile.width) return -1;
        }
        Reach reach = read(tile);
        if (reach == null) return -1;
        int[] rows = new int[reach.length()];
        for (int i = 0; i < rows.length; i++) rows[i] = reach.sections()[i].row();
        int[] water = waterProfile(tile, ground, reach, rows);
        if (water == null) {
            rows = findNearbyRows(tile, ground, selected, reach);
            if (rows == null) return -1;
            water = waterProfile(tile, ground, reach, rows);
            if (water == null) return -1;
        }
        return write(tile, reach, rows, water);
    }

    private static Reach read(OrogenyWaterTile tile) {
        int first = tile.width, last = -1;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            if (tile.waterY[z][x] == NONE) continue;
            first = Math.min(first, x);
            last = Math.max(last, x);
        }
        if (last - first < 2) return null;
        Section[] sections = new Section[last - first + 1];
        int width = 0;
        for (int i = 0; i < sections.length; i++) {
            int start = -1, end = -1, x = first + i, water = NONE;
            for (int z = 0; z < tile.height; z++) {
                int source = tile.waterY[z][x];
                if (source == NONE) continue;
                if (protectedAt(tile, z, x) || (end >= 0 && (source != water || z != end + 1))) return null;
                if (start < 0) start = z;
                water = source;
                end = z;
            }
            if (start < 0) return null;
            int size = end - start + 1;
            if (i == 0) width = size;
            else if (size != width || Math.abs(start - sections[i - 1].row()) >= width
                    || Math.abs(start - sections[i - 1].row()) > 1
                    || sections[i - 1].water() - water < 0 || sections[i - 1].water() - water > 1) return null;
            int[] depth = new int[size];
            float[] widths = new float[size], offsets = new float[size];
            byte[] dx = new byte[size], dz = new byte[size];
            for (int n = 0; n < size; n++) {
                int z = start + n;
                int bed = tile.surfaceY[z][x];
                if (bed == NONE || bed >= water) return null;
                depth[n] = water - bed;
                widths[n] = tile.channelWidth[z][x];
                offsets[n] = tile.channelOffset[z][x];
                dx[n] = tile.downstreamX[z][x];
                dz[n] = tile.downstreamZ[z][x];
            }
            sections[i] = new Section(start, water, depth, widths, offsets, dx, dz);
        }
        return new Reach(first, width, sections);
    }

    /** Bound the highest source that can reach a natural bank, then keep the highest feasible profile. */
    private static int[] waterProfile(OrogenyWaterTile tile, short[][] ground, Reach reach, int[] rows) {
        int end = reach.length() - 1;
        int[] water = new int[reach.length()];
        for (int i = 0; i <= end; i++) water[i] = reach.sections()[i].water();
        for (int i = 0; i <= end; i++) {
            int bank = bankHeight(tile, ground, reach, rows, i);
            int upstream = Math.max(0, i - APPROACH);
            water[upstream] = Math.min(water[upstream], bank);
        }
        for (int i = end - 1; i >= 0; i--) water[i] = Math.min(water[i], water[i + 1] + 1);
        for (int i = 1; i <= end; i++) water[i] = Math.min(water[i], water[i - 1]);
        if (water[0] != reach.sections()[0].water() || water[end] != reach.sections()[end].water()) return null;
        for (int i = 0; i <= end; i++) {
            if (water[i] < reach.sections()[i].water() - 1) return null;
            for (int depth : reach.sections()[i].depth()) if (water[i] - depth <= NONE) return null;
        }
        return water;
    }

    private static int bankHeight(OrogenyWaterTile tile, short[][] ground, Reach reach, int[] rows, int i) {
        int bank = Integer.MAX_VALUE;
        int x = reach.first() + i;
        for (int z = rows[i]; z < rows[i] + reach.width(); z++) for (int direction = 0; direction < DX.length; direction++) {
            int col = x + DX[direction], row = z + DZ[direction];
            if (!inside(tile, row, col)) continue;
            int next = col - reach.first();
            if (next >= 0 && next < rows.length && row >= rows[next] && row < rows[next] + reach.width()) continue;
            bank = Math.min(bank, ground[row][col]);
        }
        return bank;
    }

    /** If a drop is insufficient, search only a narrow strip around the banks selected for adjustment. */
    private static int[] findNearbyRows(OrogenyWaterTile tile, short[][] ground, boolean[][] selected, Reach reach) {
        if (reach.width() == 1) return null;
        int end = reach.length() - 1, height = tile.height;
        boolean[] canShift = new boolean[reach.length()];
        for (int i = 1; i < end; i++) {
            int row = reach.sections()[i].row(), col = reach.first() + i;
            for (int z = row; z < row + reach.width(); z++) if (selected[z][col]) {
                Arrays.fill(canShift, Math.max(1, i - REACH_AROUND_ADJUSTMENT),
                        Math.min(end, i + REACH_AROUND_ADJUSTMENT + 1), true);
                break;
            }
        }

        int[] previous = new int[height * 3], current = new int[height * 3];
        byte[][] before = new byte[reach.length()][height * 3];
        Arrays.fill(previous, UNREACHABLE);
        previous[reach.sections()[0].row() * 3 + 1] = 0;
        for (int i = 1; i <= end; i++) {
            Arrays.fill(current, UNREACHABLE);
            int col = reach.first() + i, original = reach.sections()[i].row();
            int lateral = canShift[i] ? SIDE_STEP : 0;
            for (int row = Math.max(1, original - lateral); row <= Math.min(height - reach.width() - 1, original + lateral); row++) {
                int need = minimumArrival(reach, i);
                if (!usableSection(tile, ground, reach.width(), row, col, need)) continue;
                for (int dz = -1; dz <= 1; dz++) {
                    int priorRow = row - dz;
                    if (priorRow < 0 || priorRow + reach.width() > height) continue;
                    if (!dryCornersHold(ground, reach.width(), priorRow, row, col, minimumArrival(reach, i - 1), need)) continue;
                    int key = row * 3 + dz + 1;
                    for (int priorDz = -1; priorDz <= 1; priorDz++) {
                        if (Math.abs(dz - priorDz) > 1) continue;
                        int cost = previous[priorRow * 3 + priorDz + 1];
                        if (cost == UNREACHABLE) continue;
                        cost += 10 * Math.abs(row - original) + 6 * Math.abs(dz - priorDz);
                        if (cost >= current[key]) continue;
                        current[key] = cost;
                        before[i][key] = (byte) priorDz;
                    }
                }
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        int row = reach.sections()[end].row(), direction = 0, score = UNREACHABLE;
        for (int dz = -1; dz <= 1; dz++) {
            int cost = previous[row * 3 + dz + 1];
            if (cost < score) {
                score = cost;
                direction = dz;
            }
        }
        if (score == UNREACHABLE) return null;
        int[] rows = new int[reach.length()];
        for (int i = end; i > 0; i--) {
            rows[i] = row;
            int nextDirection = before[i][row * 3 + direction + 1];
            row -= direction;
            direction = nextDirection;
        }
        rows[0] = reach.sections()[0].row();
        return rows;
    }

    private static int minimumArrival(Reach reach, int i) {
        int upstream = Math.max(0, i - APPROACH);
        int water = reach.sections()[upstream].water();
        return upstream == 0 ? water : Math.max(water - 1, reach.sections()[reach.length() - 1].water());
    }

    private static boolean usableSection(OrogenyWaterTile tile, short[][] ground, int width, int row, int col, int need) {
        if (ground[row - 1][col] < need || ground[row + width][col] < need) return false;
        for (int z = row; z < row + width; z++) if (protectedAt(tile, z, col)) return false;
        return true;
    }

    private static boolean dryCornersHold(short[][] ground, int width, int oldRow, int row, int x, int oldWater, int water) {
        if (row == oldRow) return true;
        if (row > oldRow) return ground[oldRow][x] >= oldWater && ground[row + width - 1][x - 1] >= water;
        return ground[oldRow + width - 1][x] >= oldWater && ground[row][x - 1] >= water;
    }

    private static int write(OrogenyWaterTile tile, Reach reach, int[] rows, int[] water) {
        int lowered = 0;
        for (int i = 0; i < reach.length(); i++) {
            int x = reach.first() + i;
            Section old = reach.sections()[i];
            if (water[i] < old.water()) lowered += reach.width();
            for (int z = 0; z < tile.height; z++) {
                if (protectedAt(tile, z, x)) continue;
                tile.surfaceY[z][x] = NONE;
                tile.waterY[z][x] = NONE;
                tile.downstreamX[z][x] = 0;
                tile.downstreamZ[z][x] = 0;
                tile.channelWidth[z][x] = 0;
                tile.channelOffset[z][x] = 0;
                tile.loweredSources[z][x] = false;
            }
            for (int j = 0; j < reach.width(); j++) {
                int z = rows[i] + j;
                tile.waterY[z][x] = (short) water[i];
                tile.surfaceY[z][x] = (short) (water[i] - old.depth()[j]);
                tile.channelWidth[z][x] = old.width()[j];
                tile.channelOffset[z][x] = old.offset()[j];
                boolean outlet = i == reach.length() - 1;
                tile.downstreamX[z][x] = outlet ? old.dx()[j] : 1;
                tile.downstreamZ[z][x] = outlet ? old.dz()[j] : (byte) (rows[i + 1] - rows[i]);
            }
        }
        return lowered;
    }

    private static boolean inside(OrogenyWaterTile tile, int z, int x) {
        return z >= 0 && z < tile.height && x >= 0 && x < tile.width;
    }

    private static boolean protectedAt(OrogenyWaterTile tile, int z, int x) {
        return tile.isLake[z][x] || tile.nearMouth[z][x] || tile.coastalLink[z][x];
    }
}
