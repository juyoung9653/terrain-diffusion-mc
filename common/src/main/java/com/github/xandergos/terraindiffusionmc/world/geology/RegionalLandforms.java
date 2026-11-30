package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.ArrayList;
import java.util.List;

/** Finite, absolute-coordinate shapes. Every intersecting chunk reconstructs the same owner. */
public final class RegionalLandforms {
    public interface Terrain {
        int ground(int x, int z);
        boolean oceanWater(int x, int z);
    }

    enum Kind { MOUNTAIN, PASSAGE, SEA_CAVE, SEA_ARCH }
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
    private final long seed;
    private final int scale, sea;
    private final GeologyModel geology;

    public RegionalLandforms(long seed, int scale, int sea, int profile) {
        this.seed = seed;
        this.scale = scale;
        this.sea = sea;
        geology = new GeologyModel(seed, -64, scale, profile);
    }

    public List<Shape> shapes(Terrain terrain, int x0, int z0, boolean highland, boolean coast) {
        List<Shape> shapes = new ArrayList<>(3);
        if (highland) {
            int spacing = 104 + 22 * scale;
            for (int cz = Math.floorDiv(z0 - 45, spacing); cz <= Math.floorDiv(z0 + 60, spacing); cz++)
                for (int cx = Math.floorDiv(x0 - 45, spacing); cx <= Math.floorDiv(x0 + 60, spacing); cx++) {
                    long owner = hash(seed ^ 0x58D391A7L, cx, 0, cz);
                    if (fraction(owner) < .32) continue;
                    int x = center(cx, spacing, mix(owner)), z = center(cz, spacing, mix(~owner));
                    int length = 17 + scale + (int) (11 * fraction(mix(owner ^ 29)));
                    if (!intersects(x, z, length + 5, x0, z0)) continue;
                    int surface = terrain.ground(x, z);
                    if (surface < sea + 50 + 8 * scale) continue;
                    int y = surface - 16 - 2 * scale - (int) (14 * fraction(mix(owner ^ 44)));
                    var rock = geology.riverContext(x / (double) scale, (y - sea) / (double) scale, z / (double) scale);
                    boolean passage = (rock.rock() == GeologyModel.ROCK_CALCITE || rock.fracture() > .52)
                            && fraction(mix(owner ^ 331)) < .72;
                    double angle = passage ? rock.faultBearing() : fraction(mix(owner ^ 85)) * Math.PI;
                    shapes.add(new Shape(passage ? Kind.PASSAGE : Kind.MOUNTAIN, owner, x, y, z,
                            Math.cos(angle), Math.sin(angle), length, 7 + scale, 5 + scale, 8 + scale));
                }
        }
        if (coast) {
            int spacing = 60 + 4 * scale;
            for (int cz = Math.floorDiv(z0 - 33, spacing); cz <= Math.floorDiv(z0 + 48, spacing); cz++)
                for (int cx = Math.floorDiv(x0 - 33, spacing); cx <= Math.floorDiv(x0 + 48, spacing); cx++) {
                    long owner = hash(seed ^ 0xB37C109DL, cx, 0, cz);
                    if (fraction(owner) < .32) continue;
                    int x = center(cx, spacing, mix(owner)), z = center(cz, spacing, mix(~owner));
                    if (!intersects(x, z, 33, x0, z0)) continue;
                    Shape shore = shore(terrain, x, z, owner);
                    if (shore != null && intersects(shore.x, shore.z, shore.length + 2, x0, z0)) shapes.add(shore);
                }
        }
        return shapes;
    }

    private Shape shore(Terrain terrain, int x, int z, long owner) {
        int mouthDistance = 10 + Math.min(3, scale);
        int dir = (int) (fraction(mix(owner ^ 78)) * 4);
        for (var probe : SHORE_OFFSETS) {
            int ax = x + probe[0], az = z + probe[1];
            int h = terrain.ground(ax, az);
            if (h < sea + 9 || h > sea + 50) continue;
            for (int offset = 0; offset < 4; offset++) {
                int dx = DIRECTIONS[(dir + offset) & 3][0], dz = DIRECTIONS[(dir + offset) & 3][1];
                int mx = ax + dx * mouthDistance, mz = az + dz * mouthDistance;
                if (terrain.ground(mx, mz) >= sea - 1) continue;
                int radius = 3 + Math.min(2, scale);
                if (terrain.ground(ax - dz * (radius + 2), az + dx * (radius + 2)) < sea + 6
                        || terrain.ground(ax + dz * (radius + 2), az - dx * (radius + 2)) < sea + 6
                        || !terrain.oceanWater(mx, mz)) continue;
                int backX = ax - dx * mouthDistance, backZ = az - dz * mouthDistance;
                int behind = terrain.ground(backX, backZ);
                boolean through = behind < sea - 1 && terrain.oceanWater(backX, backZ);
                if (!through && behind < sea + 9) continue;
                return new Shape(through ? Kind.SEA_ARCH : Kind.SEA_CAVE, owner, ax, sea + 2, az,
                        dx, dz, mouthDistance + 1, radius, 3 + Math.min(1, scale), 4);
            }
        }
        return null;
    }

    private static final int[][] SHORE_OFFSETS = {{0, 0}, {-9, 0}, {0, 9}, {9, 0}, {0, -9},
            {-17, 0}, {0, 17}, {17, 0}, {0, -17}, {-12, -12}, {-12, 12}, {12, 12}, {12, -12}};

    public record Shape(Kind kind, long owner, int x, int y, int z, double dx, double dz,
                        int length, int width, int height, int roof) {
        public boolean marine() { return kind == Kind.SEA_CAVE || kind == Kind.SEA_ARCH; }

        public boolean contains(int wx, int wy, int wz, int ground) {
            double a = (wx - x) * dx + (wz - z) * dz;
            double b = (wz - z) * dx - (wx - x) * dz;
            double v = wy - y;
            if (Math.abs(a) >= length || Math.abs(b) >= width + 3 || Math.abs(v) >= height + 2) return false;
            if (marine()) {
                // The mouth follows the descending rock face. Four roof blocks remain on
                // its inland/bridge core, while the open-air end can meet the waterline.
                if (wy < y - 2 || wy > ground || ground >= y + 68
                        || ((Math.abs(a) < 3 || ground >= y + height + roof) && wy > ground - roof)) return false;
                double bend = kind == Kind.SEA_CAVE ? 1.3 * Math.sin(a * .20) : .55 * Math.sin(a * .26);
                double radius = kind == Kind.SEA_CAVE ? width * Math.clamp((a + length) / 7, 0, 1) : width;
                if (radius < .5) return false;
                return squared((b - bend) / radius) + squared(v / (height + .5)) < 1;
            }
            if (wy > ground - roof || Math.abs(v) > height + 1) return false;
            double vertical = squared(v / height);
            double shape;
            if (kind == Kind.PASSAGE) {
                double room = squared((Math.abs(a) - .59 * length) / (.39 * length)) + squared(b / width) + vertical;
                double curve = b - 1.8 * Math.sin(a / length * Math.PI);
                double tunnel = Math.abs(a) < .65 * length
                        ? squared(curve / (.43 * width)) + squared(v / (.46 * height)) : 2;
                shape = Math.min(room, tunnel);
            } else shape = squared(a / length) + squared(b / width) + vertical;
            if (shape < .78 || shape > 1.22) return shape < .78;
            return shape < 1 + .22 * noise3(owner, wx, wy, wz, 7);
        }
    }

    /** Return the natural cliff band for this elevation (0 is an unpainted layer). */
    public int band(int x, int y, int z) {
        double phase = noise2(seed ^ 0x47AB92L, x, z, 80 * scale) * (3 + scale);
        int layer = Math.floorMod((int) Math.floor((y + phase) / (2 + Math.min(scale, 3))), 9);
        return switch (layer) { case 2, 3 -> 1; case 6 -> 2; default -> 0; };
    }

    public boolean talus(int x, int z, int uphill, int downhill) {
        return uphill >= 5 && downhill <= uphill + 2 && downhill <= 5
                && noise2(seed ^ 0x5CCE31L, x, z, 13 + 2 * scale) > .17;
    }

    private static boolean intersects(int x, int z, int radius, int x0, int z0) {
        return x + radius >= x0 && z + radius >= z0 && x - radius <= x0 + 15 && z - radius <= z0 + 15;
    }

    private static int center(int cell, int spacing, long h) {
        return cell * spacing + (int) (spacing * (.30 + .40 * fraction(h)));
    }

    private static double noise2(long s, int x, int z, int grid) {
        int cx = Math.floorDiv(x, grid), cz = Math.floorDiv(z, grid);
        double tx = ease(Math.floorMod(x, grid) / (double) grid), tz = ease(Math.floorMod(z, grid) / (double) grid);
        return plane(s, cx, 0, cz, tx, tz);
    }

    private static double noise3(long s, int x, int y, int z, int grid) {
        int cx = Math.floorDiv(x, grid), cy = Math.floorDiv(y, grid), cz = Math.floorDiv(z, grid);
        double tx = ease(Math.floorMod(x, grid) / (double) grid), tz = ease(Math.floorMod(z, grid) / (double) grid);
        return lerp(plane(s, cx, cy, cz, tx, tz), plane(s, cx, cy + 1, cz, tx, tz),
                ease(Math.floorMod(y, grid) / (double) grid));
    }

    private static double plane(long s, int x, int y, int z, double tx, double tz) {
        double a = lerp(fraction(hash(s, x, y, z)), fraction(hash(s, x + 1, y, z)), tx);
        double b = lerp(fraction(hash(s, x, y, z + 1)), fraction(hash(s, x + 1, y, z + 1)), tx);
        return lerp(a, b, tz) * 2 - 1;
    }

    private static long hash(long s, int x, int y, int z) {
        return mix(s ^ x * 0x9E3779B97F4A7C15L ^ y * 0xBF58476D1CE4E5B9L ^ z * 0x94D049BB133111EBL);
    }
    private static long mix(long s) {
        s = (s ^ (s >>> 30)) * 0xBF58476D1CE4E5B9L;
        s = (s ^ (s >>> 27)) * 0x94D049BB133111EBL;
        return s ^ (s >>> 31);
    }
    private static double fraction(long h) { return (h >>> 11) * 0x1.0p-53; }
    private static double ease(double t) { return t * t * (3 - 2 * t); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double squared(double d) { return d * d; }
}
