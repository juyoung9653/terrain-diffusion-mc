package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.UUID;

/** Samples one player about once per second and predicts at most one adjacent reference tile. */
final class DirectionalTileFocus {
    record Tile(int x, int z) {}
    private UUID player;
    private int lastX, lastZ, heading, streak;
    private double motionX, motionZ;

    void reset() { player = null; heading = 0; streak = 0; motionX = motionZ = 0; }

    /** Project the moving edge of the player's view. A turn of the head alone
     * never schedules work. Walking backwards shortens the prediction horizon. */
    Tile frontier(UUID id, int x, int z, int tile, int viewBlocks, double lookX, double lookZ) {
        if (!id.equals(player)) {
            reset(); player = id; lastX = x; lastZ = z;
            return null;
        }
        double dx = (double) x - lastX, dz = (double) z - lastZ;
        lastX = x; lastZ = z;
        double speed = Math.hypot(dx, dz);
        if (speed < 2 || speed > 80) {
            motionX = motionZ = 0;
            return null;
        }
        double ux = dx / speed, uz = dz / speed;
        double alignment = motionX * ux + motionZ * uz;
        motionX = ux; motionZ = uz;
        if (alignment < .80) return null;
        double facing = Math.clamp(ux * lookX + uz * lookZ, -1d, 1d);
        double radius = Math.clamp(viewBlocks, 0, 512);
        double lead = Math.min(tile * .75, Math.max(12, speed * (3 + facing)));
        int visibleX = (int) Math.floor((x + ux * radius) / tile);
        int visibleZ = (int) Math.floor((z + uz * radius) / tile);
        int nextX = (int) Math.floor((x + ux * (radius + lead)) / tile);
        int nextZ = (int) Math.floor((z + uz * (radius + lead)) / tile);
        return nextX == visibleX && nextZ == visibleZ ? null : new Tile(nextX * tile, nextZ * tile);
    }

    Tile sample(UUID id, int x, int z, int tile) {
        if (!id.equals(player)) {
            reset(); player = id; lastX = x; lastZ = z;
            return null;
        }
        int dx = x - lastX, dz = z - lastZ;
        lastX = x; lastZ = z;
        int speed = Math.max(Math.abs(dx), Math.abs(dz));
        if (speed < 2 || speed > 48) { heading = 0; streak = 0; return null; }
        int direction = Math.abs(dx) >= Math.abs(dz) ? Integer.signum(dx) : 2 * Integer.signum(dz);
        if (direction != heading) { heading = direction; streak = 0; }
        if (streak < 3) streak++;
        if (streak < 3) return null;
        int axis = Math.abs(heading) == 1 ? x : z;
        int offset = Math.floorMod(axis, tile);
        int distance = heading > 0 ? tile - offset : offset + 1;
        if (distance > Math.min(tile / 3, Math.max(12, speed * 3))) return null;
        int tileX = Math.floorDiv(x, tile), tileZ = Math.floorDiv(z, tile);
        if (Math.abs(heading) == 1) tileX += Integer.signum(heading); else tileZ += Integer.signum(heading);
        return new Tile(tileX * tile, tileZ * tile);
    }
}
