package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Target-biome checks for patches spilled from neighbours. No Minecraft bootstrap required. */
public final class NativePlantHabitatTest {
    public static void main(String[] args) {
        for (String biome : new String[]{"desert", "glacial_highlands", "alpine_tundra", "snowy_tundra"}) {
            for (String id : new String[]{"minecraft:pumpkin", "minecraft:melon", "minecraft:sugar_cane",
                    "vinery:red_grape_bush", "vinery:white_grape_bush", "vinery:taiga_grape_bush_red",
                    "farmersdelight:wild_tomatoes", "farmersdelight:wild_cabbages", "supplementaries:wild_flax",
                    "greeneries:cattail", "greeneries:reed"}) {
                check(biome, id, false);
            }
            check(biome, "minecraft:stone", true);
            check(biome, "example:other_plant", true);
        }
        check("boreal_forest", "vinery:taiga_grape_bush_red", true);
        check("dry_woodland", "farmersdelight:wild_tomatoes", true);
        check("temperate_grassland", "minecraft:pumpkin", true);
        check("temperate_woodland", "minecraft:pumpkin", true);
        check("tropical_forest", "minecraft:pumpkin", false);
        check("tropical_forest", "minecraft:melon", true);
        check("tropical_woodland", "minecraft:melon", true);
        check("dry_woodland", "minecraft:melon", false);
        check("reed_marsh", "greeneries:reed", true);
        check("freshwater_swamp", "minecraft:sugar_cane", true);
        for (String tundra : new String[]{"ecology/alpine_tundra", "ecology/snowy_tundra"}) {
            if (NativePlantHabitat.grassLimit(tundra, "minecraft", "short_grass") != .08F
                    || NativePlantHabitat.grassLimit(tundra, "greeneries", "short_red_fescue") != .08F
                    || NativePlantHabitat.grassLimit(tundra, "greeneries", "very_short_blue_grass") != .08F
                    || NativePlantHabitat.grassLimit(tundra, "greeneries", "medium_grass") != 0) {
                throw new AssertionError(tundra);
            }
        }
        if (NativePlantHabitat.grassLimit("ecology/dry_grassland", "greeneries", "medium_grass") != 1) {
            throw new AssertionError("Dry grasses incorrectly thinned");
        }
    }

    private static void check(String biome, String id, boolean expected) {
        String[] parts = id.split(":");
        if (NativePlantHabitat.allows("ecology/" + biome, parts[0], parts[1]) != expected) {
            throw new AssertionError(biome + " / " + id);
        }
    }
}
