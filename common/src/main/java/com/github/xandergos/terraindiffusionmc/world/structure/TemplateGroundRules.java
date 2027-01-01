package com.github.xandergos.terraindiffusionmc.world.structure;

import java.util.Set;

/** Only ordinary landscaping is interchangeable. In particular, gravel is also paving. */
public final class TemplateGroundRules {
    private TemplateGroundRules() {}

    public static final Set<String> SOILS = Set.of("grass_block", "dirt", "coarse_dirt", "rooted_dirt",
            "podzol", "mycelium", "sand", "red_sand");

    public static boolean road(String path) {
        for (String part : path.split("[/_.-]")) {
            switch (part) {
                case "road", "roads", "path", "paths", "street", "streets", "terminator", "terminators" -> { return true; }
            }
        }
        return false;
    }

    public enum Action { NATIVE, KEEP, FILL }

    /** surfaceY is occupied, not the first free height returned by the heightmap. */
    public static Action action(int y, int surfaceY, boolean air, boolean protectedSurface,
                                boolean natural, boolean sturdy) {
        if (y == surfaceY && !air && (natural || protectedSurface)) return Action.KEEP;
        if (y == surfaceY + 1 && air) {
            if (protectedSurface) return Action.KEEP;
            if (natural && sturdy) return Action.FILL;
        }
        return Action.NATIVE;
    }
}
