package com.github.xandergos.terraindiffusionmc.compat.streams;

/** Signed Euclidean cell-centre distance. Each external sample belongs to a single actual lake surface. */
final class LakeShoreField {
    static final int DRY = Integer.MIN_VALUE;
    private final int side;
    private final int[] levels, wet, dry;

    LakeShoreField(int side, int[] levels) {
        if (side < 1 || levels.length != Math.multiplyExact(side, side))
            throw new IllegalArgumentException("invalid lake raster");
        this.side = side;
        this.levels = levels.clone();
        wet = nearest(true);
        dry = nearest(false);
    }

    record Sample(int waterY, double signedDistance) {}

    Sample sample(int x, int z, int radius) {
        int i = z * side + x;
        boolean inside = levels[i] != DRY;
        int j = inside ? dry[i] : wet[i];
        if (j < 0) return null;
        double d = Math.hypot(x - j % side, z - j / side) - .5;
        if (d > radius) return null;
        return new Sample(inside ? levels[i] : levels[j], inside ? -d : d);
    }

    private int[] nearest(boolean findWet) {
        int n = levels.length;
        int[] owners = new int[n], result = new int[n];
        int[] seed = new int[side], envelope = new int[side], first = new int[side];
        for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) {
                int i = z * side + x;
                seed[x] = ((levels[i] != DRY) == findWet) ? i : -1;
            }
            transform(seed, 0, envelope, first, owners, z * side, 1);
        }
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) seed[z] = owners[z * side + x];
            transform(seed, x, envelope, first, result, x, side);
        }
        return result;
    }

    /** Lower envelope of integer parabolas. At ties retain the first site's Z then X. */
    private void transform(int[] seeds, int x, int[] envelope, int[] first, int[] out, int start, int stride) {
        int count = 0;
        for (int q = 0; q < side; q++) {
            if (seeds[q] < 0) continue;
            int cost = stride == 1 ? 0 : square(seeds[q] % side - x);
            int begins = 0;
            while (count > 0) {
                int p = envelope[count - 1];
                int previous = stride == 1 ? 0 : square(seeds[p] % side - x);
                begins = Math.floorDiv(square(q) + cost - square(p) - previous, 2 * (q - p)) + 1;
                if (begins > first[count - 1]) break;
                count--;
            }
            if (count == 0) begins = 0;
            if (begins < side) {
                envelope[count] = q;
                first[count++] = begins;
            }
        }
        for (int i = 0, k = 0; i < side; i++) {
            if (k + 1 < count && first[k + 1] <= i) k++;
            out[start + i * stride] = count == 0 ? -1 : seeds[envelope[k]];
        }
    }

    private static int square(int value) { return value * value; }
}
