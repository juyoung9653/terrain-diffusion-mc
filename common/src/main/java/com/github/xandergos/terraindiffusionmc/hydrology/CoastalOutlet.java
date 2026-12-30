package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntUnaryOperator;

/**
 * Adapt the old SurfaceRiverPlan.openWater / SurfaceRiverMouth opening to the
 * Orogeny raster. Keep the original plan, and open only the missing thread
 * across a flat shelf. Never use a river's own excavated bed as ocean evidence.
 */
public final class CoastalOutlet {
    private static final int SEA = 62;
    private static final int MAX_GAP = 10;
    private static final int SAME_FRONT = 8;
    private static final int OFFSHORE = 14;
    public static final int HALO = MAX_GAP + SAME_FRONT + OFFSHORE;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};

    private CoastalOutlet() {}

    /** All choices read the frozen, padded tile. Commit only after resolving competing outlets. */
    public static int connect(OrogenyWaterTile t, short[][] meters, IntUnaryOperator groundY, int scale) {
        int limit = Math.min(MAX_GAP, (int) Math.ceil(6 * Math.sqrt(scale)));
        ArrayList<Path> candidates = new ArrayList<>();
        for (int z = 1; z < t.height - 1; z++) for (int x = 1; x < t.width - 1; x++) {
            if (!t.nearMouth[z][x] || t.isLake[z][x] || t.waterY[z][x] != SEA) continue;
            int dx = t.downstreamX[z][x], dz = t.downstreamZ[z][x];
            if ((dx | dz) == 0 || t.waterY[z + dz][x + dx] != OrogenyWaterTile.NONE) continue;
            Path path = trace(t, meters, groundY, x, z, dx, dz, limit, true);
            if (dx != 0 && dz != 0) {
                Path other = trace(t, meters, groundY, x, z, dx, dz, limit, false);
                if (other != null && (path == null || other.gap() < path.gap())) path = other;
            }
            if (path != null) candidates.add(path);
        }
        if (candidates.isEmpty()) return 0;

        int[] length = new int[t.width * t.height];
        for (Path path : candidates) length[path.cells[0]] = path.gap();
        candidates.removeIf(path -> !firstOnFront(t, meters, groundY, path.cells[0], length));

        int added = 0;
        for (Path path : candidates) {
            for (int k = 1; k <= path.gap(); k++) {
                int i = path.cells[k], j = path.cells[k + 1];
                int x = i % t.width, z = i / t.width;
                if (t.waterY[z][x] != OrogenyWaterTile.NONE) continue;
                t.surfaceY[z][x] = SEA - 1;
                t.waterY[z][x] = SEA;
                t.nearMouth[z][x] = true;
                t.coastalLink[z][x] = true;
                t.channelWidth[z][x] = 1;
                t.channelOffset[z][x] = 0;
                t.downstreamX[z][x] = (byte) (j % t.width - x);
                t.downstreamZ[z][x] = (byte) (j / t.width - z);
                added++;
            }
        }
        return added;
    }

    private record Path(int[] cells) {
        int gap() { return cells.length - 2; }
    }

    // A diagonal D8 step needs both faces to carry water. Walk a cardinal
    // staircase. Do not detour around a high bank, cut a lake or fill a hollow.
    private static Path trace(OrogenyWaterTile t, short[][] meters, IntUnaryOperator groundY,
                              int x, int z, int dx, int dz, int limit, boolean xFirst) {
        int[] path = new int[limit + 2];
        path[0] = z * t.width + x;
        int startX = x, startZ = z;
        for (int k = 1; k < path.length; k++) {
            if (dz == 0 || dx != 0 && (k % 2 == 1) == xFirst) x += dx;
            else z += dz;
            if (x < 0 || z < 0 || x >= t.width || z >= t.height
                    || t.isLake[z][x] || t.waterY[z][x] != OrogenyWaterTile.NONE) return null;
            path[k] = z * t.width + x;
            if (ocean(t, meters, groundY, x, z)) {
                if (k == 1 || !openWater(t, meters, groundY, x, z, startX, startZ)) return null;
                return new Path(Arrays.copyOf(path, k + 1));
            }
            int top = t.surfaceY[z][x];
            if (groundY.applyAsInt(meters[z][x]) != SEA || top != OrogenyWaterTile.NONE && top != SEA) return null;
        }
        return null;
    }

    private static boolean ocean(OrogenyWaterTile t, short[][] meters, IntUnaryOperator groundY, int x, int z) {
        int top = t.surfaceY[z][x];
        return meters[z][x] < 0 && groundY.applyAsInt(meters[z][x]) < SEA
                && (top == OrogenyWaterTile.NONE || top < SEA)
                && t.waterY[z][x] == OrogenyWaterTile.NONE && !t.isLake[z][x];
    }

    // Require four-connected submerged cells reaching the perimeter of a
    // mouth-centred window, not the arbitrary edge of the current height tile.
    private static boolean openWater(OrogenyWaterTile t, short[][] meters, IntUnaryOperator groundY,
                                     int x, int z, int cx, int cz) {
        int side = 2 * OFFSHORE + 1;
        boolean[] seen = new boolean[side * side];
        int[] queue = new int[seen.length];
        queue[0] = (z - cz + OFFSHORE) * side + x - cx + OFFSHORE;
        seen[queue[0]] = true;
        int end = 1;
        for (int head = 0; head < end; head++) {
            int i = queue[head], u = i % side, v = i / side;
            if (u == 0 || v == 0 || u == side - 1 || v == side - 1) return true;
            for (int d = 0; d < 4; d++) {
                int j = i + DZ[d] * side + DX[d];
                int bx = cx + u - OFFSHORE + DX[d], bz = cz + v - OFFSHORE + DZ[d];
                if (seen[j] || bx < 0 || bz < 0 || bx >= t.width || bz >= t.height) continue;
                if (!ocean(t, meters, groundY, bx, bz)) continue;
                seen[j] = true;
                queue[end++] = j;
            }
        }
        return false;
    }

    // Nearby columns of the same river share an outlet. Prefer an existing
    // opening, then the shortest cut. Row-major order breaks ties across tiles.
    private static boolean firstOnFront(OrogenyWaterTile t, short[][] meters, IntUnaryOperator groundY,
                                        int start, int[] length) {
        int side = 2 * SAME_FRONT + 1;
        boolean[] seen = new boolean[side * side];
        int[] queue = new int[seen.length];
        queue[0] = start;
        seen[seen.length / 2] = true;
        int end = 1, head = 0;
        for (int depth = 0; depth <= SAME_FRONT; depth++) {
            int stop = end;
            while (head < stop) {
                int i = queue[head++];
                if (length[i] > 0 && (length[i] < length[start] || length[i] == length[start] && i < start))
                    return false;
                for (int d = 0; d < 4; d++) {
                    int x = i % t.width + DX[d], z = i / t.width + DZ[d];
                    if (x < 0 || z < 0 || x >= t.width || z >= t.height) continue;
                    if (ocean(t, meters, groundY, x, z)) return false;
                    if (depth == SAME_FRONT || t.isLake[z][x] || t.waterY[z][x] != SEA) continue;
                    int k = (z - start / t.width + SAME_FRONT) * side + x - start % t.width + SAME_FRONT;
                    if (!seen[k]) {
                        seen[k] = true;
                        queue[end++] = z * t.width + x;
                    }
                }
            }
        }
        return true;
    }
}
