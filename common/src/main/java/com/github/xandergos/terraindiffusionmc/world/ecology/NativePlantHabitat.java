package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Species supplied by native patch providers outside TD's groundcover selection. */
public final class NativePlantHabitat {
    private NativePlantHabitat() {}

    /** Applied on the existing soil mask, so repeated patch attempts cannot fill the tundra. */
    public static float grassLimit(String biomePath, String namespace, String path) {
        if (!biomePath.equals("ecology/alpine_tundra") && !biomePath.equals("ecology/snowy_tundra")) {
            return 1.0F;
        }
        boolean shortGrass = namespace.equals("minecraft") && path.equals("short_grass")
                || namespace.equals("greeneries") && (path.startsWith("short_") || path.startsWith("very_short_"));
        return shortGrass ? 0.08F : 0.0F;
    }

    public static boolean allows(String biomePath, String namespace, String path) {
        if (namespace.equals("minecraft")) {
            return switch (path) {
                case "pumpkin" -> biomePath.equals("ecology/temperate_grassland")
                        || biomePath.equals("ecology/temperate_woodland");
                case "melon" -> biomePath.equals("ecology/tropical_forest")
                        || biomePath.equals("ecology/tropical_woodland");
                case "sugar_cane", "lily_pad", "bush", "firefly_bush" -> !PlantHabitat.isExtreme(biomePath);
                default -> true;
            };
        }
        if (!PlantHabitat.isExtreme(biomePath)) return true;
        return switch (namespace) {
            case "vinery" -> !path.contains("grape_bush");
            case "farmersdelight" -> !path.startsWith("wild_");
            case "supplementaries" -> !path.equals("wild_flax");
            case "greeneries" -> !path.equals("reed") && !path.equals("cattail");
            default -> true;
        };
    }
}
