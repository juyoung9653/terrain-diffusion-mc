package com.github.xandergos.terraindiffusionmc.world.river;

import java.util.Arrays;
import java.util.BitSet;

/** Offline checks for the sparse format shared by chunk saves and client snapshots. */
public final class SurfaceRiverCurrentSyncTest {
    public static void main(String[] args) {
        long negative = column(0, -64, -61, -32, 50);
        long edge = column(255, 316, 319, 0, -127);
        long unsupported = column(19, 60, 65, 72, 10);
        long[] wire = {edge, negative, unsupported, column(0, 10, 20, 50, 0),
                column(1, -65, 1, 1, 0), column(2, 319, 320, 1, 0),
                column(3, 61, 61, 1, 0), column(4, 65, 64, 1, 0),
                column(5, 60, 65, 0, 0), column(6, 60, 65, 127, 127),
                column(7, 60, 65, -128, 0), column(256, 60, 65, 32, 32)};
        BitSet sections = new BitSet();
        var client = SurfaceRiverCurrents.unpack(wire, -64, 384, (x, z, entry) -> {
            if (x == 3 && z == 1) return false;
            if (x == 0 && z == 0) {
                require(entry.bedY() == -64 && entry.waterY() == -61, "negative heights");
                require(entry.flowX() == -32 / 127.0 && entry.flowZ() == 50 / 127.0, "downstream signs");
            } else {
                require(x == 15 && z == 15 && entry.flowZ() == -1, "invalid marker reached renderer");
            }
            sections.set((entry.waterY() + 64) >> 4);
            return true;
        });
        require(sections.cardinality() == 2 && sections.get(0) && sections.get(23), "surface sections");
        var saved = SurfaceRiverCurrents.unpack(wire, -64, 384, null);
        require(Arrays.equals(saved.save(), new long[]{negative, unsupported, edge}), "disk format or duplicate");
        Arrays.fill(wire, 0);
        require(Arrays.equals(client.save(), new long[]{negative, edge}), "snapshot shared or wrong bed filter");
        long[] full = new long[256];
        for (int i = 0; i < full.length; i++) full[i] = column(i, 61, 64, 32, -40);
        require(Arrays.equals(full, SurfaceRiverCurrents.unpack(full, -64, 384, null).save()), "full chunk");
        require(SurfaceRiverCurrents.unpack(Arrays.copyOf(full, 257), -64, 384, null) == null, "oversize");
        require(SurfaceRiverCurrents.unpack(new long[0], -64, 384, null) == null, "empty chunk");
        require(SurfaceRiverCurrents.unpack(full, -64, 384, (x, z, entry) -> false) == null, "no solid beds");
        System.out.println("Surface river current snapshots passed");
    }

    private static long column(int index, int bed, int water, int dx, int dz) {
        return ((long) index << 48) | ((dz & 255L) << 40) | ((dx & 255L) << 32)
                | ((water & 65535L) << 16) | (bed & 65535L);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
