package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

/** Current only. Beds, wet extents and D8 directions belong to the Orogeny carver. */
final class SurfaceRiverHydraulics {
    private SurfaceRiverHydraulics() { }

    // The tile contains 32 blocks of halo. Never sample outside it or treat its edge as a mouth.
    private static final int LOOKAHEAD = 24;
    private static final double SLACK = 2.0 / 127;
    private static final double DIAGONAL = Math.sqrt(2);

    static double speed(OrogenyWaterTile tile, int x, int z, int depth, int scale) {
        if (scale < 1 || depth <= 0 || !routed(tile, x, z)) return 0;
        double width = tile.channelWidth[z][x];
        double offset = tile.channelOffset[z][x];
        if (width == 0) {
            // Interpolated connectors can lack a winning capsule. Measure a bounded
            // normal through the wet raster rather than consulting another generator.
            int nx = -tile.downstreamZ[z][x], nz = tile.downstreamX[z][x];
            int left = side(tile, x, z, nx, nz), right = side(tile, x, z, -nx, -nz);
            width = (1 + left + right) * Math.hypot(nx, nz);
            offset = (double) Math.abs(left - right) / (1 + left + right);
        }
        boolean mouth = tile.nearMouth[z][x];
        double reach = mouth ? 22 : Math.clamp(1.5 * width, 3., LOOKAHEAD);
        double gradeLength = Math.clamp(8. * scale, 12., LOOKAHEAD);
        double distance = 0, grade = 0, mix = 0;
        int water = tile.waterY[z][x];
        int cx = x, cz = z;
        for (int i = 0; i < LOOKAHEAD && distance < Math.max(gradeLength, reach); i++) {
            int dx = tile.downstreamX[cz][cx], dz = tile.downstreamZ[cz][cx];
            int px = cx + dx, pz = cz + dz;
            if (!inside(tile, px, pz)) break;
            if (!routed(tile, px, pz)) {
                // A routed ocean outlet, lake inlet or inland terminus settles
                // into slack water; a plan boundary alone cannot cause slowing.
                double t = Math.clamp(1 - distance / reach, 0., 1.);
                mix = t * t * (3 - 2 * t);
                break;
            }
            cx = px;
            cz = pz;
            boolean measure = distance < gradeLength;
            distance += dx != 0 && dz != 0 ? DIAGONAL : 1;
            // Smooth integer water steps over the D8 path, counting diagonal distance.
            if (measure)
                grade = Math.max(0, water - tile.waterY[cz][cx]) / distance;
        }
        return speed(grade, depth, width, scale, offset, mix);
    }

    /** V5 conveyance without invented bend, riffle or confinement data. The
     * real water column caps nominal depth, especially at shallow margins. */
    static double speed(double slope, int depth, double width, int scale, double offset, double mix) {
        if (depth < 1 || scale < 1 || !(width > 0) || !Double.isFinite(width)
                || slope < 0 || !Double.isFinite(slope) || !Double.isFinite(offset)
                || !Double.isFinite(mix)) return 0;
        double edge = Math.min(1, Math.abs(offset));
        int nominal = Math.clamp(Math.round((1.65 + width * .10 + Math.min(1., 5 * slope))
                * (1 - edge * edge)), 1, 5 + scale);
        double d = Math.min(12, (double) Math.min(depth, nominal) / scale);
        double w = Math.min(256, width / scale);
        double radius = w * d / (w + 2 * d);
        double speed = .16 + 1.35 * Math.cbrt(radius * radius) * Math.sqrt(slope);
        speed = Math.min(.95, speed * (1 - .30 * edge * edge));
        return speed + (SLACK - speed) * Math.clamp(mix, 0., 1.);
    }

    private static int side(OrogenyWaterTile tile, int x, int z, int dx, int dz) {
        int length = 0;
        while (length < LOOKAHEAD && routed(tile, x += dx, z += dz)) length++;
        return length;
    }

    private static boolean inside(OrogenyWaterTile tile, int x, int z) {
        return x >= 0 && z >= 0 && x < tile.width && z < tile.height;
    }

    private static boolean routed(OrogenyWaterTile tile, int x, int z) {
        return inside(tile, x, z) && !tile.isLake[z][x] && tile.waterY[z][x] != OrogenyWaterTile.NONE
                && tile.waterY[z][x] > tile.surfaceY[z][x]
                && tile.surfaceY[z][x] != OrogenyWaterTile.NONE
                && (tile.downstreamX[z][x] != 0 || tile.downstreamZ[z][x] != 0);
    }
}
