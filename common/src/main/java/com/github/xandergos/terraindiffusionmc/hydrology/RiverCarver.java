package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.function.IntUnaryOperator;

/**
 * Applies river and lake data to one block-resolution heightmap tile.
 *
 * <p>For every block column it decides whether the column is a river channel, a river bank, a lake
 * or untouched, and produces:
 * <ul>
 *   <li>{@code surfaceY}: replacement terrain surface height (top solid block) where it was carved
 *       or built up, {@link #NONE} elsewhere;</li>
 *   <li>{@code waterY}: Y of the highest water block for columns that hold inland water,
 *       {@link #NONE} elsewhere.</li>
 * </ul>
 * It also rewrites biome ids so water columns (and the 4x4 biome cell around them) become river.
 *
 * <p>The result for a column depends only on that column's own terrain height and the region
 * data, never on the tile it is computed in, so adjacent tiles agree exactly.
 *
 * <p>Pure Java (no Minecraft types).
 */
public final class RiverCarver {
    /** World scale used for v6 catchment thresholds and channel cross-sections. */
    public static final int REFERENCE_SCALE = 2;
    private static final Logger LOG = LoggerFactory.getLogger(RiverCarver.class);
    private static boolean LOGGED_BUILD;
    public static final short NONE = Short.MIN_VALUE;
    public static final short BIOME_RIVER = 120, BIOME_FROZEN_RIVER = 121;

    /** Biome ids (from the biome classifier) that never get water: snowy / stony peaks and oceans. */
    // Biomes where no water is placed. Empty: streams and rivers are now allowed in stony and snowy peaks too
    // (previously {32, 33, 35, 41, 44, 46, 48}); the altitude and temperature limits in RiverMap still apply.
    /** Biome ids that are frozen, so their rivers become frozen rivers. */
    /** True where the ground drops 2+ blocks per block next to (x, z): a cliff, not a stream bed. */
    private static boolean steepAt(int[] ytop, int H, int W, int r, int c) {
        int t = ytop[r * W + c];
        int[] dr = {-2, 2, 0, 0}, dc = {0, 0, -2, 2};
        for (int k = 0; k < 4; k++) {
            int rr = r + dr[k], cc = c + dc[k];
            if (rr < 0 || cc < 0 || rr >= H || cc >= W) continue;
            if (Math.abs(ytop[rr * W + cc] - t) >= 5) return true;
        }
        return false;
    }

    /** True for cold biomes where river and lake surfaces freeze. */
    public static boolean isFrozen(short biome) { return contains(FROZEN_BIOMES, biome); }

    private static final short[] FROZEN_BIOMES = {3, 16, 32, 33, 34, 48, 49, 50, 51, 85, 116, 131};   // 50 tundra, 51 polar desert, 85 arctic

    /** Deepest a steep channel column is cut down to its cross-section's lowest column (blocks). */
    private static final int STEP_CUT_MAX = 4;
    /** Water-level drop allowed per block along the channel inside one cross-section (see the one-level pass). */
    private static final float STEEP_ALLOW = 2f;
    /** Deepest a rock fin (at most two columns thick) between two reaches of a channel is cut (see the hole pass). */
    private static final int FIN_MAX = 24;

    /**
     * Steps (1 or 2) from (r, c) along {@code step} (an index offset) to the first stream or river water, crossing at
     * most one dry column on the way, or -1 if there is none that close (or it is lake water, or the tile ends).
     */

    /** Distance (blocks) from the channel edge over which banks are shaped. */
    private static final float BANK = 4f;   // how far a stream reshapes the ground beside it (was 8: diagonal steps reached too far)
    /** How many blocks below the ground at its edge a channel's water may drop to meet lower ground across its banks. */
    private static final int DIG_MAX = 4;
    /** Bank rise per block of distance from the channel edge. */
    private static final float SLOPE = 1f;
    /** Water depth in blocks for stream / river / main river. */
    private static final int[] DEPTH = {0, 1, 3, 5};   // rivers deeper (were 2 and 3) so boats can use them

    /** Water depth of a channel column: rivers deepen from 1 block at the edge to their full depth in the middle. */
    private static int channelDepth(float size, float sc, float hw) {
        float d = depthAt(size);
        if (d <= 1f) return 1;
        float frac = Math.max(0f, Math.min(1f, -sc / (0.6f * hw)));
        return 1 + Math.round((d - 1f) * frac);
    }

    /** Full depth (blocks) of a channel of continuous size (1 stream, 2 river, 3 main river; see RiverMap.Result#size). */
    private static float depthAt(float size) {
        int lo = Math.max(RiverMap.STREAM, Math.min(RiverMap.MAIN - 1, (int) Math.floor(size)));
        float t = Math.max(0f, Math.min(1f, size - lo));
        return DEPTH[lo] + (DEPTH[lo + 1] - DEPTH[lo]) * t;
    }

    /** Half width (blocks) of a channel of continuous size: geometric between the classes' widths. */
    static float halfWidthAt(float size, int scale) {
        int lo = Math.max(RiverMap.STREAM, Math.min(RiverMap.MAIN - 1, (int) Math.floor(size)));
        float t = Math.max(0f, Math.min(1f, size - lo));
        float a = halfWidth((byte) lo, scale), b = halfWidth((byte) (lo + 1), scale);
        return a * (float) Math.pow(b / a, t);
    }

    /** Size of the channel at region pixel k, drawn as class {@code cls} (lake pixels carrying a stream: the class). */
    private static float pixelSize(RiverService.Region reg, int k, byte cls) {
        float s = reg.size != null ? reg.size[k] : 0f;
        if (s <= 0f) return cls;
        return cls >= RiverMap.MAIN ? Math.max(3f, s) : Math.max(cls, Math.min(cls + 0.999f, s));
    }

    /** Provides the region that owns a given region index. */
    public interface Regions {
        RiverService.Region get(int ri, int rj);
    }

    private RiverCarver() { }

    /** Local references live for exactly one raster, never across worlds or cache generations. */
    private static final class TileRegions implements Regions {
        final Regions source;
        final int firstI, firstJ, rows, cols;
        final RiverService.Region[] entries;
        final long[] lastUse;
        int clock;

        TileRegions(Regions source, int size, int pi0, int pj0, int pi1, int pj1) {
            this.source = source;
            firstI = Math.floorDiv(pi0, size) - 1;
            firstJ = Math.floorDiv(pj0, size) - 1;
            rows = Math.floorDiv(pi1, size) - firstI + 2;
            cols = Math.floorDiv(pj1, size) - firstJ + 2;
            entries = new RiverService.Region[rows * cols];
            lastUse = new long[entries.length];
        }

        @Override public RiverService.Region get(int ri, int rj) {
            int r = ri - firstI, c = rj - firstJ;
            if (r < 0 || r >= rows || c < 0 || c >= cols) return source.get(ri, rj);
            int i = r * cols + c;
            lastUse[i] = ((long) ++clock << 32) | i;
            var found = entries[i];
            return found != null ? found : (entries[i] = source.get(ri, rj));
        }

        // With at most 16 distinct keys and 24 slots in RiverService, a touched
        // key cannot be evicted during this call. First touches therefore cause
        // exactly the original misses. Replay the final recency order to leave
        // the same next victim for the next tile. Larger windows bypass this cache.
        void restoreOrder() {
            Arrays.sort(lastUse);
            for (long visit : lastUse) if (visit != 0) {
                int i = (int) visit;
                source.get(firstI + i / cols, firstJ + i % cols);
            }
        }
    }

    /** Preserve the original lake window and row-major source request order.
     * Only zero distance was consumed, so membership is enough. */
    /**
     * Enumerate exactly the first accesses of LakeMask. ownerRegion first asks
     * for the owner, then possibly a prefix of the same ordered neighbour list
     * that lakeRegion always visits in full. This is independent of lake data.
     * Between region edges and the two margin edges the list is constant.
     */
    public static long[] lakeInputs(int z, int x, int h, int w, int scale, int size, int margin) {
        if (margin < 0 || margin >= size || h <= 0 || w <= 0) return new long[0];
        int pad = Math.max(3, scale) / scale + 1;
        int top = Math.floorDiv(z, scale) - pad, left = Math.floorDiv(x, scale) - pad;
        int bottom = Math.floorDiv(z + h - 1, scale) + pad;
        int right = Math.floorDiv(x + w - 1, scale) + pad;
        // TileRegions holds at most sixteen distinct keys on this path.
        if (Math.floorDiv(bottom, size) - Math.floorDiv(top, size) > 1 ||
                Math.floorDiv(right, size) - Math.floorDiv(left, size) > 1) return new long[0];
        long[] keys = new long[16];
        int used = 0;
        for (int i = top; i <= bottom; i = nextBoundary(i, size, margin))
            for (int j = left; j <= right; j = nextBoundary(j, size, margin)) {
                int ri = Math.floorDiv(i, size), rj = Math.floorDiv(j, size);
                used = recordFirst(keys, used, ri, rj);
                for (int di = -1; di <= 1; di++) for (int dj = -1; dj <= 1; dj++)
                    if (inWindow(i,j,ri+di,rj+dj,size,margin))
                        used = recordFirst(keys, used, ri+di, rj+dj);
            }
        return Arrays.copyOf(keys, used);
    }

    private static int nextBoundary(int n, int size, int margin) {
        int start = Math.floorDiv(n, size) * size;
        int next = start + size;
        if (start + margin > n) next = Math.min(next, start + margin);
        if (start + size - margin > n) next = Math.min(next, start + size - margin);
        return next;
    }

    private static int recordFirst(long[] keys, int used, int i, int j) {
        long key = ((long) i << 32) ^ (j & 0xffffffffL);
        for (int k = 0; k < used; k++) if (keys[k] == key) return used;
        keys[used] = key;
        return used + 1;
    }

    private static final class LakeMask {
        final int scale, top, left, width;
        final boolean[] lake;
        LakeMask(Regions regions, int size, int scale, int z, int x, int h, int w) {
            this.scale = scale;
            int pad = Math.max(3, scale) / scale + 1;
            top = Math.floorDiv(z, scale) - pad;
            left = Math.floorDiv(x, scale) - pad;
            width = Math.floorDiv(x + w - 1, scale) + pad - left + 1;
            int rows = Math.floorDiv(z + h - 1, scale) + pad - top + 1;
            lake = new boolean[width * rows];
            for (int r = 0; r < rows; r++) for (int c = 0; c < width; c++) {
                int pi = top + r, pj = left + c;
                var owner = lakeRegion(regions, pi, pj, size);
                int k = owner.index(pi, pj);
                lake[r * width + c] = k >= 0 && owner.cls[k] == RiverMap.LAKE;
            }
        }

        boolean contains(int z, int x) {
            return lake[(Math.floorDiv(z, scale) - top) * width + Math.floorDiv(x, scale) - left];
        }
    }

    /** Half channel width in blocks. Grows with world scale but never gets thinner than a minimum. */
    static float halfWidth(byte cls, int scale) {
        switch (cls) {
            case RiverMap.STREAM: return Math.max(1.0f, 0.45f * scale);
            case RiverMap.RIVER:  return Math.max(3.5f, 1.60f * scale);   // wider, navigable (was 2.0 / 0.90)
            default:              return Math.max(6.0f, 2.60f * scale);   // main rivers (was 3.5 / 1.50)
        }
    }

    /**
     * Region index (one axis) whose data to use for a pixel: the preferred region if the pixel is
     * within its trusted area, otherwise the region that owns the pixel.
     */
    private static int ownerIndex(int pixel, int preferred, int regionSize, int trust) {
        int lo = preferred * regionSize - trust;
        int hi = (preferred + 1) * regionSize + trust;
        return (pixel >= lo && pixel < hi) ? preferred : Math.floorDiv(pixel, regionSize);
    }

    /**
     * The region whose lake data to use at native pixel (pi, pj), the same from every tile: two regions can see a lake
     * near their common edge differently (one window cuts the basin off and fills it to another level), and tiles on
     * either side each preferring their own region left a wall of water where they met (Calvin, Oct 25, X 64512
     * Z -13470: levels 11 blocks apart). The pixel's own region is used when it sees the lake whole and the lake's
     * deepest pixel lies in its square; otherwise a neighbouring region that does; otherwise its own region.
     */
    public static RiverService.Region lakeRegion(Regions regions, int pi, int pj, int regionSize) {
        RiverService.Region chosen = ownerRegion(regions, pi, pj, regionSize);
        // The fullest whole view wins (Dec 19). A region whose window cuts off a big basin sees only a smaller lake in a
        // pit inside it, whole and at a lower level; when that pit is also the big lake's deepest point, it owned the
        // pixels, and its low inner lake sat 70 m (7 blocks) under the big lake round it, behind walls of standing water
        // (Calvin, X 69737 Z 37688: regions to the west saw only the inner lake at 4532 m, those to the east the whole
        // lake at 4606 m). A window can only add enclosing basins, never take water away, so of the regions that see a
        // whole lake here, the highest level is the truest; equal levels keep the owner chosen above.
        int ori = Math.floorDiv(pi, regionSize), orj = Math.floorDiv(pj, regionSize);
        RiverService.Region o = regions.get(ori, orj);
        int margin = ori * regionSize - o.i0;
        float have = Float.NEGATIVE_INFINITY;
        int kc = chosen.index(pi, pj);
        if (kc >= 0 && chosen.cls[kc] == RiverMap.LAKE && chosen.lakeComplete[chosen.lakeComp[kc]]) have = chosen.surface[kc];
        RiverService.Region best = null;
        float bestLevel = have + LEVEL_TOLERANCE_M;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                if (!inWindow(pi, pj, ori + di, orj + dj, regionSize, margin)) continue;
                RiverService.Region r = regions.get(ori + di, orj + dj);
                int q = r.index(pi, pj);
                if (q < 0 || r.cls[q] != RiverMap.LAKE || !r.lakeComplete[r.lakeComp[q]]) continue;
                if (r.surface[q] > bestLevel) { bestLevel = r.surface[q]; best = r; }
            }
        }
        return best != null ? best : chosen;
    }

    /** Levels (m) closer than this count as the same lake seen alike (the owner's view is kept). */
    private static final float LEVEL_TOLERANCE_M = 0.5f;

    /** The region whose view of the lake at native pixel (pi, pj) is used, by ownership (see {@link #lakeRegion}). */
    private static RiverService.Region ownerRegion(Regions regions, int pi, int pj, int regionSize) {
        int ori = Math.floorDiv(pi, regionSize), orj = Math.floorDiv(pj, regionSize);
        RiverService.Region o = regions.get(ori, orj);
        int k = o.index(pi, pj);
        if (k < 0) return o;
        int margin = ori * regionSize - o.i0;
        if (o.cls[k] == RiverMap.LAKE) {
            if (o.ownsLakeAt(k)) return o;
        } else {
            // Not lake here: only worth asking the neighbours if this region sees a cut-off lake right beside it.
            boolean near = false, ownBeside = false;
            for (int dr = -1; dr <= 1 && !near; dr++) {
                for (int dc = -1; dc <= 1; dc++) {
                    int q = o.index(pi + dr, pj + dc);
                    if (q >= 0 && o.cls[q] == RiverMap.LAKE) ownBeside = true;
                    if (q >= 0 && o.cls[q] == RiverMap.LAKE && !o.ownsLakeAt(q)) { near = true; break; }
                }
            }
            if (!near && ownBeside) return o;
            if (!near) {
                // Not even a cut-off lake here, but a neighbouring region may see a lake that crosses the seam (Calvin,
                // Oct 28, X 1536 Z -4430: the east region's lake stopped dead in a straight line along the region seam,
                // the west region seeing no lake there at all). Its lake is used if it owns it.
                for (int di = -1; di <= 1; di++) {
                    for (int dj = -1; dj <= 1; dj++) {
                        if (di == 0 && dj == 0 || !inWindow(pi, pj, ori + di, orj + dj, regionSize, margin)) continue;
                        RiverService.Region nb = regions.get(ori + di, orj + dj);
                        // The pixel or one beside it (its one-pixel rim) in a lake that region owns.
                        for (int er = -1; er <= 1; er++)
                            for (int ec = -1; ec <= 1; ec++) {
                                int q = nb.index(pi + er, pj + ec);
                                if (q >= 0 && nb.cls[q] == RiverMap.LAKE && nb.ownsLakeAt(q)) return nb;
                            }
                    }
                }
                return o;
            }
        }
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                if (di == 0 && dj == 0 || !inWindow(pi, pj, ori + di, orj + dj, regionSize, margin)) continue;
                RiverService.Region nb = regions.get(ori + di, orj + dj);
                int q = nb.index(pi, pj);
                if (q >= 0 && nb.cls[q] == RiverMap.LAKE && nb.ownsLakeAt(q)) return nb;
            }
        }
        // No region both sees the lake whole and holds its deepest pixel: the first that sees it whole (the pixel's own
        // region first, then the neighbours in a fixed order), which every tile picks alike.
        if (o.cls[k] == RiverMap.LAKE && o.lakeComplete[o.lakeComp[k]]) return o;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                if (di == 0 && dj == 0 || !inWindow(pi, pj, ori + di, orj + dj, regionSize, margin)) continue;
                RiverService.Region nb = regions.get(ori + di, orj + dj);
                int q = nb.index(pi, pj);
                if (q >= 0 && nb.cls[q] == RiverMap.LAKE && nb.lakeComplete[nb.lakeComp[q]]) return nb;
            }
        }
        return o;
    }

    /** Whether native pixel (pi, pj) lies in region (ri, rj)'s window (its square plus the margin). */
    private static boolean inWindow(int pi, int pj, int ri, int rj, int regionSize, int margin) {
        return pi >= ri * regionSize - margin && pi < (ri + 1) * regionSize + margin
                && pj >= rj * regionSize - margin && pj < (rj + 1) * regionSize + margin;
    }

    /** How many lake pixels a stream's channel is carried into (inlets) or out of (outlets) a lake. */
    private static final int LAKE_LINK = 8;

    /**
     * Draws the channel segments that start at native pixel (pi, pj) in one region's data (see the loop in apply):
     * a stream pixel's segment to its downstream pixel (carried LAKE_LINK pixels into a lake it enters), or a lake
     * outlet's channel.
     */
    private static void drawPixel(RiverService.Region reg, int pi, int pj, int scale, int channelScale, int i1, int j1, int H, int W,
                                  float[] score, byte[] cA, float[] wA, float[] zA, float[] cpx, float[] cpz,
                                  float[] pt, OrogenyWaterTile tile) {
        int k = reg.index(pi, pj);
        if (k < 0) return;
        byte cls0 = reg.cls[k];
        int q0 = reg.downstream[k];
        if (q0 < 0) return;
        // A channel also runs through the edge of a lake's pixels: a lake pixel whose flow leaves the lake within
        // LAKE_LINK pixels carries the outlet stream, and a stream entering a lake continues LAKE_LINK pixels in.
        // Otherwise the flat ground inside the lake mask but level with the water (left dry) cut the stream off.
        byte cls;
        boolean inlet = false;
        if (cls0 >= RiverMap.STREAM && cls0 <= RiverMap.MAIN) {
            cls = cls0;
            inlet = true;
        } else if (cls0 == RiverMap.LAKE) {
            // Only the lake pixel that drains straight into a stream (the outlet). Its channel is carried straight
            // back into the lake, against the stream's direction, so it is one line and not a fan of every lake
            // pixel that drains toward the outlet.
            byte cq = reg.cls[q0];
            if (cq < RiverMap.STREAM || cq > RiverMap.MAIN) return;
            int kr = k / reg.width, kc = k % reg.width, qr = q0 / reg.width, qc = q0 % reg.width;
            int dr = qr - kr, dc = qc - kc;
            drawSegment(reg, k, q0, cq, 1f, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
            int curR = kr, curC = kc;
            for (int st = 0; st < LAKE_LINK; st++) {
                int prR = curR - dr, prC = curC - dc;
                if (prR < 0 || prC < 0 || prR >= reg.height || prC >= reg.width) break;
                int prev = prR * reg.width + prC;
                if (reg.cls[prev] != RiverMap.LAKE) break;
                drawSegment(reg, prev, curR * reg.width + curC, cq, 1f, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
                curR = prR; curC = prC;
            }
            return;
        } else {
            return;
        }
        int segK = k, q = q0;
        float widen = estuaryWiden(reg, k, cls);
        for (int seg = 0; seg <= LAKE_LINK; seg++) {
            drawSegment(reg, segK, q, cls, widen, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
            if (!inlet || reg.cls[q] != RiverMap.LAKE) break;
            segK = q;
            q = reg.downstream[segK];
            if (q < 0) break;
        }
    }

    /**
     * The region across the nearest boundary from region index {@code r} (one axis) if {@code pixel} lies within
     * {@code seam} pixels of that boundary and {@code r} is its owner or the region next to it, else {@code r}. Tiles
     * on both sides get the same pair, whichever of the two they prefer.
     */
    private static int seamNeighbour(int pixel, int r, int regionSize, int seam) {
        int owner = Math.floorDiv(pixel, regionSize);
        int off = pixel - owner * regionSize;
        int other = off < seam ? owner - 1 : off >= regionSize - seam ? owner + 1 : owner;
        if (other == owner) return r;
        // The pair is {owner, other}; return the one that isn't r.
        if (r == owner) return other;
        if (r == other) return owner;
        return r;
    }

    /** Rasterises one flow segment (pixel k to its downstream pixel q) into the per-column channel score. */
    private static void drawSegment(RiverService.Region reg, int k, int q, byte cls, float widen, int scale, int channelScale, int i1, int j1,
                                    int H, int W, float[] score, byte[] cA, float[] wA, float[] zA, float[] cpx,
                                    float[] cpz, float[] pt, OrogenyWaterTile tile) {
        // Centre line smoothed with a 1-2-1 filter along the flow direction so the D8
        // staircase turns into gentle curves (all branches of a confluence still meet).
        smoothPoint(reg, k, scale, pt);
        float ax = pt[0], az = pt[1];
        smoothPoint(reg, q, scale, pt);
        float bx = pt[0], bz = pt[1];
        drawCapsule(ax, az, bx, bz, cls, pixelSize(reg, k, cls), pixelSize(reg, q, cls),
                widen, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, tile,
                reg.downstream[k] == q ? (byte) Integer.signum(q % reg.width - k % reg.width) : (byte) 0,
                reg.downstream[k] == q ? (byte) Integer.signum(q / reg.width - k / reg.width) : (byte) 0,
                reg.downstream[k] == q && isNearMouth(reg, k));
    }

    /** Rasterises a channel centre line from (ax, az) to (bx, bz), in block coordinates, into the channel score. */
    private static void drawCapsule(float ax, float az, float bx, float bz, byte cls, float sizeA,
                                    float sizeB, float widen, int scale, int i1, int j1, int H, int W, float[] score,
                                    byte[] cA, float[] wA, float[] zA, float[] cpx, float[] cpz,
                                    OrogenyWaterTile tile, byte downstreamX, byte downstreamZ, boolean nearMouth) {
        // The width follows the channel size from one end of the segment to the other, so it changes gradually.
        float hwA = halfWidthAt(sizeA, scale) * widen, hwB = halfWidthAt(sizeB, scale) * widen;
        float reach = Math.max(hwA, hwB) + BANK;
        int cMin = Math.max(0, (int) Math.floor(Math.min(ax, bx) - reach - j1));
        int cMax = Math.min(W - 1, (int) Math.ceil(Math.max(ax, bx) + reach - j1));
        int rMin = Math.max(0, (int) Math.floor(Math.min(az, bz) - reach - i1));
        int rMax = Math.min(H - 1, (int) Math.ceil(Math.max(az, bz) + reach - i1));
        if (cMin > cMax || rMin > rMax) return;

        float dx = bx - ax, dz = bz - az;
        float len2 = dx * dx + dz * dz;
        for (int r = rMin; r <= rMax; r++) {
            float pz = i1 + r + 0.5f;
            for (int c = cMin; c <= cMax; c++) {
                float px = j1 + c + 0.5f;
                float t = len2 > 0f ? ((px - ax) * dx + (pz - az) * dz) / len2 : 0f;
                t = t < 0f ? 0f : (t > 1f ? 1f : t);
                float ex = ax + t * dx - px, ez = az + t * dz - pz;
                float hw = hwA + (hwB - hwA) * t;
                float sc = (float) Math.sqrt(ex * ex + ez * ez) - hw;
                if (sc >= BANK) continue;
                int idx = r * W + c;
                if (sc < score[idx] - 1e-3f || (Math.abs(sc - score[idx]) <= 1e-3f && cls > cA[idx])) {
                    score[idx] = sc;
                    cA[idx] = cls;
                    wA[idx] = widen;
                    zA[idx] = sizeA + (sizeB - sizeA) * t;
                    cpx[idx] = ax + t * dx;   // nearest point on the centre line: identifies the channel's cross-section
                    cpz[idx] = az + t * dz;
                    tile.downstreamX[r][c] = downstreamX;
                    tile.downstreamZ[r][c] = downstreamZ;
                    tile.nearMouth[r][c] = sc <= 0f && nearMouth;
                    tile.channelWidth[r][c] = 2 * hw;
                    tile.channelOffset[r][c] = Math.min(1f, (sc + hw) / hw);
                }
            }
        }
    }

    /**
     * An upstream watershed can extend past the area used to count local
     * discharge. Share the last drawn outlet with the receiving region and
     * follow its drainage, not a straight line to the nearest stretch of sand.
     * Never change cached regions or publish a partial path to the edge of
     * this request. Every tile considers the same world-aligned donor rings.
     */
    private static final class Transfers {
        final Regions regions;
        final int size, seam, reach;
        final int scale, channelScale, i1, j1, h, w;
        final float[] score, wA, zA, cpx, cpz, point;
        final byte[] cA;
        final OrogenyWaterTile tile;
        final int[] path;
        int firstRow, lastRow, firstCol, lastCol;

        Transfers(Regions regions, int size, int seam, int scale, int channelScale, int i1, int j1, int h, int w,
                  float[] score, byte[] cA, float[] wA, float[] zA, float[] cpx,
                  float[] cpz, float[] point, OrogenyWaterTile tile) {
            this.regions = regions;
            this.size = size;
            this.seam = seam;
            this.scale = scale;
            this.channelScale = channelScale;
            this.i1 = i1;
            this.j1 = j1;
            this.h = h;
            this.w = w;
            this.score = score;
            this.cA = cA;
            this.wA = wA;
            this.zA = zA;
            this.cpx = cpx;
            this.cpz = cpz;
            this.point = point;
            this.tile = tile;
            // Bound the contributor set independently of the rendered tile.
            reach = size / 2;
            path = new int[2 * size];
        }

        void draw(int pi0, int pj0, int pi1, int pj1) {
            if (seam >= reach) return;
            firstRow = Math.floorDiv(pi0-reach-1,size);
            lastRow = Math.floorDiv(pi1+reach+1,size);
            firstCol = Math.floorDiv(pj0-reach-1,size);
            lastCol = Math.floorDiv(pj1+reach+1,size);
            for (int i = firstRow; i <= lastRow; i++)
                for (int j = firstCol; j <= lastCol; j++) {
                    RiverService.Region r = regions.get(i,j);
                    if (r == null || r.elev == null) continue;
                    int loI = i*size-seam, loJ = j*size-seam;
                    int hiI = (i+1)*size+seam-1, hiJ = (j+1)*size+seam-1;
                    for (int x = loJ; x <= hiJ; x++) {
                        outlet(r,loI,x);
                        outlet(r,hiI,x);
                    }
                    for (int z = loI+1; z < hiI; z++) {
                        outlet(r,z,loJ);
                        outlet(r,z,hiJ);
                    }
                }
        }

        private boolean inside(RiverService.Region r, int i, int j, int extra) {
            return i >= r.ri*size-extra && i < (r.ri+1)*size+extra
                && j >= r.rj*size-extra && j < (r.rj+1)*size+extra;
        }

        private void outlet(RiverService.Region source, int i, int j) {
            int from = source.index(i,j);
            if (from < 0) return;
            byte cls = source.cls[from];
            if (cls < RiverMap.STREAM || cls > RiverMap.MAIN) return;
            int q = source.downstream[from];
            if (q < 0) return;
            int qi = source.i0 + q/source.width, qj = source.j0 + q%source.width;
            if (inside(source, qi, qj, seam)) return;
            // A receiving region outside the contributor set cannot reach
            // the raster. Don't ask the model for another ring of windows.
            int ri = Math.floorDiv(qi,size), rj = Math.floorDiv(qj,size);
            if (ri<firstRow || ri>lastRow || rj<firstCol || rj>lastCol) return;
            RiverService.Region receiver = regions.get(ri,rj);
            if (receiver == null || receiver.elev == null) return;
            int k = receiver.index(qi,qj);
            if (k < 0 || receiver.cls[k] != RiverMap.NONE) return;
            int count = 0;
            while (k >= 0 && count < path.length) {
                int pi = receiver.i0+k/receiver.width, pj = receiver.j0+k%receiver.width;
                if (!inside(source,pi,pj,reach) || !inside(receiver,pi,pj,reach)) return;
                if (receiver.elev[k] <= 0 || receiver.cls[k] != RiverMap.NONE) {
                    if (count != 0) drawPath(source,q,receiver,count,cls,pixelSize(source,from,cls));
                    return;
                }
                if (inside(source,pi,pj,seam) || receiver.elev[k] > 6000f
                        || receiver.temp != null && receiver.temp[k] < -15f) return;
                path[count++] = k;
                k = receiver.downstream[k];
            }
        }

        private void drawPath(RiverService.Region source, int q, RiverService.Region r,
                              int count, byte cls, float channelSize) {
            // The hand-off point is smoothed in upstream coordinates. Reuse
            // that exact point even if the two D8 direction fields differ.
            smoothPoint(source,q,scale,point);
            for (int n=0; n<count; n++) {
                float x = point[0], z = point[1];
                int k = path[n], d = r.downstream[k];
                smoothPoint(r,d,scale,point);
                drawCapsule(x,z,point[0],point[1],cls,channelSize,channelSize,
                        estuaryWiden(r,k,cls),channelScale,i1,j1,h,w,score,cA,wA,zA,cpx,cpz,tile,
                        (byte) Integer.signum(d%r.width-k%r.width),
                        (byte) Integer.signum(d/r.width-k/r.width),stepsToSea(r,k,ESTUARY)>=0);
            }
        }
    }

    // ---- River mouths ----------------------------------------------------------------
    // Over the last ESTUARY pixels before the sea a river widens and deepens.

    /** Y of the sea's top water block (sea level 63). */
    private static final int SEA_SURFACE_Y = 62;
    /** Pixels upstream of the sea over which a river widens into an estuary (900 m). */
    static final int ESTUARY = 30;
    /** Widest estuary, as a multiple of the river's normal width, by class (stream, river, main). */
    private static final float[] ESTUARY_WIDEN = {1f, 1.5f, 2.5f, 3.5f};
    /** Extra depth (blocks) at the mouth of the widest estuary. */
    private static final int ESTUARY_DEEPEN = 2;
    private static final float DELTA_MAX_M = 15f;
    /** Steps along the flow from pixel k to the first sea pixel (elevation at or below 0), or -1 within {@code limit}. */
    static int stepsToSea(RiverService.Region reg, int k, int limit) {
        if (reg.elev == null) return -1;
        int cur = k;
        for (int s = 0; s <= limit; s++) {
            if (reg.elev[cur] <= 0f) return s;
            int d = reg.downstream[cur];
            if (d < 0) return -1;
            cur = d;
        }
        return -1;
    }

    /** Retains the donor's narrower main channel across a flat coast. */
    private static boolean lowPathToSea(RiverService.Region reg, int k) {
        int cur = k;
        for (int s = 0; s <= ESTUARY + 1; s++) {
            if (reg.elev[cur] <= 0f) return true;
            if (reg.elev[cur] > DELTA_MAX_M) return false;
            int d = reg.downstream[cur];
            if (d < 0) return false;
            cur = d;
        }
        return false;
    }

    /** Width multiplier for a river segment starting at pixel k (1 away from the sea). */
    private static float estuaryWiden(RiverService.Region reg, int k, byte cls) {
        int s = stepsToSea(reg, k, ESTUARY);
        if (s < 0) return 1f;
        float e = 1f - (float) s / ESTUARY;
        float max = ESTUARY_WIDEN[cls];
        if (cls >= RiverMap.RIVER && lowPathToSea(reg, k)) max = 1.3f;
        return 1f + (max - 1f) * e * e;
    }

    /** Depth of a channel column of class cls and size (see RiverMap.Result#size), including the estuary's extra depth. */
    private static int columnDepth(byte cls, float size, float sc, float widen, int scale) {
        int d = channelDepth(size, sc, halfWidthAt(size, scale) * widen);
        float max = ESTUARY_WIDEN[cls];
        if (widen > 1.01f && max > 1f) d += Math.round(ESTUARY_DEEPEN * Math.min(1f, (widen - 1f) / (max - 1f)));
        return d;
    }

    /**
     * True if region pixel k is a stream or river within {@link #ESTUARY} pixels of the sea along its flow: the stretch
     * where it meets the coast. The coast shaper keeps cliffs away from these so rivers reach the sea at sea level.
     */
    public static boolean isNearMouth(RiverService.Region reg, int k) {
        byte c = reg.cls[k];
        return c >= RiverMap.STREAM && c <= RiverMap.MAIN && stepsToSea(reg, k, ESTUARY) >= 0;
    }

    /**
     * Region pixel where the delta that begins at head pixel k reaches the sea (the main channel's mouth), or -1.
     */
    /** Block-space position of pixel {@code k}'s centre line point: (P_k + 2 P_d + P_dd) / 4. */
    private static void smoothPoint(RiverService.Region reg, int k, int scale, float[] out) {
        int d = reg.downstream[k];
        if (d < 0) {
            out[0] = (reg.j0 + k % reg.width + 0.5f) * scale;
            out[1] = (reg.i0 + k / reg.width + 0.5f) * scale;
            return;
        }
        int dd = reg.downstream[d];
        if (dd < 0) dd = d;
        float x = (reg.j0 + k % reg.width + 0.5f) + 2f * (reg.j0 + d % reg.width + 0.5f) + (reg.j0 + dd % reg.width + 0.5f);
        float z = (reg.i0 + k / reg.width + 0.5f) + 2f * (reg.i0 + d / reg.width + 0.5f) + (reg.i0 + dd / reg.width + 0.5f);
        out[0] = x * 0.25f * scale;
        out[1] = z * 0.25f * scale;
    }


    /** Catmull-Rom interpolation of a row-major grid at fractional (row, column), clamped at the grid's edges. */
    private static float catmullRom(float[] g, int gh, int gw, float fr, float fc) {
        int r0 = (int) Math.floor(fr), c0 = (int) Math.floor(fc);
        float tr = fr - r0, tc = fc - c0;
        float[] col = new float[4];
        for (int i = 0; i < 4; i++) {
            int rr = Math.max(0, Math.min(gh - 1, r0 - 1 + i));
            float[] v = new float[4];
            for (int j = 0; j < 4; j++) v[j] = g[rr * gw + Math.max(0, Math.min(gw - 1, c0 - 1 + j))];
            col[i] = cr(v[0], v[1], v[2], v[3], tc);
        }
        return cr(col[0], col[1], col[2], col[3], tr);
    }

    private static float cr(float p0, float p1, float p2, float p3, float t) {
        return 0.5f * (2f * p1 + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t * t + (-p0 + 3f * p1 - 3f * p2 + p3) * t * t * t);
    }

    /** Smooth deterministic value noise in [0,1], lattice spacing 7 blocks, from world block coordinates. */
    private static float valueNoise(int x, int z) { return valueNoise(x, z, 7); }

    private static float valueNoise(int x, int z, int S) {
        int x0 = Math.floorDiv(x, S), z0 = Math.floorDiv(z, S);
        float fx = (x - x0 * S) / (float) S, fz = (z - z0 * S) / (float) S;
        fx = fx * fx * (3f - 2f * fx); fz = fz * fz * (3f - 2f * fz);
        float a = latticeHash(x0, z0), b = latticeHash(x0 + 1, z0), c = latticeHash(x0, z0 + 1), d = latticeHash(x0 + 1, z0 + 1);
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fz;
    }

    private static float latticeHash(int x, int z) {
        int h = x * 374761393 + z * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0xFFFF) / 65535f;
    }

    /** True if a 4-neighbour of the column holds stream (non-lake) water. Shore rounding keeps such lake columns: drying
     *  one left a strip of land between a stream and the lake it runs into. */


    private static boolean contains(short[] set, short v) {
        for (short s : set) if (s == v) return true;
        return false;
    }

    /**
     * @param heightmap  uncarved tile heightmap in metres
     * @param i1         world block Z of the tile's first row
     * @param j1         world block X of the tile's first column
     * @param scale      blocks per native pixel
     * @param metersToY  converts a heightmap value in metres to a Minecraft surface Y
     * @param regionSize native pixels per hydrology region
     * @param trust      pixels beyond a region's own area where its data is still exact; lets one
     *                   region serve a whole tile instead of computing every neighbour
     * @param regions    region provider
     * @return result, or null if the tile has no water at all
     */
    public static OrogenyWaterTile apply(short[][] heightmap, int i1, int j1, int scale,
                               IntUnaryOperator metersToY, int regionSize, int trust, Regions regions) {
        int height = heightmap.length, width = height == 0 ? 0 : heightmap[0].length;
        Channels channels = plan(height, width, i1, j1, scale, metersToY, regionSize, trust, regions);
        return channels == null ? null : channels.carve(heightmap);
    }

    /** A single-use river raster. The caller supplies the padded ground only for nonempty plans. */
    @FunctionalInterface
    public interface Channels {
        OrogenyWaterTile carve(short[][] heightmap);
    }

    /**
     * Collect the same regions in the same order before requesting any block heights.
     * The score of each river segment depends only on the native drainage network.
     * With no channel at all, the original carver returned before reading the ground.
     */
    public static Channels plan(int H, int W, int i1, int j1, int scale, IntUnaryOperator metersToY,
                                int regionSize, int trust, Regions regions) {
        // Locate native pixels at the world's actual scale. Use the same physical
        // width for rasterisation, bed depth, bank searches and the seam halo.
        final int channelScale = REFERENCE_SCALE;
        if (!LOGGED_BUILD) { LOGGED_BUILD = true; LOG.info("[Orogeny] lake code build: v30 (river water level from the cross-section, no gorges on steep slopes)"); }
        final int n = H * W;
        if (n == 0) return null;

        float[] score = new float[n];
        Arrays.fill(score, Float.POSITIVE_INFINITY);
        float[] cpx = new float[n], cpz = new float[n];
        byte[] cA = new byte[n];
        float[] wA = new float[n];
        Arrays.fill(wA, 1f);
        float[] zA = new float[n];   // channel size per column (see RiverMap.Result#size)

        // ---- rivers: rasterise flow segments (pixel centre -> downstream pixel centre)
        float maxReach = halfWidth(RiverMap.MAIN, channelScale) * ESTUARY_WIDEN[RiverMap.MAIN] + BANK;
        int pad = (int) Math.ceil(maxReach / scale) + 1;
        int pi0 = Math.floorDiv(i1, scale) - pad, pi1 = Math.floorDiv(i1 + H - 1, scale) + pad;
        int pj0 = Math.floorDiv(j1, scale) - pad, pj1 = Math.floorDiv(j1 + W - 1, scale) + pad;

        // Pixels this close to a region boundary are drawn from the regions on both sides (see drawPixel's caller): at
        // least the farthest a segment reaches into a tile, so both tiles at a seam draw the same set there.
        final int seam = pad + 1;
        final int prefRi = Math.floorDiv(Math.floorDiv(i1 + H / 2, scale), regionSize);
        final int prefRj = Math.floorDiv(Math.floorDiv(j1 + W / 2, scale), regionSize);

        TileRegions local = new TileRegions(regions, regionSize, pi0, pj0, pi1, pj1);
        if (local.entries.length <= 16) regions = local;
        LakeMask lakes = new LakeMask(regions, regionSize, scale, i1, j1, H, W);
        var tile = new OrogenyWaterTile(j1, i1, W, H);
        float[] pt = new float[2];
        RiverService.Region reg = null;
        int curRi = Integer.MIN_VALUE, curRj = Integer.MIN_VALUE;
        for (int pi = pi0; pi <= pi1; pi++) {
            for (int pj = pj0; pj <= pj1; pj++) {
                int ri = ownerIndex(pi, prefRi, regionSize, trust);
                int rj = ownerIndex(pj, prefRj, regionSize, trust);
                if (reg == null || ri != curRi || rj != curRj) {
                    reg = regions.get(ri, rj);
                    curRi = ri; curRj = rj;
                }
                drawPixel(reg, pi, pj, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
                // Near a region boundary, also the other side's data (Oct 27, Calvin's X 3054-3071 Z 3241): two regions
                // can see a stream's path there differently, and each tile drawing only its own region's view left a
                // 20-block gap where neither drew the channel. Within SEAM pixels of the boundary every tile draws both
                // regions' segments, so the tiles on either side draw the same channels there.
                int seamI = seamNeighbour(pi, ri, regionSize, seam), seamJ = seamNeighbour(pj, rj, regionSize, seam);
                if (seamI != ri) drawPixel(regions.get(seamI, rj), pi, pj, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
                if (seamJ != rj) drawPixel(regions.get(ri, seamJ), pi, pj, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
                if (seamI != ri && seamJ != rj) drawPixel(regions.get(seamI, seamJ), pi, pj, scale, channelScale, i1, j1, H, W, score, cA, wA, zA, cpx, cpz, pt, tile);
            }
        }

        new Transfers(regions,regionSize,seam,scale,channelScale,i1,j1,H,W,score,cA,wA,zA,cpx,cpz,pt,tile)
                .draw(pi0,pj0,pi1,pj1);
        if (regions == local) local.restoreOrder();
        // No channel means neither a bridge, a waterfall nor any bank can be created.
        boolean candidate = false;
        for (float value : score) if (value <= 0f) { candidate = true; break; }
        if (!candidate) return null;
        return heightmap -> carve(heightmap, i1, j1, metersToY, lakes, tile, score, cpx, cpz, cA, wA, zA);
    }

    private static OrogenyWaterTile carve(short[][] heightmap, int i1, int j1, IntUnaryOperator metersToY,
                                          LakeMask lakes, OrogenyWaterTile tile, float[] score,
                                          float[] cpx, float[] cpz, byte[] cA, float[] wA, float[] zA) {
        final int channelScale = REFERENCE_SCALE;
        final int H = tile.height, W = tile.width, n = H * W;
        int[] ytop = new int[n];
        for (int r = 0; r < H; r++)
            for (int c = 0; c < W; c++)
                ytop[r * W + c] = metersToY.applyAsInt(heightmap[r][c]);
        short[][] surfaceY = tile.surfaceY;
        short[][] waterY = tile.waterY;
        boolean any = false;

        // ---- finalise river channels (pass 1), then blend the banks into them (pass 2)
        final int NOWATER = Integer.MIN_VALUE;
        int[] chanWater = new int[n];
        Arrays.fill(chanWater, NOWATER);
        boolean[] steepSkip = new boolean[n];   // channel columns skipped for being too steep (gaps to bridge later)
        // Lowest bed allowed per column: near the sea a channel is no deeper than the sea floor beside it (a river mouth
        // shoals onto a bar rather than ending in a pit deeper than the sea). Integer.MIN_VALUE = no limit.
        int[] bedFloor = new int[n];
        Arrays.fill(bedFloor, Integer.MIN_VALUE);
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                float sc = score[idx];
                if (sc == Float.POSITIVE_INFINITY || sc > 0f) continue;
                int top = ytop[idx];
                // Never carve the sea floor: a channel continued out into the sea as a dark trench across the shallows.
                if (top < SEA_SURFACE_Y) continue;
                // Too steep for a stream to hold water: it would only show as scattered ribbons.
                if (steepAt(ytop, H, W, r, c)) { steepSkip[idx] = true; continue; }
                // Water never sits higher than the lowest ground beside the channel, otherwise it
                // would need an embankment (a ridge along the stream) to stay in place.
                int rad = Math.min(8, (int) Math.ceil(halfWidthAt(zA[idx], channelScale)) + 1);
                // "Beside" means across the channel: ground in the same cross-section (nearest centre-line points within a
                // block and a half, as in the one-level pass below). Counting the ground up and down the channel too put
                // the water of a river running down a steep slope at the level of the ground a few blocks downstream:
                // 5-13 blocks below its own banks, a gorge of stepped pools down the mountainside (v30, Calvin's
                // X -73622 Z 4091). Near the sea every direction still counts, so river mouths stay level with the sea.
                // Dig (Dec 20): the water also drops to the lowest ground across the whole bank zone (score < BANK, the
                // channel's half width + 4 blocks), at most DIG_MAX blocks below the old level. With only the channel's
                // width + 1 counted, ground a few blocks out that was lower than the river's edge left the river on a
                // lip of its own, with banks stepping down away from it (Calvin, Dec 20: rivers in deserts built up
                // banks that staircase up to them; he'd rather a river dig into the terrain). The bank pass below then
                // cuts the higher columns between down to a slope from the new water level.
                int digRad = Math.min(12, rad + (int) BANK);
                int low = top, lowAcross = top, lowDig = top, seaLow = Integer.MAX_VALUE;
                for (int rr = Math.max(0, r - digRad); rr <= Math.min(H - 1, r + digRad); rr++) {
                    for (int cc = Math.max(0, c - digRad); cc <= Math.min(W - 1, c + digRad); cc++) {
                        // The ground of a lake's basin is not a bank: counting it cut a stream down to the lake floor where
                        // it meets the lake, several blocks below the lake's water.
                        int j = rr * W + cc;
                        if (lakes.contains(i1 + rr, j1 + cc)) continue;
                        int yt = ytop[j];
                        boolean inner = Math.abs(rr - r) <= rad && Math.abs(cc - c) <= rad;
                        if (inner) {
                            if (yt < low) low = yt;
                            if (yt < SEA_SURFACE_Y && yt < seaLow) seaLow = yt;
                        }
                        if (score[j] == Float.POSITIVE_INFINITY || (yt >= lowAcross && yt >= lowDig)) continue;
                        float ddx = cpx[j] - cpx[idx], ddz = cpz[j] - cpz[idx];
                        if (ddx * ddx + ddz * ddz > 2.25f) continue;   // not this cross-section
                        if (inner && yt < lowAcross) lowAcross = yt;
                        if (yt < lowDig && yt >= SEA_SURFACE_Y) lowDig = yt;
                    }
                }
                if (seaLow != Integer.MAX_VALUE) bedFloor[idx] = seaLow - 1;
                else low = Math.min(lowAcross, Math.max(lowDig, lowAcross - DIG_MAX));
                // The water's top block is level with the lowest ground beside the channel, so the stream sits flush with its
                // banks. (The hydrology surface is a coarse estimate; letting the water sag below the ground with it left a
                // one-block bank along almost every stream.)
                // Near the coast the lowest ground can be the sea floor; river water never sits below the sea's surface
                // (Y 62), or a river mouth became a deep trench cut down to the sea floor.
                int waterTop = Math.max(low, Math.min(top, SEA_SURFACE_Y));
                int bed = Math.max(bedFloor[idx], waterTop - columnDepth(cA[idx], zA[idx], sc, wA[idx], channelScale));
                surfaceY[r][c] = (short) Math.min(top, bed);
                waterY[r][c] = (short) waterTop;
                chanWater[idx] = waterTop;
                any = true;
            }
        }

        // Bridge short gaps: a channel column skipped for steepness that sits between two stretches of water would
        // leave a hole in the stream. Join it to its neighbours at their lowest level, as long as the ground there is
        // at most 3 blocks above the water (the water placer can dig that much); a real drop is left as a gap.
        for (int pass = 0; pass < 3; pass++) {
            boolean grew = false;
            for (int r = 0; r < H; r++) {
                for (int c = 0; c < W; c++) {
                    int idx = r * W + c;
                    if (!steepSkip[idx] || chanWater[idx] != NOWATER) continue;
                    float sc = score[idx];
                    if (sc == Float.POSITIVE_INFINITY || sc > 0f) continue;
                    int top = ytop[idx];
                    if (top < SEA_SURFACE_Y) continue;
                    int minLvl = Integer.MAX_VALUE, count = 0;
                    for (int dr = -1; dr <= 1; dr++) {
                        for (int dc = -1; dc <= 1; dc++) {
                            if (dr == 0 && dc == 0) continue;
                            int rr = r + dr, cc = c + dc;
                            if (rr < 0 || cc < 0 || rr >= H || cc >= W) continue;
                            int cw = chanWater[rr * W + cc];
                            if (cw == NOWATER) continue;
                            count++;
                            if (cw < minLvl) minLvl = cw;
                        }
                    }
                    if (count < 2 || top - minLvl > 3) continue;
                    int bed = Math.max(bedFloor[idx], minLvl - columnDepth(cA[idx], zA[idx], sc, wA[idx], channelScale));
                    surfaceY[r][c] = (short) Math.min(top, bed);
                    waterY[r][c] = (short) minLvl;
                    chanWater[idx] = minLvl;
                    grew = true;
                    any = true;
                }
            }
            if (!grew) break;
        }

        // Pillars: a channel column skipped for steepness whose own cross-section holds water (the rest of the stream's width
        // flows past it) was left standing as a one-block stone pillar in the middle of a cascade (Calvin, Oct 27, X -2972
        // Z -2745). Give it the cross-section's water instead. A step across the whole channel (every column of the
        // cross-section skipped) is a real drop and is still left alone.
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                if (!steepSkip[idx] || chanWater[idx] != NOWATER) continue;
                float sc = score[idx];
                if (sc == Float.POSITIVE_INFINITY || sc > 0f) continue;
                int top = ytop[idx];
                if (top < SEA_SURFACE_Y) continue;
                int rad = Math.min(8, (int) Math.ceil(halfWidthAt(zA[idx], channelScale)) + 1);
                int lvl = Integer.MAX_VALUE, minTop = top;
                for (int rr = Math.max(0, r - rad); rr <= Math.min(H - 1, r + rad); rr++) {
                    for (int cc = Math.max(0, c - rad); cc <= Math.min(W - 1, c + rad); cc++) {
                        int j = rr * W + cc;
                        if (j == idx) continue;
                        float ddx = cpx[j] - cpx[idx], ddz = cpz[j] - cpz[idx];
                        if (ddx * ddx + ddz * ddz > 2.25f) continue;
                        if (steepSkip[j] && score[j] <= 0f) minTop = Math.min(minTop, ytop[j]);
                        if (steepSkip[j] || chanWater[j] == NOWATER) continue;
                        lvl = Math.min(lvl, chanWater[j]);
                    }
                }
                // A step across the whole channel (every column of its cross-section skipped, Calvin's Oct 27 waterfall
                // at X -58130 Z -16995): it used to stay dry rock, leaving stone pillars and dry ledges between the
                // pools above and below. Now the cross-section is cut level to its lowest column and holds water there,
                // so a steep reach is a staircase of level steps; Waterfalls wakes each step's lip, so the water pours
                // from one to the next as a cascade, and a tall step is a waterfall.
                if (lvl == Integer.MAX_VALUE) {
                    if (top - minTop > STEP_CUT_MAX) continue;
                    lvl = minTop;
                }
                if (lvl > top) continue;
                int bed = Math.max(bedFloor[idx], lvl - columnDepth(cA[idx], zA[idx], sc, wA[idx], channelScale));
                surfaceY[r][c] = (short) Math.min(top, bed);
                waterY[r][c] = (short) lvl;
                chanWater[idx] = lvl;
                any = true;
            }
        }

        // Neighbouring channel columns never differ by more than one block of water level. On rough ground the "lowest nearby
        // ground" rule jumps by several blocks between adjacent columns, which showed as broken, stepped water and gaps along
        // the stream. Higher columns are lowered to meet the lower ones (a 45-degree cone around any dip, never raised).
        // A column is lowered by at most 2 blocks: on a steep slope the cone otherwise cut a deep trench with walls down the
        // mountainside. Bigger steps stay as steps; they are marked to flow, so they show as small waterfalls.
        final int[] chanOrig = chanWater.clone();
        for (int pass = 0; pass < 40; pass++) {
            boolean changed = false;
            for (int r = 0; r < H; r++) {
                for (int c = 0; c < W; c++) {
                    int idx = r * W + c;
                    if (chanWater[idx] == NOWATER) continue;
                    int lim = chanWater[idx];
                    if (r > 0     && chanWater[idx - W] != NOWATER) lim = Math.min(lim, chanWater[idx - W] + 1);
                    if (r < H - 1 && chanWater[idx + W] != NOWATER) lim = Math.min(lim, chanWater[idx + W] + 1);
                    if (c > 0     && chanWater[idx - 1] != NOWATER) lim = Math.min(lim, chanWater[idx - 1] + 1);
                    if (c < W - 1 && chanWater[idx + 1] != NOWATER) lim = Math.min(lim, chanWater[idx + 1] + 1);
                    lim = Math.max(lim, chanOrig[idx] - 2);
                    if (lim < chanWater[idx]) {
                        chanWater[idx] = lim;
                        waterY[r][c] = (short) lim;
                        surfaceY[r][c] = (short) Math.min(ytop[idx], Math.max(bedFloor[idx], lim - columnDepth(cA[idx], zA[idx], score[idx], wA[idx], channelScale)));
                        changed = true;
                    }
                }
            }
            if (!changed) break;
        }

        // One water level across the channel (v25). Each column's level comes from the lowest ground near it, so where a
        // wide river's strip runs up a sloping bank (on the inside of a bend, say) the high side got its own, higher level:
        // a sheet of water stepping up the bank one block at a time, every step pouring down as a little waterfall. The
        // cross-section is the set of channel columns whose nearest centre-line points lie within a block and a half of
        // each other. A column more than a block above it is not river: it becomes bank, shaped below as a slope rising
        // from the water.
        // Rivers (wide and gentle) take the cross-section's lowest level: a column one block above it is lowered to it, so
        // the surface is flat from bank to bank (along the river a one-block step just moves up to a block and a half
        // upstream), and a column on ground more than 3 blocks above the water becomes bank too. Streams keep their own levels (lowering them left the water a block below the banks) and only shed
        // columns more than a block above their centre.
        {
            boolean[] dropped = new boolean[n];
            int[] lowerTo = new int[n];
            Arrays.fill(lowerTo, NOWATER);
            int dropCount = 0;
            for (int r = 0; r < H; r++) {
                for (int c = 0; c < W; c++) {
                    int idx = r * W + c;
                    if (chanWater[idx] == NOWATER) continue;
                    int rr0 = (int) Math.ceil(halfWidthAt(zA[idx], channelScale)) + 1;
                    int ref = chanWater[idx], min = chanWater[idx], minTop = ytop[idx];
                    float best = score[idx];
                    for (int rr = Math.max(0, r - 2 * rr0); rr <= Math.min(H - 1, r + 2 * rr0); rr++) {
                        for (int cc = Math.max(0, c - 2 * rr0); cc <= Math.min(W - 1, c + 2 * rr0); cc++) {
                            int j = rr * W + cc;
                            if (chanWater[j] == NOWATER) continue;
                            float ddx = cpx[j] - cpx[idx], ddz = cpz[j] - cpz[idx];
                            float d2 = ddx * ddx + ddz * ddz;
                            if (d2 > 2.25f) continue;
                            // The cross-section reaches up to a block and a half along the channel too; on a steep reach
                            // the water there is legitimately lower by the slope. Allow STEEP_ALLOW blocks per block of
                            // that offset, so a cascade's columns are not mistaken for bank above the water (Calvin, Nov 1,
                            // X -25542 Z 48855: dry ribs and pillars across a steep stream). Across a bend the offset is
                            // ~0, so a strip climbing the bank is still dropped as before.
                            int allow = (int) Math.floor(STEEP_ALLOW * Math.sqrt(d2));
                            if (chanWater[j] + allow < min) min = chanWater[j] + allow;
                            if (ytop[j] + allow < minTop) minTop = ytop[j] + allow;
                            if (score[j] < best) { best = score[j]; ref = chanWater[j] + allow; }
                        }
                    }
                    if (cA[idx] >= RiverMap.RIVER) {
                        // Ground more than 3 above the water is hillside, not river bed (it was cut down into a trench with a
                        // dirt wall at the edge), unless the whole cross-section is that high: a ridge the river cuts through.
                        boolean hillside = ytop[idx] > min + 3 && minTop <= min + 3;
                        if (chanWater[idx] > min + 1 || hillside) { dropped[idx] = true; dropCount++; }
                        else if (chanWater[idx] > min) lowerTo[idx] = min;
                    } else if (chanWater[idx] > ref + 1) { dropped[idx] = true; dropCount++; }
                }
            }
            for (int idx = 0; idx < n; idx++) {
                if (lowerTo[idx] == NOWATER || dropped[idx]) continue;
                int r = idx / W, c = idx % W;
                chanWater[idx] = lowerTo[idx];
                waterY[r][c] = (short) lowerTo[idx];
                surfaceY[r][c] = (short) Math.min(ytop[idx], Math.max(bedFloor[idx], lowerTo[idx] - columnDepth(cA[idx], zA[idx], score[idx], wA[idx], channelScale)));
            }
            if (dropCount > 0) {
                // Distance (in blocks) from the remaining water, used as the dropped columns' bank score.
                int[] dq = new int[n];
                int[] dd = new int[n];
                Arrays.fill(dd, -1);
                int dh = 0, dt = 0;
                for (int idx = 0; idx < n; idx++) {
                    if (dropped[idx]) {
                        int r = idx / W, c = idx % W;
                        chanWater[idx] = NOWATER;
                        chanOrig[idx] = NOWATER;
                        waterY[r][c] = NONE;
                        surfaceY[r][c] = NONE;
                    }
                }
                // Bank columns measure their distance from the water that is left, not from the channel's old edge (the old
                // bank beyond a dropped strip was otherwise cut as if the water were right beside it: a dip behind the bank).
                for (int idx = 0; idx < n; idx++) if (chanWater[idx] != NOWATER) { dd[idx] = 0; dq[dt++] = idx; }
                while (dh < dt) {
                    int idx = dq[dh++];
                    if (dd[idx] > BANK) continue;
                    int r = idx / W, c = idx % W;
                    int[] nb = { r > 0 ? idx - W : -1, r < H - 1 ? idx + W : -1, c > 0 ? idx - 1 : -1, c < W - 1 ? idx + 1 : -1 };
                    for (int j : nb) {
                        if (j < 0 || dd[j] >= 0 || chanWater[j] != NOWATER) continue;
                        dd[j] = dd[idx] + 1;
                        dq[dt++] = j;
                    }
                }
                for (int idx = 0; idx < n; idx++) {
                    float far = dd[idx] > 0 ? dd[idx] : BANK + 1;
                    if (dropped[idx]) score[idx] = far;
                    else if (score[idx] > 0f && score[idx] != Float.POSITIVE_INFINITY) score[idx] = Math.max(score[idx], far);
                }
            }
        }

        // The old 4-neighbour dilation reached a column exactly when it had channel
        // water within bankReach Manhattan steps. The average already visits the whole
        // square. Test reach in that scan, in the original summation order. Each reachable
        // column has at least one weight >= exp(-25/12.5), so the fallback was unreachable.
        final int bankReach = (int) Math.ceil(BANK) + 1;
        final float inv2s2 = 1f / (2f * 2.5f * 2.5f);
        float[] weights = new float[2 * bankReach * bankReach + 1];
        for (int d = 0; d < weights.length; d++) weights[d] = (float) Math.exp(-d * inv2s2);
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                float sc = score[idx];
                if (sc == Float.POSITIVE_INFINITY || sc <= 0f) continue;
                int top = ytop[idx];
                if (top < 60) continue;
                float acc = 0f, wsum = 0f;
                boolean reached = false;
                for (int rr = Math.max(0, r - bankReach); rr <= Math.min(H - 1, r + bankReach); rr++) {
                    for (int cc = Math.max(0, c - bankReach); cc <= Math.min(W - 1, c + bankReach); cc++) {
                        int cw = chanWater[rr * W + cc];
                        if (cw == NOWATER) continue;
                        int dr = rr - r, dc = cc - c;
                        if (Math.abs(dr) + Math.abs(dc) <= bankReach) reached = true;
                        float weight = weights[dr * dr + dc * dc];
                        acc += weight * cw;
                        wsum += weight;
                    }
                }
                if (!reached) continue;
                // The bank is a 1:1 ramp up from the water's edge, cut only where the ground is higher than the ramp, and never
                // deeper than a cap that shrinks by one block per block of distance. Each column is therefore at most one block
                // below its outer neighbour: a continuous slope. (Blending with a smooth weight and rounding put every rounding
                // step on a straight line parallel to the stream, which showed as a long diagonal strip.)
                sc = Math.max(0f, sc + (valueNoise(j1 + c, i1 + r) - 0.5f) * 1.2f);
                float ramp = (acc / wsum) + Math.max(0f, sc - 1f) * SLOPE;   // flush with the water for the first block, then 1:1
                int rampI = Math.round(ramp);
                // Never cut a bank below the water right beside it, or the water would have nothing to hold it.
                for (int dr = -1; dr <= 1; dr++) {
                    for (int dc = -1; dc <= 1; dc++) {
                        int rr = r + dr, cc = c + dc;
                        if (rr < 0 || cc < 0 || rr >= H || cc >= W) continue;
                        int cw = chanWater[rr * W + cc];
                        if (cw != NOWATER && cw > rampI) rampI = cw;
                    }
                }
                int cap = (int) Math.floor(Math.max(0f, BANK - sc));
                if (top > rampI && cap > 0) {   // low banks are left alone: no embankments along streams
                    int newTop = Math.max(rampI, top - cap);
                    if (newTop < top) {
                        surfaceY[r][c] = (short) newTop;
                        any = true;
                    }
                }
            }
        }

        // Host lakes and wetlands remain owned by the host. The donor lake masks above
        // still participate in watershed routing and river inlets/outlets.
        if (!any) return null;

        // Biomes are left untouched so banks and beds keep the surface of the biome they are in.
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                if (waterY[r][c] == NONE) {
                    tile.downstreamX[r][c] = 0;
                    tile.downstreamZ[r][c] = 0;
                }
            }
        }
        return tile;
    }
}
