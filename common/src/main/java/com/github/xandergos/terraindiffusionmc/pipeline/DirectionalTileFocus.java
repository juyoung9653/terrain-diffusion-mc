package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.UUID;

/** Samples one player about once per second and predicts at most one adjacent reference tile. */
final class DirectionalTileFocus {
    record Tile(int x, int z) {}
    private UUID player;
    private int lastX, lastZ, heading, streak;

    void reset() { player = null; heading = 0; streak = 0; }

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
