package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind;
import java.util.EnumSet;

import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.GroundcoverKind.*;

public final class PlantHabitatTest {
    public static void main(String[] args) {
        for (String name : EcologyClassifier.BIOMES) {
            String path = "ecology/" + name;
            var allowed = EnumSet.noneOf(GroundcoverKind.class);
            for (var kind : GroundcoverKind.values()) {
                if (PlantHabitat.allows(path, kind)) allowed.add(kind);
            }
            check(!allowed.contains(NONE), path);
            check(allowed.contains(CACTUS) == name.equals("desert"), path);
            check(allowed.contains(BAMBOO) == name.startsWith("tropical_"), path);
            switch (name) {
                case "glacial_highlands" -> check(allowed.isEmpty(), path);
                case "desert" -> check(allowed.equals(EnumSet.of(CACTUS, DEAD_BUSH)), path);
                case "alpine_tundra", "snowy_tundra" -> check(allowed.equals(EnumSet.of(GRASS)), path);
                default -> {
                    check(!PlantHabitat.isExtreme(path) && allowed.contains(GRASS), path);
                    if (name.startsWith("dry_") || name.equals("steppe")) {
                        check(allowed.contains(TALL_GRASS) && !allowed.contains(FERN)
                                && !allowed.contains(TALL_FERN) && !allowed.contains(MUSHROOM), path);
                    }
                    if (name.equals("cold_grassland")) {
                        check(!allowed.contains(BERRY_BUSH) && !allowed.contains(TALL_FERN), path);
                    }
                    continue;
                }
            }
            check(PlantHabitat.isExtreme(path), path);
        }
        check(PlantHabitat.allows("ecology/boreal_forest", BERRY_BUSH), "taiga berries");
        check(PlantHabitat.allows("ecology/temperate_grassland", FLOWER), "meadow flowers");
        check(PlantHabitat.allows("ecology/temperate_rainforest", TALL_FERN), "rainforest ferns");
        check(PlantHabitat.allows("ecology/reed_marsh", TALL_GRASS), "marsh sedges");
        check(PlantHabitat.allows("ecology/freshwater_swamp", FERN), "swamp ferns");
    }

    private static void check(boolean value, String site) {
        if (!value) throw new AssertionError("Unexpected groundcover in " + site);
    }
}
