package dev.juyoung.bettercubiclod;

/** Voxy 0.2.12 stores signed 8-bit Y for 32-block nodes at LOD 0. */
public final class VoxyHeight {
    private VoxyHeight() {}

    public static boolean canIngest(int sectionY, boolean placeholder) {
        int nodeY = sectionY >> 1;
        return !placeholder && nodeY >= Byte.MIN_VALUE && nodeY <= Byte.MAX_VALUE;
    }

    // Each root node spans 16 LOD 0 nodes. Both endpoints are inclusive.
    public static int minRoot(int min) {
        return Math.max(min, Byte.MIN_VALUE >> 4);
    }

    public static int maxRoot(int max) {
        return Math.min(max, Byte.MAX_VALUE >> 4);
    }
}
