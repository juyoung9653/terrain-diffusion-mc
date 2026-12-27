package com.github.xandergos.terraindiffusionmc.world.geology;

/** Heights refer to the first unoccupied block above the landing. */
public final class SpringOutlet {
    private SpringOutlet() {}

    public static boolean suppress(int springY, int groundY, int surfaceY) {
        return surfaceY == groundY && springY - groundY > 8;
    }
}
