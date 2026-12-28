package com.github.xandergos.terraindiffusionmc.world.geology;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** X-fast windows. Deep windows start with uncarved stone, not a saved post-carver chunk. */
public final class GeologyReplay {
    // GeologicalPalette and UndergroundGeneration defaults in a world without Create or ore variants.
    public static String block(int id) {
        return switch (id) {
            case ROCK_STONE -> "stone";
            case ROCK_SANDSTONE -> "sandstone";
            case ROCK_CALCITE, LIMESTONE -> "calcite";
            case ROCK_TUFF -> "tuff";
            case ROCK_GRANITE -> "granite";
            case ROCK_DIORITE -> "diorite";
            case ROCK_DEEPSLATE -> "deepslate";
            case ANDESITE -> "andesite";
            case BASALT, SCORCHIA -> "basalt";
            case DRIPSTONE -> "dripstone_block";
            case RED_SANDSTONE -> "red_sandstone";
            case TERRACOTTA -> "terracotta";
            case SCORIA -> "smooth_basalt";
            case OCHRUM -> "yellow_terracotta";
            case VERIDIUM -> "cyan_terracotta";
            case CRIMSITE -> "red_terracotta";
            case ASURINE -> "blue_terracotta";
            case ORE_COAL -> "coal_ore";
            case ORE_COPPER -> "copper_ore";
            case ORE_IRON -> "iron_ore";
            case ORE_GOLD -> "gold_ore";
            case ORE_REDSTONE -> "deepslate_redstone_ore";
            case ORE_LAPIS -> "deepslate_lapis_ore";
            case ORE_DIAMOND -> "deepslate_diamond_ore";
            case ICE -> "packed_ice";
            case SALT -> "terrain-diffusion-mc:rock_salt";
            case SULFUR -> "terrain-diffusion-mc:native_sulfur";
            case GYPSUM -> "terrain-diffusion-mc:gypsum";
            case GLOW -> "shroomlight";
            default -> throw new IllegalArgumentException("Unknown geological material " + id);
        };
    }

    /** Expose the same upper-bed callback to the offline ecology package. */
    public static GeologyModel.Column column(GeologyModel model, int x, int z, int ground, float temperature,
                                             float depth, RockColumn beds) {
        return model.column(x, z, ground, temperature, depth, beds == null ? null : beds::host);
    }

    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var output = new DataOutputStream(new BufferedOutputStream(System.out));
        long seed = input.readLong();
        int scale = input.readInt(), minY = input.readInt(), n = input.readInt();
        float resolution = input.readFloat(), depth = input.readFloat(), temperature = input.readFloat();
        boolean regional = input.readBoolean();
        var model = GeologyModel.realistic(seed, minY, scale);
        for (int count = input.readInt(); count > 0; count--) {
            boolean underground = input.readBoolean();
            int x0 = input.readInt(), z0 = input.readInt(), top = input.readInt(), height = input.readInt();
            Map<String, Integer> palette = new LinkedHashMap<>();
            byte[] result = new byte[n*n*height];
            for (int i = 0; i < n*n; i++) {
                int x = x0 + i%n, z = z0 + i/n, ground = input.readInt();
                var beds = ground > SEA_LEVEL
                        ? new RockColumn(seed, x, z, scale, resolution / scale, minY, regional) : null;
                var column = underground ? column(model, x, z, ground, temperature, depth, beds) : null;
                for (int dy = 0; dy < height; dy++) {
                    int y = (underground ? top : ground) - dy;
                    String name;
                    if (underground) {
                        if (y < minY + 6 || y >= ground - MIN_ROOF)
                            throw new IllegalArgumentException("Outside underground band");
                        name = switch (column.cavity(y)) {
                            case 1 -> "cave_air";
                            case 2 -> "water";
                            default -> block(column.material(y));
                        };
                    } else {
                        // Same solid roof as UndergroundGeneration.generate. Zero keeps the saved cap.
                        if (beds == null || y < beds.base() || dy < 4 || dy > MIN_ROOF) continue;
                        name = block(beds.host(y));
                    }
                    result[i*height+dy] = palette.computeIfAbsent(name, k -> palette.size() + 1).byteValue();
                }
            }
            output.writeBytes(String.join(" ", palette.keySet()) + "\n");
            output.write(result);
        }
        if (input.read() != -1) throw new IllegalArgumentException("Unexpected replay input");
        output.flush();
    }
}
