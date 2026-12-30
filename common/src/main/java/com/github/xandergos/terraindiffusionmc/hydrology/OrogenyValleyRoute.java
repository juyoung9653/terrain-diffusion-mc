package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/**
 * Follow the Orogeny drainage network between fixed endpoints. Search a
 * single through-channel for a gentle descent, charging for bends, excess
 * excavation, high sources near the shore and raised beds as in ValleyRoute.
 */
final class OrogenyValleyRoute {
    private static final int LONG = 96, SHORT = 32, BAND = 64;
    private static final int INF = 1_000_000;
    private final OrogenyWaterTile t;
    private final short[][] heights;
    private final IntUnaryOperator ground;
    private final int[] start = new int[LONG], span = new int[LONG], water = new int[LONG];

    private OrogenyValleyRoute(OrogenyWaterTile t, short[][] heights, IntUnaryOperator ground) {
        this.t = t;
        this.heights = heights;
        this.ground = ground;
    }

    static void refine(OrogenyWaterTile t, short[][] heights, IntUnaryOperator ground) {
        var search = new OrogenyValleyRoute(t, heights, ground);
        // Disjoint world-aligned cells. A long reach owns its cell only if
        // the whole search succeeds. Smaller searches stay inside that cell.
        for (int z = -Math.floorMod(t.minZ, LONG); z < t.height; z += LONG)
            for (int x = -Math.floorMod(t.minX, LONG); x < t.width; x += LONG) {
                if (search.window(x,z,LONG,BAND)
                        || search.attempt(x,z+SHORT,LONG,BAND,true)
                        || search.attempt(x+SHORT,z,LONG,BAND,false)) continue;
                for (int j = 0; j < LONG; j += SHORT) for (int k = 0; k < LONG; k += SHORT)
                    search.window(x+k,z+j,SHORT,SHORT);
            }
    }

    private record Reach(int x0, int z0, int n, int width, boolean alongX, int sign) {
        int along(int i) { return sign > 0 ? i : n - 1 - i; }
        int x(int i, int j) { return x0 + (alongX ? along(i) : j); }
        int z(int i, int j) { return z0 + (alongX ? j : along(i)); }
    }

    private boolean window(int x, int z, int n, int width) {
        return attempt(x,z,n,width,true) || attempt(x,z,n,width,false);
    }

    private boolean attempt(int x0, int z0, int n, int width, boolean alongX) {
        if (x0 < 0 || z0 < 0 || x0 + (alongX ? n : width) > t.width
                || z0 + (alongX ? width : n) > t.height) return false;
        for (int j = 0; j < width; j++) {
            int x = x0 + (alongX ? 0 : j), z = z0 + (alongX ? j : 0);
            if (t.waterY[z][x] == NONE) continue;
            int sign = alongX ? t.downstreamX[z][x] : t.downstreamZ[z][x];
            var r = new Reach(x0,z0,n,width,alongX,sign);
            return sign != 0 && read(r) && solve(r);
        }
        return false;
    }

    private boolean read(Reach r) {
        for (int i = 0; i < r.n; i++) {
            span[i] = 0;
            for (int j = 0; j < r.width; j++) {
                int x = r.x(i,j), z = r.z(i,j);
                if (OrogenySpillPolicy.protectedWater(t,z,x)) return false;
                int y = t.waterY[z][x];
                if (y == NONE) continue;
                // Interior sections are being solved again. A prior plains
                // adjustment on one edge must not split the original slice.
                if (i > 0 && i < r.n-1) y += t.bankDrop[z][x];
                if (j < 2 || j >= r.width - 2 || y <= 62 || t.surfaceY[z][x] == NONE || t.surfaceY[z][x] >= y
                        || (r.alongX ? t.downstreamX[z][x] : t.downstreamZ[z][x]) != r.sign) return false;
                if (span[i] == 0) {
                    start[i] = j;
                    water[i] = y;
                }
                if (j != start[i] + span[i] || y != water[i]) return false;
                span[i]++;
            }
            if (span[i] < 2 || span[i] > 20) return false;
            if (i > 0 && (Math.abs(start[i] - start[i-1]) > 1 || Math.abs(span[i] - span[i-1]) > 1)) return false;
        }
        int drop = water[0] - water[r.n-1];
        return drop >= 0 && drop <= 16;
    }

    private static int bank(int d) {
        int high = Math.max(0,d-1);
        return d < 0 ? -12*d + 7*d*d : 3*high + 2*high*high;
    }

    private static int pressure(int head, int d) {
        int extra = Math.max(0,head - Math.max(0,d));
        return 3*extra + 2*extra*extra;
    }

    private static int key(int row, int h, int dir, int levels) {
        return (row * levels + h) * 3 + dir + 1;
    }

    private boolean solve(Reach r) {
        int last = r.n-1, low = water[last], levels = water[0] - low + 1;
        int layer = r.width * levels * 3;
        int[] prev = new int[layer], next = new int[layer], raw = new int[r.width];
        byte[] drops = new byte[layer], nextDrops = new byte[layer], parent = new byte[layer * r.n];
        Arrays.fill(prev,INF);
        prev[key(start[0],levels-1,0,levels)] = 0;
        for (int i = 1; i <= last; i++) {
            Arrays.fill(next,INF);
            for (int j = 0; j < r.width; j++)
                raw[j] = ground.applyAsInt(heights[r.z(i,j)][r.x(i,j)]);
            int limit = r.n == LONG ? 24 : 5;
            int first = Math.max(Math.max(2,start[i]-limit),Math.max(start[0]-i,start[last]-(last-i)));
            int end = Math.min(Math.min(r.width-span[i]-2,start[i]+limit),Math.min(start[0]+i,start[last]+last-i));
            for (int row = first; row <= end; row++) {
                for (int h = Math.max(0,levels-1-i); h <= Math.min(levels-1,last-i); h++) {
                    int y = low+h;
                    if (Math.abs(y-water[i]) > 12) continue;
                    int left = raw[row-1]-y, right = raw[row+span[i]]-y;
                    if (left < -2 || right < -2 || left > 5 || right > 5) continue;
                    int local = Math.abs(row-start[i]) + Math.abs(y-water[i]) + bank(left) + bank(right);
                    for (int k = 0; k < span[i]; k++) {
                        int d = raw[row+k]-y;
                        int z = r.z(i,start[i]+k), x = r.x(i,start[i]+k);
                        int bed = t.surfaceY[z][x] - t.waterY[z][x];
                        if (d < bed || d > 5 || raw[row+k] <= 62) { local = INF; break; }
                        local += d < 0 ? -7*d + 9*d*d : 2*d + d*d;
                    }
                    if (local == INF || raw[row-1] <= 62 || raw[row+span[i]] <= 62) continue;
                    for (int dir = -1; dir <= 1; dir++) {
                        if (Math.abs(dir+span[i]-span[i-1]) > 1) continue;
                        int to = key(row,h,dir,levels);
                        for (int pd = -1; pd <= 1; pd++) {
                            if (Math.abs(dir-pd) > 1) continue;
                            int turn = 4*Math.abs(dir) + 12*Math.abs(dir-pd);
                            if (i == last) turn += 12*Math.abs(dir);
                            for (int fall = 0; fall <= 1 && h+fall < levels; fall++) {
                                int from = key(row-dir,h+fall,pd,levels);
                                if (prev[from] == INF) continue;
                                int history = ((drops[from]<<1) | fall) & 63;
                                int head = Integer.bitCount(history);
                                int total = prev[from] + local + turn + pressure(head,left) + pressure(head,right);
                                if (total >= next[to]) continue;
                                next[to] = total;
                                nextDrops[to] = (byte) history;
                                parent[i*layer+to] = (byte) ((pd+1)*2+fall);
                            }
                        }
                    }
                }
            }
            int[] swap = prev;
            prev = next;
            next = swap;
            byte[] swapDrops = drops;
            drops = nextDrops;
            nextDrops = swapDrops;
        }
        int row = start[last], h = 0, dir = 0, best = INF;
        for (int d = -1; d <= 1; d++) {
            int cost = prev[key(row,0,d,levels)];
            if (cost < best) { best = cost; dir = d; }
        }
        if (best == INF) return false;
        int[] rows = start.clone(), ys = water.clone();
        for (int i = last; i > 0; i--) {
            rows[i] = row;
            ys[i] = low+h;
            int step = parent[i*layer+key(row,h,dir,levels)];
            row -= dir;
            h += step%2;
            dir = step/2-1;
        }
        for (int i = 0; i < last; i++) {
            if (rows[i] != start[i]) {
                // Restore both former shoulders. Beyond a wide detour they
                // lie outside the contour pass around the new channel.
                for (int j = Math.max(1,start[i]-4); j < Math.min(r.width-1,start[i]+span[i]+4); j++) {
                    int z = r.z(i,j), x = r.x(i,j);
                    if (t.waterY[z][x] == NONE) t.surfaceY[z][x] = NONE;
                }
                move(r,i,rows[i]-start[i]);
            }
            int side = rows[i+1]-rows[i];
            for (int j = rows[i]; j < rows[i]+span[i]; j++) {
                int z = r.z(i,j), x = r.x(i,j);
                int delta = ys[i]-t.waterY[z][x];
                if (delta != 0) {
                    t.waterY[z][x] += (short) delta;
                    t.surfaceY[z][x] += (short) delta;
                    t.bankDrop[z][x] -= (byte) delta;
                    if (t.plainsAdjusted(z,x)) t.plainWaterTargets[z*t.width+x] = (short) ys[i];
                }
                if (rows[i] != start[i] || rows[i+1] != start[i+1]) {
                    t.downstreamX[z][x] = (byte) (r.alongX ? r.sign : side);
                    t.downstreamZ[z][x] = (byte) (r.alongX ? side : r.sign);
                }
            }
        }
        return true;
    }

    private void move(Reach r, int i, int shift) {
        // Copy toward the free side first, so overlapping slices never
        // overwrite an unread bed, flow vector or source adjustment.
        for (int k = 0; k < span[i]; k++) {
            int j = start[i] + (shift > 0 ? span[i] - 1 - k : k);
            int x = r.x(i,j), z = r.z(i,j), xx = r.x(i,j+shift), zz = r.z(i,j+shift);
            int src = z*t.width+x, dst = zz*t.width+xx;
            if (t.transferred != null) {
                t.transferred.set(dst, t.transferred.get(src));
                t.transferred.clear(src);
            }
            t.waterY[zz][xx] = t.waterY[z][x];
            t.surfaceY[zz][xx] = t.surfaceY[z][x];
            t.channelWidth[zz][xx] = t.channelWidth[z][x];
            t.channelOffset[zz][xx] = t.channelOffset[z][x];
            t.downstreamX[zz][xx] = t.downstreamX[z][x];
            t.downstreamZ[zz][xx] = t.downstreamZ[z][x];
            t.bankDrop[zz][xx] = t.bankDrop[z][x];
            t.plains.set(dst,t.plains.get(src));
            t.plainWaterTargets[dst] = t.plainWaterTargets[src];
            t.waterY[z][x] = t.surfaceY[z][x] = t.plainWaterTargets[src] = NONE;
            t.bankGroundY[z][x] = (short) ground.applyAsInt(heights[z][x]);
            t.bankDrop[z][x] = t.downstreamX[z][x] = t.downstreamZ[z][x] = 0;
            t.channelWidth[z][x] = t.channelOffset[z][x] = 0;
            t.plains.clear(src);
        }
    }
}
