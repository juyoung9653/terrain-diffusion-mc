import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Offline route planning for one eastward reach with fixed endpoints. */
public final class ValleyRoute {
    private static final long UNREACHABLE = Long.MAX_VALUE / 4;
    private static final int DIRECTIONS = 3;
    private static final int BANK_REACH = 4;
    private static final int PRESSURE_STEPS = 6;
    private static final int PRESSURE_MASK = (1 << PRESSURE_STEPS) - 1;
    private static final long MAX_STATES = 8_000_000;

    private record Section(int row, int water, int[] depth, float[] width, float[] offset, byte[] dx, byte[] dz) {}

    private ValleyRoute() {}

    /** Replaces a single connected reach in place when a route can satisfy both fixed ends. */
    public static void route(OrogenyWaterTile tile, short[][] ground) {
        if (tile.fitsBanks() || ground.length != tile.height) return;
        for (short[] row : ground) if (row.length != tile.width) return;
        int first = tile.width, last = -1;
        for (int z = 0; z < tile.height; z++) for (int x = 0; x < tile.width; x++) {
            if (tile.waterY[z][x] == NONE) continue;
            first = Math.min(first, x);
            last = Math.max(last, x);
        }
        if (last <= first + 1) return;

        var sections = new Section[last - first + 1];
        int channel = 0;
        for (int i = 0; i < sections.length; i++) {
            Section section = read(tile, first + i);
            if (section == null || (i > 0 && section.depth().length != channel)) return;
            channel = section.depth().length;
            sections[i] = section;
        }
        Section inlet = sections[0], outlet = sections[sections.length - 1];
        int drop = inlet.water() - outlet.water();
        int rows = tile.height - channel - 1;
        if (drop < 0 || drop >= sections.length || rows <= 0 || inlet.row() < 1 || inlet.row() > rows
                || outlet.row() < 1 || outlet.row() > rows) return;
        int levels = drop + 1;
        long states = (long) sections.length * levels * rows * DIRECTIONS;
        if (states > MAX_STATES) return;

        int[] routeRows = new int[sections.length], routeWater = new int[sections.length];
        if (!solve(tile, ground, first, sections, rows, levels, routeRows, routeWater)) return;
        write(tile, first, sections, routeRows, routeWater);
    }

    private static Section read(OrogenyWaterTile tile, int x) {
        int start = -1, end = -1;
        int water = NONE;
        for (int z = 0; z < tile.height; z++) {
            int top = tile.waterY[z][x];
            if (top == NONE) continue;
            if (protectedAt(tile, z, x) || (start >= 0 && (z != end + 1 || top != water))) return null;
            if (start < 0) start = z;
            water = top;
            end = z;
        }
        if (start < 0) return null;
        int size = end - start + 1;
        int[] depths = new int[size];
        float[] widths = new float[size], offsets = new float[size];
        byte[] dx = new byte[size], dz = new byte[size];
        for (int i = 0; i < size; i++) {
            int z = start + i, bed = tile.surfaceY[z][x];
            if (bed == NONE || bed >= water) return null;
            depths[i] = water - bed;
            widths[i] = tile.channelWidth[z][x];
            offsets[i] = tile.channelOffset[z][x];
            dx[i] = tile.downstreamX[z][x];
            dz[i] = tile.downstreamZ[z][x];
        }
        return new Section(start, water, depths, widths, offsets, dx, dz);
    }

    private static boolean solve(OrogenyWaterTile tile, short[][] ground, int first, Section[] sections,
                                 int rows, int levels, int[] pathRows, int[] pathWater) {
        int layer = rows * levels * DIRECTIONS;
        int last = sections.length - 1, maxWater = sections[0].water(), minWater = sections[last].water();
        int moveLimit = sections[0].depth().length == 1 ? 0 : 1;
        long[] previous = new long[layer], current = new long[layer];
        byte[] parents = new byte[layer * sections.length];
        byte[] previousDrops = new byte[layer], currentDrops = new byte[layer];
        Arrays.fill(previous, UNREACHABLE);
        previous[index(sections[0].row(), maxWater - minWater, 0, levels)] = 0;

        for (int i = 1; i <= last; i++) {
            Arrays.fill(current, UNREACHABLE);
            Section section = sections[i];
            int rowMin = Math.max(1, Math.max(sections[0].row() - i, sections[last].row() - (last - i)));
            int rowMax = Math.min(rows, Math.min(sections[0].row() + i, sections[last].row() + (last - i)));
            int riseMin = Math.max(0, maxWater - minWater - i), riseMax = Math.min(levels - 1, last - i);
            for (int z = rowMin; z <= rowMax; z++) for (int y = riseMin; y <= riseMax; y++) {
                long local = groundCost(tile, ground, first + i, z, y + minWater, section);
                if (local == UNREACHABLE) continue;
                long elevationCost = Math.abs((y + minWater) - section.water());
                int leftBank = ground[z - 1][first + i], rightBank = ground[z + section.depth().length][first + i];
                int water = y + minWater;
                for (int dz = -moveLimit; dz <= moveLimit; dz++) {
                    int oldZ = z - dz;
                    if (oldZ < 1 || oldZ > rows) continue;
                    int key = index(z, y, dz, levels);
                    for (int priorDz = -moveLimit; priorDz <= moveLimit; priorDz++) {
                        if (Math.abs(dz - priorDz) > 1) continue;
                        long turn = 4L * Math.abs(dz) + 12L * Math.abs(dz - priorDz);
                        if (i == last) turn += 12L * Math.abs(dz - sections[last].dz()[0]);
                        for (int drop = 0; drop <= 1 && y + drop < levels; drop++) {
                            int from = index(oldZ, y + drop, priorDz, levels);
                            long prior = previous[from];
                            if (prior == UNREACHABLE) continue;
                            int drops = (previousDrops[from] << 1 | drop) & PRESSURE_MASK;
                            int highWater = water + Integer.bitCount(drops);
                            long pressure = pressureCost(highWater, water, leftBank) + pressureCost(highWater, water, rightBank);
                            long total = prior + local + elevationCost + turn + pressure;
                            if (total >= current[key]) continue;
                            current[key] = total;
                            currentDrops[key] = (byte) drops;
                            parents[i * layer + key] = (byte) (1 + (priorDz + 1) * 2 + drop);
                        }
                    }
                }
            }
            long[] swap = previous;
            previous = current;
            current = swap;
            byte[] oldDrops = previousDrops;
            previousDrops = currentDrops;
            currentDrops = oldDrops;
        }

        int z = sections[last].row(), y = 0, direction = 0;
        long best = UNREACHABLE;
        for (int dz = -moveLimit; dz <= moveLimit; dz++) {
            long cost = previous[index(z, y, dz, levels)];
            if (cost < best) {
                best = cost;
                direction = dz;
            }
        }
        if (best == UNREACHABLE) return false;
        for (int i = last; i > 0; i--) {
            pathRows[i] = z;
            pathWater[i] = y + minWater;
            int parent = parents[i * layer + index(z, y, direction, levels)] - 1;
            z -= direction;
            y += parent % 2;
            direction = parent / 2 - 1;
        }
        pathRows[0] = sections[0].row();
        pathWater[0] = maxWater;
        return true;
    }

    private static int index(int z, int water, int direction, int levels) {
        return ((z - 1) * levels + water) * DIRECTIONS + direction + 1;
    }

    private static long groundCost(OrogenyWaterTile tile, short[][] ground, int x, int z, int water, Section section) {
        int width = section.depth().length;
        long cost = Math.abs(z - section.row());
        for (int i = 0; i < width; i++) {
            if (protectedAt(tile, z + i, x)) return UNREACHABLE;
            int bed = water - section.depth()[i];
            if (bed <= NONE || bed > Short.MAX_VALUE) return UNREACHABLE;
            int relief = ground[z + i][x] - water;
            // The original depth must be dug even at a flush waterline. Score only extra incision or raised water.
            if (relief < 0) cost += -7L * relief + 9L * relief * relief;
            else cost += 2L * relief + (long) relief * relief;
            int raisedBed = Math.max(0, bed - ground[z + i][x]);
            cost += 8L * raisedBed * raisedBed;
        }
        return cost + bankCost(ground[z - 1][x] - water) + bankCost(ground[z + width][x] - water);
    }

    private static long bankCost(int relief) {
        if (relief < 0) return -12L * relief + 7L * relief * relief;
        long high = Math.max(0, relief - 1);
        return 3 * high + 2 * high * high;
    }

    private static long pressureCost(int highWater, int localWater, int ground) {
        long extraBank = Math.max(0, highWater - Math.max(localWater, ground));
        return 3 * extraBank + 2 * extraBank * extraBank;
    }

    private static void write(OrogenyWaterTile tile, int first, Section[] sections, int[] rows, int[] waters) {
        for (int i = 0; i < sections.length; i++) {
            int x = first + i;
            Section previous = sections[i];
            int width = previous.depth().length;
            int start = Math.max(0, previous.row() - BANK_REACH);
            int end = Math.min(tile.height, previous.row() + width + BANK_REACH);
            for (int z = start; z < end; z++) {
                if (protectedAt(tile, z, x)) continue;
                tile.surfaceY[z][x] = NONE;
                tile.waterY[z][x] = NONE;
                tile.downstreamX[z][x] = 0;
                tile.downstreamZ[z][x] = 0;
                tile.channelWidth[z][x] = 0;
                tile.channelOffset[z][x] = 0;
                tile.loweredSources[z][x] = false;
            }
            for (int offset = 0; offset < width; offset++) {
                int z = rows[i] + offset;
                tile.waterY[z][x] = (short) waters[i];
                tile.surfaceY[z][x] = (short) (waters[i] - previous.depth()[offset]);
                tile.channelWidth[z][x] = previous.width()[offset];
                tile.channelOffset[z][x] = previous.offset()[offset];
                boolean outlet = i == sections.length - 1;
                tile.downstreamX[z][x] = outlet ? previous.dx()[offset] : (byte) 1;
                tile.downstreamZ[z][x] = outlet ? previous.dz()[offset] : (byte) (rows[i + 1] - z + offset);
            }
        }
    }

    private static boolean protectedAt(OrogenyWaterTile tile, int z, int x) {
        return tile.isLake[z][x] || tile.nearMouth[z][x] || tile.coastalLink[z][x];
    }
}
