package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.phys.Vec3;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.BitSet;

/** Offline checks for the sparse format shared by chunk saves and client snapshots. */
public final class SurfaceRiverCurrentSyncTest {
    public static void main(String[] args) throws IOException {
        directionsAndWater();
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

    private static void directionsAndWater() throws IOException {
        var tile = new OrogenyWaterTile(-400, 245, 48, 5);
        for (int x = 0; x < tile.width; x++) {
            int y = x < 7 ? 61 : 60;
            for (int z = 0; z < tile.height; z++) {
                tile.waterY[z][x] = (short) y;
                tile.surfaceY[z][x] = (short) (y - 3);
                tile.downstreamX[z][x] = 1;
                tile.channelWidth[z][x] = 5;
                tile.channelOffset[z][x] = Math.abs(z - 2) / 2f;
            }
        }
        double flat = SurfaceRiverHydraulics.speed(tile, 12, 2, 3, 1);
        double run = SurfaceRiverHydraulics.speed(tile, 1, 2, 3, 1);
        require(flat == .16 && run > flat && run < .95, "flat and averaged slope");
        require(run == SurfaceRiverHydraulics.speed(1./12, 3, 5, 1, 0, 0), "D8 grade smoothing");
        require(run > SurfaceRiverHydraulics.speed(tile, 1, 2, 1, 1), "observed shallow column");
        require(run > SurfaceRiverHydraulics.speed(tile, 1, 0, 3, 1), "slower margin");
        require(run > SurfaceRiverHydraulics.speed(tile, 1, 2, 3, 2), "scale");
        tile.channelWidth[2][1] = 0;
        require(run == SurfaceRiverHydraulics.speed(tile, 1, 2, 3, 1), "connector width");
        require(flat == SurfaceRiverHydraulics.speed(tile, 46, 2, 3, 1), "tile edge is not a mouth");
        tile.isLake[2][44] = true;
        require(SurfaceRiverHydraulics.speed(tile, 44, 2, 3, 1) == 0, "lake");
        require(SurfaceRiverHydraulics.speed(tile, 40, 2, 3, 1) < flat, "inland slowdown");
        require(SurfaceRiverHydraulics.speed(tile, 31, 2, 3, 1) == flat, "outside inland slowdown");
        tile.nearMouth[2][31] = true;
        require(SurfaceRiverHydraulics.speed(tile, 31, 2, 3, 1) < flat, "estuary slowdown");
        require(Math.abs(SurfaceRiverHydraulics.speed(tile, 43, 2, 3, 1) - 2./127) < 1.e-9, "slack");
        require(SurfaceRiverHydraulics.speed(8, 30, 15, 1, 0, 0) <= .95, "bounded speed");
        require(SurfaceRiverHydraulics.speed(Double.NaN, 2, 15, 1, 0, 0) == 0, "invalid gradient");
        require(SurfaceRiverHydraulics.speed(.02, 0, 15, 1, 0, 0) == 0, "dry channel");
        require(SurfaceRiverCurrents.encode(64, 64, 1, 0, .1) == 0, "dry column");
        require(SurfaceRiverCurrents.encode(61, 64, 0, 0, .1) == 0, "lake or sink");
        require(SurfaceRiverCurrents.encode(61, 64, 2, 1, .1) == 0, "invalid D8");
        require(SurfaceRiverCurrents.encode(61, 64, 1, 0, Double.NaN) == 0, "invalid speed");
        require(SurfaceRiverCurrents.encode(61, 64, 1, 0, -.01) == 0, "negative speed");
        var vanilla = new Vec3(.1, -.7, .3);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x == 0 && z == 0) continue;
            long raw = SurfaceRiverCurrents.encode(-5, -2, x, z, run) | (138L << 48);
            CompoundTag chunk = new CompoundTag();
            SurfaceRiverCurrents.writeSnapshot(chunk, new long[]{raw});
            var bytes = new ByteArrayOutputStream();
            NbtIo.write(chunk, new DataOutputStream(bytes));
            var restored = NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
            long[] wire = SurfaceRiverCurrents.readSnapshot(restored);
            var saved = SurfaceRiverCurrents.unpack(wire, -64, 384, null);
            require(Arrays.equals(saved.save(), new long[]{raw}), "NBT round trip");
            final int dx = x, dz = z;
            var read = SurfaceRiverCurrents.unpack(saved.save(), -64, 384, (lx, lz, entry) -> {
                require(lx == 10 && lz == 8 && Math.signum(entry.flowX()) == dx
                        && Math.signum(entry.flowZ()) == dz, "D8 orientation");
                double speed = Math.hypot(entry.flowX(), entry.flowZ());
                require(Math.abs(speed - run) < .006, "quantized speed");
                for (int y = -5; y <= -1; y++) {
                    Vec3 flow = entry.apply(y, true, true, vanilla);
                    if (y == -5 || y == -1) require(flow == vanilla, "outside water column");
                    else require(flow.y == vanilla.y && flow.x == entry.flowX()
                            && flow.z == entry.flowZ(), "actual water preserves vertical motion");
                    require(entry.apply(y, false, true, vanilla) == vanilla, "removed water");
                    require(entry.apply(y, true, false, vanilla) == vanilla, "removed bed");
                }
                return true;
            });
            require(read != null, "restored current");
            SurfaceRiverCurrents.writeSnapshot(restored, null);
            require(SurfaceRiverCurrents.readSnapshot(restored) == null, "stale marker");
        }
    }

    private static long column(int index, int bed, int water, int dx, int dz) {
        return ((long) index << 48) | ((dz & 255L) << 40) | ((dx & 255L) << 32)
                | ((water & 65535L) << 16) | (bed & 65535L);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
