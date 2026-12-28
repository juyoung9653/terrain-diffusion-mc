package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.TerrainTrace;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel;
import com.github.xandergos.terraindiffusionmc.world.geology.GeologyReplay;
import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;

import java.io.*;
import java.util.Arrays;
import java.util.LinkedHashMap;

import static com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier.*;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Profile 6, scale 1, no game registries, carvers, feature interactions or structure masks. */
public final class SeedBlocks {
    static final int LOW = -64, MAX = 399, DRY = LOW - 1;
    static final float METRES = 30;
    final long seed;
    final int x0, z0, n, pad;
    final short[][] heights, shores, wetland;
    final Cell[] cells;
    final Hillslope[] slopes;
    final CliffProfile[] cliffs;
    private final GeologyModel model;

    record Cell(int original, int ground, int water, int seal, int owner, Sample climate, float retention,
                TerrainTrace trace, float groundwater, int delta, double patch,
                boolean wetlandDisk, String kind, String sediment, String bed) {
        static Cell read(DataInputStream in) throws IOException {
            int original = in.readShort(), ground = in.readShort(), water = in.readShort(), seal = in.readShort();
            int owner = in.readShort();
            var s = new Sample(in.readShort(), in.readFloat(), in.readFloat(), in.readFloat(),
                    in.readFloat(), in.readFloat(), in.readFloat());
            float retention = in.readFloat();
            var trace = new TerrainTrace(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(),
                    in.readFloat(), in.readFloat(), in.readFloat());
            return new Cell(original, ground, water, seal, owner, s, retention, trace, in.readFloat(),
                    in.readInt(), in.readDouble(), in.readBoolean(), in.readUTF(), in.readUTF(), in.readUTF());
        }
    }

    private SeedBlocks(DataInputStream in) throws IOException {
        seed = in.readLong();
        x0 = in.readInt();
        z0 = in.readInt();
        n = in.readInt();
        pad = in.readInt();
        int tile = in.readInt();
        model = GeologyModel.realistic(seed, LOW, 1);
        heights = plane(in, n + 2*pad);
        shores = plane(in, n + 2*pad);
        wetland = plane(in, n + 2*pad);
        cells = new Cell[n*n];
        for (int i = 0; i < cells.length; i++) cells[i] = Cell.read(in);
        if (in.read() != -1) throw new IOException("Unexpected terrain data");
        slopes = new Hillslope[n*n];
        cliffs = new CliffProfile[n*n];
        relief(tile);
    }

    // NaturalEcology.reliefSample clips each transect to the owning reference
    // tile, even when the requested preview has a halo across that boundary.
    private void relief(int tile) {
        for (int tz = Math.floorDiv(z0, tile)*tile; tz < z0+n; tz += tile)
            for (int tx = Math.floorDiv(x0, tile)*tile; tx < x0+n; tx += tile) {
                int left = Math.max(x0-pad, tx), right = Math.min(x0+n+pad, tx+tile);
                int north = Math.max(z0-pad, tz), south = Math.min(z0+n+pad, tz+tile);
                short[][] h = new short[south-north][];
                for (int z = north; z < south; z++)
                    h[z-north] = Arrays.copyOfRange(heights[z-z0+pad], left-x0+pad, right-x0+pad);
                for (int z = Math.max(z0, north); z < Math.min(z0+n, south); z++)
                    for (int x = Math.max(x0, left); x < Math.min(x0+n, right); x++) {
                        int i = x-x0 + (z-z0)*n;
                        slopes[i] = Hillslope.at(h, x-left, z-north, METRES);
                        cliffs[i] = CliffProfile.at(h, x-left, z-north, METRES, 1, true);
                    }
            }
    }

    private static short[][] plane(DataInputStream in, int side) throws IOException {
        short[][] data = new short[side][side];
        for (short[] row : data) for (int i = 0; i < side; i++) row[i] = in.readShort();
        return data;
    }

    // Deterministic base rules from terrain_diffusion.json. Omit the stochastic
    // bedrock/deepslate transition and use per-column IDs in place of quart zoom.
    private static String floor(short shore, int depth, int y) {
        if (y <= -60) return "bedrock";
        if (y <= 0) return "deepslate";
        if (depth > 4) return "stone";
        return switch (shore) {
            case BEACH, SNOWY_BEACH, SHINGLE -> depth == 0 ? "sand" : "sandstone";
            case STONY_SHORE -> "stone";
            case WARM -> "sand";
            case TEMPERATE -> depth == 0 ? "sand" : "gravel";
            case COLD, FROZEN -> "gravel";
            default -> depth == 0 && y >= 62 ? "grass_block" : "dirt";
        };
    }

    static String rock(RockColumn beds, int y) {
        int host = beds == null ? 0 : beds.host(y);
        return host == 0 ? "stone" : GeologyReplay.block(host);
    }

    // UndergroundGeneration.generate, using the pre-river floor and measured climate fields.
    private String[] geology(Cell c, short shore, int x, int z, RockColumn beds) {
        int ground = c.original;
        var col = GeologyReplay.column(model, x, z, ground, c.climate.temperature(), c.groundwater, beds);
        String[] a = new String[MAX - LOW + 1];
        for (int y = LOW; y <= ground; y++) {
            String block = floor(shore, ground - y, y);
            if (y >= LOW + 6 && y < ground - MIN_ROOF
                    && (block.equals("stone") || block.equals("deepslate"))) {
                block = switch (col.cavity(y)) {
                    case 1 -> null;
                    case 2 -> a[y-LOW-1] == null ? block : "water";
                    default -> GeologyReplay.block(col.material(y));
                };
            } else if (beds != null && y >= beds.base() && y <= ground - 4 && block.equals("stone")) {
                block = rock(beds, y);
            }
            a[y-LOW] = block;
        }
        return a;
    }

    private static boolean stone(String name) {
        return name != null && switch (name) {
            case "stone", "andesite", "diorite", "granite", "deepslate", "tuff" -> true;
            default -> false;
        };
    }

    // SurfaceRiverMaterials.lakeBed, without a live BlockState registry.
    private static String lakeBed(Cell c, String original) {
        int depth = c.water - c.ground;
        if (depth <= 4 && c.delta >= 24) return c.delta >= 65 ? "gravel" : "sand";
        if (depth > 1 + 2*c.patch) return "clay";
        if ("sand".equals(original) || c.patch > .66 && stone(original)) return original;
        return c.patch < .20 ? "sand" : c.patch > .85 ? "clay" : "gravel";
    }

    private static void channel(Cell c, String[] a) {
        int floor = c.original - LOW, top = c.ground - LOW;
        String original = a[floor];
        if (top < floor) Arrays.fill(a, top + 1, floor + 1, null);
        if (c.kind.equals("lake") || c.kind.equals("lake_bank") || top > floor &&
                (c.kind.equals("ocean") || c.kind.equals("wetland"))) {
            for (int i = Math.min(floor + 1, c.seal - LOW); i <= top; i++)
                if (a[i] == null || a[i].equals("water")) a[i] = "clay";
            if (c.kind.equals("lake")) a[top] = lakeBed(c, a[top]);
        } else if (c.kind.equals("river") || c.kind.equals("bank")) {
            boolean wet = c.water != DRY, sandy = !wet && (original.equals("sand") || c.climate.biomeId() == 11);
            for (int i = Math.min(floor + 1, c.seal - LOW); i < top; i++) {
                a[i] = wet || i < top - 2 || c.sediment.equals("ROCK") ? "stone"
                        : sandy ? i == top - 1 ? "sand" : "sandstone" : "dirt";
            }
            a[top] = switch (c.sediment) {
                case "ORIGINAL" -> original;
                case "ROCK" -> stone(original) ? original : c.patch < .24 ? "cobblestone" : "stone";
                case "GRAVEL" -> "gravel";
                case "SAND" -> "sand";
                case "CLAY" -> "clay";
                case "COARSE_DIRT" -> "coarse_dirt";
                default -> c.bed.isEmpty() ? original : c.bed;
            };
        }
        if (c.water != DRY) Arrays.fill(a, top + 1, c.water - LOW + 1, "water");
    }

    private void generate(DataOutputStream out) throws IOException {
        var palette = new LinkedHashMap<String, Integer>();
        palette.put("air", 0);
        int high = LOW;
        for (Cell c : cells) high = Math.max(high, Math.max(c.ground + 5, c.water));
        high = Math.min(MAX, high);
        byte[] volume = new byte[(high - LOW + 1) * n*n];
        for (int i = 0; i < cells.length; i++) {
            int u = i%n + pad, v = i/n + pad, x = x0 + i%n, z = z0 + i/n;
            Cell c = cells[i];
            short shore = shores[v][u];
            var beds = c.original > SEA_LEVEL ? new RockColumn(seed, x, z, 1, METRES, LOW, true) : null;
            String[] a = geology(c, shore, x, z, beds);
            channel(c, a);
            var slope = slopes[i];
            int ground = SeedSurface.paint(this, i, a, beds, slope);
            float temperature = c.climate.temperature();
            int snow = 0;
            if (c.water != DRY) {
                if (EcologyClassifier.naturalIceCover(x, z, heights[v][u], temperature, c.retention))
                    a[c.water - LOW] = "ice";
            } else if (ground < MAX && EcologyClassifier.naturalSnowCover(x, z, heights[v][u], temperature, c.retention)
                    && !"packed_ice".equals(a[ground - LOW]) && !"ice".equals(a[ground - LOW])) {
                snow = shore != 0 || c.climate.biomeId() == 0 ? 1
                        : slope.snowLayers(c.climate, c.retention, seed, x, z, 1, false);
                a[ground - LOW + 1] = "snow";
            }
            out.writeShort(ground);
            out.writeByte(snow);
            for (int j = 0; j <= high - LOW; j++) if (a[j] != null)
                volume[j*n*n + i] = palette.computeIfAbsent(a[j], k -> palette.size()).byteValue();
        }
        SedimentDisks.apply(this, volume, palette);
        if (palette.size() > 256) throw new IOException("Too many block types");
        out.writeBytes(String.join(" ", palette.keySet()) + "\n");
        out.write(volume);
        out.flush();
    }

    public static void main(String[] args) throws IOException {
        simulate(System.in, System.out);
    }

    public static void simulate(InputStream source, OutputStream target) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(source));
        new SeedBlocks(input).generate(new DataOutputStream(new BufferedOutputStream(target)));
    }
}
