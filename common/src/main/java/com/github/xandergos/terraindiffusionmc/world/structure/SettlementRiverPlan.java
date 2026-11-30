package com.github.xandergos.terraindiffusionmc.world.structure;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Immutable, explicitly covered graph exported from native river planning before generation. */
public final class SettlementRiverPlan {
    public static final String FILE = "td-settlement-rivers-v1.csv";
    public static final SettlementRiverPlan EMPTY = new SettlementRiverPlan(0, 0, -1, -1);
    private static final int SEARCH = 128, BIN = 256;
    private final int minX, minZ, maxX, maxZ;
    private final Map<Long, List<Reach>> bins = new HashMap<>();

    private record Reach(double x1, double z1, double w1, double x2, double z2, double w2) {
        double distanceToBank(int x, int z) {
            double dx = x2 - x1, dz = z2 - z1, length2 = dx * dx + dz * dz;
            double t = length2 == 0 ? 0 : Math.clamp(((x - x1) * dx + (z - z1) * dz) / length2, 0, 1);
            return Math.hypot(x - x1 - t * dx, z - z1 - t * dz) - (w1 + t * (w2 - w1));
        }
    }

    private SettlementRiverPlan(int minX, int minZ, int maxX, int maxZ) {
        this.minX = minX;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxZ = maxZ;
    }

    /** Input is world-local, seed- and scale-bound. No lookup here calls Streams or requests chunks. */
    public static SettlementRiverPlan load(Path path, long seed, int scale) {
        try (var input = Files.newBufferedReader(path)) {
            String first = input.readLine();
            String[] header = first == null ? new String[0] : first.split(",", -1);
            if (header.length != 7 || !header[0].equals("TD_SETTLEMENT_RIVERS_V1")
                    || Long.parseLong(header[1]) != seed || Integer.parseInt(header[2]) != scale)
                throw new IOException("Expected matching world seed and scale");
            var plan = new SettlementRiverPlan(Integer.parseInt(header[3]), Integer.parseInt(header[4]),
                    Integer.parseInt(header[5]), Integer.parseInt(header[6]));
            if (plan.minX >= plan.maxX || plan.minZ >= plan.maxZ || Files.size(path) > 32L * 1024 * 1024
                    || !"x1,z1,y1,w1,x2,z2,y2,w2".equals(input.readLine()))
                throw new IOException("Invalid bounds, file size or native river columns");
            String row;
            int count = 0;
            while ((row = input.readLine()) != null) {
                String[] cells = row.split(",", -1);
                if (++count > 100_000 || cells.length != 8) throw new IOException("Invalid native reach count/row");
                double[] values = new double[8];
                for (int i = 0; i < values.length; i++) {
                    values[i] = Double.parseDouble(cells[i]);
                    if (!Double.isFinite(values[i]) || Math.abs(values[i]) > 30_100_000)
                        throw new IOException("Non-finite or out-of-world reach coordinate");
                }
                plan.index(new Reach(values[0], values[1], values[3], values[4], values[5], values[7]));
            }
            return plan;
        } catch (NoSuchFileException absent) {
            return EMPTY;
        } catch (IOException | NumberFormatException invalid) {
            throw new IllegalStateException("Invalid precomputed settlement river plan " + path, invalid);
        }
    }

    private void index(Reach reach) throws IOException {
        if (Math.min(reach.w1, reach.w2) < 0 || Math.max(reach.w1, reach.w2) > 256
                || Math.hypot(reach.x2 - reach.x1, reach.z2 - reach.z1) > 4096)
            throw new IOException("Unsupported reach length or half-width");
        double pad = SEARCH + Math.max(reach.w1, reach.w2);
        int x0 = bin(Math.max(minX, Math.min(reach.x1, reach.x2) - pad));
        int x1 = bin(Math.min(maxX, Math.max(reach.x1, reach.x2) + pad));
        int z0 = bin(Math.max(minZ, Math.min(reach.z1, reach.z2) - pad));
        int z1 = bin(Math.min(maxZ, Math.max(reach.z1, reach.z2) + pad));
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++)
            bins.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(reach);
    }

    private static long key(int x, int z) { return (long) x << 32 | (z & 0xffffffffL); }
    private static int bin(double value) { return (int) Math.floor(value / BIN); }

    boolean covers(int x, int z) {
        return (long) x - SEARCH >= minX && (long) x + SEARCH <= maxX
                && (long) z - SEARCH >= minZ && (long) z + SEARCH <= maxZ;
    }

    int band(int x, int z) {
        double edge = Double.POSITIVE_INFINITY;
        for (Reach reach : bins.getOrDefault(key(bin(x), bin(z)), List.of()))
            edge = Math.min(edge, reach.distanceToBank(x, z));
        if (edge < 24) return 2;
        return edge <= SEARCH ? 0 : 1;
    }
}
