package com.github.xandergos.terraindiffusionmc.client.horizon;

import java.util.ArrayList;
import java.util.List;

/** CPU-only snapshots in absolute block coordinates. A completed mesh holds no world references. */
public final class HorizonMesh {
    public static final int RANGE = 1536, RAYS = 720;
    public record Sample(int y, float trees, float temperature, boolean water, float snow) {
        public Sample(int y, float trees, float temperature, boolean water) {
            this(y, trees, temperature, water, temperature < -1 ? 1 : 0);
        }
        public Sample(int y, float trees, float temperature) { this(y, trees, temperature, y <= 63); }
    }
    public record Options(boolean trees, boolean buildings, boolean reduced) {}
    @FunctionalInterface public interface Terrain { Sample at(int x, int z); }
    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}
    public record Cell(int x, int z, int size, int nw, int sw, int se, int ne, int color) {}
    public record Shape(int x, int z, int y, int width, int depth, int height, boolean tree, int color) {}
    public record Ray(int surface, int color, int crown, int crownColor) {}
    private final Ray[] skyline = new Ray[RAYS];
    private final List<Cell> cells;
    private final List<Shape> shapes;
    public final int x, y, z, inner;

    private HorizonMesh(int x, int y, int z, int inner, List<Cell> cells, List<Shape> shapes) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.inner = inner;
        this.cells = List.copyOf(cells);
        this.shapes = List.copyOf(shapes);
        for (Cell c : cells) {
            int top = (c.nw + c.ne + c.sw + c.se) / 4;
            project(c.x + c.size / 2, c.z + c.size / 2, c.size, top, c.color, false);
        }
        for (Shape s : shapes) project(s.x, s.z, s.width, s.y + s.height,
                s.tree ? 0xff426b56 : 0xffbf865b, true);
    }

    public List<Cell> cells() { return cells; }
    public List<Shape> shapes() { return shapes; }
    public Ray ray(int index) { return skyline[Math.floorMod(index, RAYS)]; }

    private void project(int px, int pz, int size, int height, int color, boolean detail) {
        double distance = Math.hypot(px - x, pz - z);
        double yaw = Math.atan2(x - px, pz - z);
        int center = (int)Math.round(yaw * RAYS / (2 * Math.PI));
        double span = Math.atan2(size * .5, distance) * RAYS / (2 * Math.PI);
        int rise = (int)Math.round(Math.atan2(height - y, distance) * 110);
        for (int i = center - (int)span; i <= center + (int)span; i++) {
            int slot = Math.floorMod(i, RAYS);
            Ray prior = skyline[slot];
            if (!detail) {
                if (prior == null || rise > prior.surface) skyline[slot] = new Ray(rise, color, rise, color);
            } else if (prior != null && rise > prior.crown)
                skyline[slot] = new Ray(prior.surface, prior.color, rise, color);
        }
    }

    /** Excludes the complete square of the client view including its extra chunk-cache margin. */
    public static boolean outside(double eyeX, double eyeZ, int radius, int x, int z, int size) {
        return x >= eyeX + radius || x + size <= eyeX - radius || z >= eyeZ + radius || z + size <= eyeZ - radius;
    }

    private static int spacing(int dx, int dz, boolean reduced) {
        int d = Math.max(Math.abs(dx), Math.abs(dz));
        return reduced ? (d < 640 ? 32 : 64) : d < 704 ? 16 : d < 1088 ? 32 : 64;
    }

    // Snap only intermediate vertices on a shared edge to the coarser neighbour's line.
    private static int height(Terrain terrain, Sample sample, int x, int z, int eyeX, int eyeZ, boolean reduced) {
        int actual = Math.max(sample.y, 63);
        boolean vertical = (x & 63) == 0, horizontal = (z & 63) == 0;
        if (vertical == horizontal) return actual;
        int dx = (x & ~63) + 32 - eyeX, dz = (z & ~63) + 32 - eyeZ;
        int step = Math.max(spacing(dx, dz, reduced),
                spacing(vertical ? dx - 64 : dx, horizontal ? dz - 64 : dz, reduced));
        int offset = Math.floorMod(vertical ? z : x, step);
        if (offset == 0) return actual;
        Sample a = vertical ? terrain.at(x, z - offset) : terrain.at(x - offset, z);
        Sample b = vertical ? terrain.at(x, z - offset + step) : terrain.at(x - offset + step, z);
        if (a == null || b == null) return actual;
        return Math.round((Math.max(a.y, 63) * (step - offset) + Math.max(b.y, 63) * offset) / (float)step);
    }

    public static HorizonMesh build(int eyeX, int eyeY, int eyeZ, int inner, long seed, Terrain terrain,
                                    Iterable<Bounds> starts) {
        return build(eyeX, eyeY, eyeZ, inner, seed, terrain, starts, new Options(true, true, false));
    }

    public static HorizonMesh build(int eyeX, int eyeY, int eyeZ, int inner, long seed, Terrain terrain,
                                    Iterable<Bounds> starts, Options options) {
        var cells = new ArrayList<Cell>();
        var shapes = new ArrayList<Shape>();
        int x0 = Math.floorDiv(eyeX, 64) * 64, z0 = Math.floorDiv(eyeZ, 64) * 64;
        for (int bz = z0 - RANGE; bz <= z0 + RANGE; bz += 64) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            for (int bx = x0 - RANGE; bx <= x0 + RANGE; bx += 64) {
                int distance = Math.max(Math.abs(bx + 32 - eyeX), Math.abs(bz + 32 - eyeZ));
                if (distance > RANGE || distance + 32 <= inner) continue;
                int step = spacing(bx + 32 - eyeX, bz + 32 - eyeZ, options.reduced);
                for (int z = bz; z < bz + 64; z += step) for (int x = bx; x < bx + 64; x += step) {
                    if (!outside(eyeX, eyeZ, inner, x, z, step)) continue;
                    Sample nw = terrain.at(x, z);
                    if (nw == null) continue;
                    Sample sw = terrain.at(x, z + step), se = terrain.at(x + step, z + step), ne = terrain.at(x + step, z);
                    if (sw == null || se == null || ne == null) continue;
                    int cx = x + step / 2, cz = z + step / 2;
                    Sample center = terrain.at(cx, cz);
                    if (center == null) continue;
                    int c = color(center, distance, (nw.y + sw.y - se.y - ne.y) / (double)step);
                    var cell = new Cell(x, z, step, height(terrain, nw, x, z, eyeX, eyeZ, options.reduced),
                            height(terrain, sw, x, z + step, eyeX, eyeZ, options.reduced),
                            height(terrain, se, x + step, z + step, eyeX, eyeZ, options.reduced),
                            height(terrain, ne, x + step, z, eyeX, eyeZ, options.reduced), c);
                    cells.add(cell);
                    if (!options.trees || center.water || center.trees <= .15f || step > 32) continue;
                    long h = seed ^ x * 0x9E3779B97F4A7C15L ^ z * 0xD6E8FEB86659FD93L;
                    h = (h ^ h >>> 29) * 0x94D049BB133111EBL;
                    if ((h >>> 40) * 0x1.0p-24 < center.trees * .86) {
                        int base = (cell.nw + cell.se) / 2;
                        if (Math.abs(cell.nw - cell.se) > step || Math.abs(cell.ne - cell.sw) > step) continue;
                        int span = step / 2 + (int)(h & 3);
                        boolean boreal = center.temperature < 4;
                        shapes.add(new Shape(cx, cz, base, span, span, (boreal ? 8 : 6) + (int)(h >> 4 & 3),
                                true, boreal ? 0xff3c5548 : (h & 8) == 0 ? 0xff486139 : 0xff536f42));
                    }
                }
            }
        }
        // Reserve only verified building footprints; a tree stand must never protrude through a roof.
        int maskRadius = RANGE + 64, maskSide = 2 * maskRadius / 8 + 1, canopyRadius = 10;
        var occupied = new java.util.BitSet();
        if (options.buildings) for (Bounds box : starts) {
            int x = box.minX + (box.maxX - box.minX) / 2, z = box.minZ + (box.maxZ - box.minZ) / 2;
            int width = box.maxX - box.minX + 1, depth = box.maxZ - box.minZ + 1;
            // A settlement's entire reservation is not a building. Only its known pieces qualify.
            if (width < 4 || depth < 4 || width > 64 || depth > 64 || box.maxY - box.minY < 4
                    || !outside(eyeX, eyeZ, inner, box.minX, box.minZ, Math.max(width, depth))
                    || Math.max(Math.abs(x - eyeX), Math.abs(z - eyeZ)) > RANGE) continue;
            Sample sample = terrain.at(x, z);
            if (sample == null || sample.water || box.maxY < sample.y + 3 || box.minY > sample.y + 8) continue;
            shapes.add(new Shape(x, z, sample.y, width, depth, Math.min(64, box.maxY - sample.y + 1),
                    false, 0xffaa9278));
            int col0 = (box.minX - eyeX + maskRadius - canopyRadius) / 8;
            int col1 = (box.maxX - eyeX + maskRadius + canopyRadius) / 8;
            int row0 = (box.minZ - eyeZ + maskRadius - canopyRadius) / 8;
            int row1 = (box.maxZ - eyeZ + maskRadius + canopyRadius) / 8;
            for (int row = row0; row <= row1; row++) occupied.set(row*maskSide + col0, row*maskSide + col1 + 1);
        }
        if (!occupied.isEmpty()) shapes.removeIf(s -> s.tree && occupied.get(
                ((s.z-eyeZ+maskRadius)/8)*maskSide + (s.x-eyeX+maskRadius)/8));
        return new HorizonMesh(eyeX, eyeY, eyeZ, inner, cells, shapes);
    }

    private static int color(Sample point, int distance, double slope) {
        int base = point.water ? 0x416883
                : point.trees > .5 ? 0x456e59 : point.trees > .15 ? 0x83915d : 0x9d9479;
        double snow = point.water ? 0 : point.snow;
        double light = Math.clamp(1 + .18 * slope, .73, 1.14);
        double haze = .10 * distance / RANGE; // The active sky shader handles most of the distance fog.
        int out = 0xff000000;
        for (int bits = 0; bits <= 16; bits += 8) {
            double ground = (base >> bits) & 255;
            double channel = (ground + (((0xd5dfdf >> bits) & 255) - ground) * snow) * light;
            out |= (int)Math.min(255, channel + (((0xacc4d4 >> bits) & 255) - channel) * haze) << bits;
        }
        return out;
    }
}
