package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Mean surface tints at one chunk centre. A chunk has sixteen horizontal biome samples. */
public record EcologyTint(int grass, int foliage, int samples) {
    public static final class Builder {
        private int count, grassRed, grassGreen, grassBlue, leafRed, leafGreen, leafBlue;

        public void add(int grass, int foliage) {
            count++;
            grassRed += (grass >> 16) & 255;
            grassGreen += (grass >> 8) & 255;
            grassBlue += grass & 255;
            leafRed += (foliage >> 16) & 255;
            leafGreen += (foliage >> 8) & 255;
            leafBlue += foliage & 255;
        }

        public EcologyTint finish() {
            if (count == 0) return null;
            return new EcologyTint(rgb(grassRed, grassGreen, grassBlue, count),
                    rgb(leafRed, leafGreen, leafBlue, count), count);
        }
    }

    /**
     * Interpolate between the four surrounding chunk centres. Missing, aquatic and
     * non-ecological samples keep their share of the local colour. Do not pull in
     * a distant land colour across water or snap an entire cell to the fallback.
     */
    public static int blend(int x, int z, boolean leaves, int local,
                            EcologyTint nw, EcologyTint ne, EcologyTint sw, EcologyTint se) {
        int dx = (x - 8) & 15, dz = (z - 8) & 15;
        int a = (16 - dx) * (16 - dz) * count(nw);
        int b = dx * (16 - dz) * count(ne);
        int c = (16 - dx) * dz * count(sw);
        int d = dx * dz * count(se);
        int remaining = 4096 - a - b - c - d;
        if (remaining == 4096) return local;
        int ca = color(nw, leaves), cb = color(ne, leaves), cc = color(sw, leaves), cd = color(se, leaves);
        if (ca == local && cb == local && cc == local && cd == local) return local;
        int result = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int channel = ((ca >> shift) & 255) * a + ((cb >> shift) & 255) * b
                    + ((cc >> shift) & 255) * c + ((cd >> shift) & 255) * d
                    + ((local >> shift) & 255) * remaining;
            result |= ((channel + 2048) >> 12) << shift;
        }
        return result;
    }

    private static int count(EcologyTint tint) { return tint == null ? 0 : tint.samples; }
    private static int color(EcologyTint tint, boolean leaves) {
        return tint == null ? 0 : leaves ? tint.foliage : tint.grass;
    }

    private static int rgb(int r, int g, int b, int count) {
        return ((r + count / 2) / count << 16) | ((g + count / 2) / count << 8) | (b + count / 2) / count;
    }
}
