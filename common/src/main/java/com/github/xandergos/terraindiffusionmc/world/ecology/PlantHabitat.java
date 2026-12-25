package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;

/** Final habitat check for generated plants. Callers resolve the TD biome at the plant, not the patch origin. */
public final class PlantHabitat {
    private PlantHabitat() {}

    public static boolean isExtreme(String biomePath) {
        return switch (biomePath) {
            case "ecology/desert", "ecology/glacial_highlands", "ecology/alpine_tundra",
                    "ecology/snowy_tundra" -> true;
            default -> false;
        };
    }

    /** The climate, patch density and soil checks still decide where an eligible species can appear. */
    public static boolean allows(String biomePath, GroundcoverKind kind) {
        return switch (biomePath) {
            case "ecology/glacial_highlands" -> false;
            case "ecology/alpine_tundra", "ecology/snowy_tundra" -> kind == GroundcoverKind.GRASS;
            case "ecology/desert" -> kind == GroundcoverKind.DEAD_BUSH || kind == GroundcoverKind.CACTUS;
            default -> switch (kind) {
                case NONE, CACTUS -> false;
                case GRASS -> true;
                case DEAD_BUSH -> dry(biomePath);
                case BAMBOO -> biomePath.equals("ecology/tropical_forest")
                        || biomePath.equals("ecology/tropical_woodland");
                case BERRY_BUSH -> switch (biomePath) {
                    case "ecology/boreal_forest", "ecology/boreal_woodland", "ecology/montane_forest",
                            "ecology/snowy_boreal_forest", "ecology/snowy_boreal_woodland" -> true;
                    default -> false;
                };
                case TALL_GRASS, FLOWER -> !snowyForest(biomePath);
                case FERN, MOSS -> !dry(biomePath);
                case TALL_FERN, AZALEA, MUSHROOM -> !dry(biomePath) && !biomePath.equals("ecology/cold_grassland")
                        && !biomePath.equals("ecology/temperate_grassland")
                        && (kind == GroundcoverKind.MUSHROOM || !snowyForest(biomePath));
            };
        };
    }

    private static boolean dry(String biomePath) {
        return switch (biomePath) {
            case "ecology/dry_grassland", "ecology/dry_woodland", "ecology/steppe" -> true;
            default -> false;
        };
    }

    private static boolean snowyForest(String biomePath) {
        return biomePath.equals("ecology/snowy_boreal_forest") || biomePath.equals("ecology/snowy_boreal_woodland");
    }
}
