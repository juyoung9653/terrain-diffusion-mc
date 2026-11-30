package com.github.xandergos.terraindiffusionmc.compat.streams;

/** A short channel-normal transect through an existing, nearly level pond margin. */
final class MarshBankContact {
    /** Enough approach to break a ruler-straight lowland mouth, never a shore run. */
    static final int MAX_MOUTH_COLUMNS = 8;
    @FunctionalInterface interface Levels { int level(int x, int z); } // exclusive
    record Contact(int surface, int distance) {}
    record Mouth(int surface, int distance) {
        /**
         * Keep a small, finite fan: its outside edge moves out by one cell at
         * a time as it reaches the sheet, instead of extending a parallel
         * channel all along the shore.
         */
        double lateralAllowance() { return .90 + .25 * (MAX_MOUTH_COLUMNS - distance); }
        /** A monotonic grade from the native arm down to the receiving sheet. */
        int wedgeSurface(int nativeSurface) {
            int drop = Math.max(0, nativeSurface - surface);
            return surface + Math.round(drop * distance / (float) MAX_MOUTH_COLUMNS);
        }
    }

    private MarshBankContact() {}

    static Contact find(int x, int z, int ground, int surface, double width,
                        double flowX, double flowZ, Levels wet) {
        double norm = Math.hypot(flowX, flowZ);
        if (!(norm > 1.e-6) || !(width > 0 && width <= 2.5)
                || ground < surface || ground > surface + 5) return null;
        double nx = -flowZ / norm, nz = flowX / norm;
        int extent = (int) Math.ceil(width) + 3;
        Contact found = null;
        for (int side = -1; side <= 1; side += 2) {
            for (int d = 1; d <= extent; d++) {
                int px = x + (int) Math.round(side * d * nx);
                int pz = z + (int) Math.round(side * d * nz);
                int level = wet.level(px, pz);
                if (level <= 0) continue;
                // Stop at the first water, even if incompatible: do not look
                // across a perched pool for a more convenient plane behind it.
                int water = level - 1;
                if (water < 63 || water < surface || water > surface + 3
                        || ground < water || ground > water + 2) return null;
                int sx = (int) Math.round(side * nx), sz = (int) Math.round(side * nz);
                // Two more samples have to belong to this sheet of water:
                // inland of the edge, and along it. A single wet cell/tip is
                // not evidence for a pond running alongside the corridor.
                if (wet.level(px + sx, pz + sz) != level
                        || (wet.level(px + sx - sz, pz + sz + sx) != level
                        && wet.level(px + sx + sz, pz + sz - sx) != level)) break;
                if (found != null && found.surface != water) return null;
                if (found == null || d < found.distance) found = new Contact(water, d);
                break;
            }
        }
        return found;
    }

    /**
     * Finds a finite, broad pond directly ahead of a narrow reach.  This is
     * intentionally different from {@link #find}: side contact describes a
     * parallel shore, whereas a mouth needs water in front and on both flanks.
     */
    static Mouth mouth(int x, int z, int surface, double width,
                       double flowX, double flowZ, Levels wet) {
        double norm = Math.hypot(flowX, flowZ);
        if (!(norm > 1.e-6) || !(width > 0 && width <= 2.5) || wet.level(x, z) != 0) return null;
        double ux = flowX / norm, uz = flowZ / norm;
        // A level inlet and outlet meet the same way. Wet cells on both ends
        // instead describe a divider: preserve it, even for equal water tables.
        int direction = 0;
        for (int d = 1; d <= MAX_MOUTH_COLUMNS; d++) {
            int dx = (int) Math.round(d * ux), dz = (int) Math.round(d * uz);
            if (wet.level(x + dx, z + dz) > 0) {
                if (direction < 0) return null;
                direction = 1;
            }
            if (wet.level(x - dx, z - dz) > 0) {
                if (direction > 0) return null;
                direction = -1;
            }
        }
        if (direction == 0) return null;
        ux *= direction;
        uz *= direction;
        double nx = -uz, nz = ux;
        int previousX = x, previousZ = z;
        for (int distance = 1; distance <= MAX_MOUTH_COLUMNS; distance++) {
            int px = x + (int) Math.round(distance * ux);
            int pz = z + (int) Math.round(distance * uz);
            if (px == previousX && pz == previousZ) continue;
            previousX = px;
            previousZ = pz;
            int level = wet.level(px, pz);
            if (level <= 0) continue;
            // The narrow native reach may still be one or two blocks above the
            // pond. It can drain *into* this sheet, never up into it; its
            // converted fringe will use the monotonic wedge level below.
            int pondSurface = level - 1;
            if (pondSurface > surface || pondSurface < surface - 3) return null;
            int leftX = px + (int) Math.round(nx);
            int leftZ = pz + (int) Math.round(nz);
            int rightX = px - (int) Math.round(nx);
            int rightZ = pz - (int) Math.round(nz);
            // A pond outline may be ragged at its first cell. Require either a
            // complete cross-section there or one immediately inside it. This
            // admits a rounded TD edge but still excludes a narrow water arm.
            int aheadX = px + (int) Math.round(ux), aheadZ = pz + (int) Math.round(uz);
            boolean contactSheet = wet.level(aheadX, aheadZ) == level
                    && wet.level(leftX, leftZ) == level && wet.level(rightX, rightZ) == level;
            int innerLeftX = aheadX + (int) Math.round(nx), innerLeftZ = aheadZ + (int) Math.round(nz);
            int innerRightX = aheadX - (int) Math.round(nx), innerRightZ = aheadZ - (int) Math.round(nz);
            boolean innerSheet = wet.level(aheadX, aheadZ) == level
                    && wet.level(aheadX + (int) Math.round(ux), aheadZ + (int) Math.round(uz)) == level
                    && wet.level(innerLeftX, innerLeftZ) == level
                    && wet.level(innerRightX, innerRightZ) == level;
            if (!contactSheet && !innerSheet) return null;
            return new Mouth(pondSurface, distance);
        }
        return null;
    }

    static boolean allowsMouthWedge(Mouth mouth, int ground, int water, int bed,
                                    double nativeGrade, double width, double distance,
                                    boolean source, boolean terminal) {
        return mouth != null && mouth.distance <= MAX_MOUTH_COLUMNS && !source && !terminal
                && Double.isFinite(nativeGrade)
                && water >= mouth.surface && water <= mouth.surface + 3
                && ground >= mouth.wedgeSurface(water) && ground <= water + 2
                // Streams' gradeY is a continuous network datum, whereas the
                // integer water surface is the carving datum. They intentionally
                // differ on a shallow stepped reach; only require a real
                // native network datum, not equality with the carving level.
                && water - bed >= 1 && water - bed <= 2
                && distance > width && distance <= 3.0
                && distance - width <= mouth.lateralAllowance();
    }
}
