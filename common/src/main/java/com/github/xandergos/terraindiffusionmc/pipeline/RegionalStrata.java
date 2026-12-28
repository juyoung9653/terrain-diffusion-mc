package com.github.xandergos.terraindiffusionmc.pipeline;

/**
 * Profile 5. A rock mass with laterally discontinuous beds. The expensive
 * horizontal fields are sampled once on the native grid. Vertical queries
 * use three one-dimensional hashes, even when exploring a tall cliff.
 */
public final class RegionalStrata {
    public enum Rock { TUFF, STONE, ANDESITE, GRANITE }

    private final long seed;
    private final float fold, matrix, bedding, contrastScale, supply, drift;

    public static RegionalStrata at(long seed, int nativeX, int nativeZ) {
        return new RegionalStrata(seed, nativeX, nativeZ);
    }

    private RegionalStrata(long seed, int x, int z) {
        this.seed = seed;
        float province = field(seed ^ 0xaf1a5dL, x, z, 373);
        float fabric = field(seed ^ 0xbed549L, x, z, 229);
        supply = field(seed ^ 0xb98a19L, x, z, 73);
        drift = field(seed ^ 0xe4f10bL, x, z, 41);
        // A broad tilt, smaller folds and a local flexure. Do not multiply
        // elevation by horizontal noise, which exaggerates dip at altitude.
        fold = 810 * field(seed ^ 0x82169aL, x, z, 257)
                + 255 * field(seed ^ 0x500e9L, x, z, 61) + 76 * drift;
        matrix = .51f + .42f * province + .06f * supply;
        // At the massive end of the continuum an entire succession can vanish.
        bedding = smooth(.52f - fabric);
        contrastScale = (.40f + .60f * bedding) * smooth(4 * bedding);
    }

    /** Greater resistance leaves a positive ledge relative to the local matrix. */
    public float relief(float elevationMetres) {
        return Math.clamp(.5f * (strength(elevationMetres) - matrix), -.20f, .20f);
    }

    public float strength(float elevationMetres) {
        if (bedding == 0) return matrix;
        float u = (elevationMetres + fold) / 540;
        // The host varies more slowly than individual beds, so a change
        // of province need not cut vertically across the entire cliff.
        float packageIndex = u / 2.3f + supply * .65f;
        int j = (int) Math.floor(packageIndex);
        long d = 0xd1b54a32d192ed03L;
        float a = signed(mix(seed + j * d)), b = signed(mix(seed + (j + 1L) * d));
        float host = Math.clamp(matrix + .13f * bedding * (a + smooth(packageIndex - j) * (b - a)) * supply, 0, 1);
        int interval = (int) Math.floor(u);
        long bits = mix(seed ^ interval * 0x9e3779b97f4a7c15L);
        // Adjacent beds may thicken in opposite directions. Each centre stays
        // far enough from its interval ends that the matrix joins continuously.
        float centre = .5f + .21f * signed(bits) + .06f * drift;
        float width = .245f + .145f * signed(bits >>> 10)
                + .235f * supply * signed(bits >>> 20) + .12f * drift * signed(bits >>> 30)
                - .24f * (1 - bedding);
        if (width <= 0) return host;
        float distance = Math.abs((u - interval) - centre);
        width = Math.min(width, Math.min(centre, 1 - centre));
        // Round both margins, including the tip where the bed pinches out.
        float weight = smooth((width - distance) / .081f);
        float contrast = .17f + .22f * Math.abs(signed(bits >>> 40));
        if ((bits & Long.MIN_VALUE) != 0) contrast = -contrast;
        return Math.clamp(host + weight * contrastScale * contrast, 0, 1);
    }

    /** Use exactly the resistance field sampled by differential erosion. */
    public Rock rock(float elevationMetres) {
        float strength = strength(elevationMetres);
        if (strength < .30f) return Rock.TUFF;
        if (strength < .58f) return Rock.STONE;
        if (strength < .90f) return Rock.ANDESITE;
        return Rock.GRANITE;
    }

    private static float smooth(float t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static long mix(long h) {
        h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L;
        h = (h ^ h >>> 27) * 0x94d049bb133111ebL;
        return h ^ h >>> 31;
    }

    private static float signed(long h) {
        return (h & 1023) * (2f / 1023) - 1;
    }

    private static float field(long seed, int x, int z, int period) {
        int i = Math.floorDiv(x, period), j = Math.floorDiv(z, period);
        float tx = smooth((float) Math.floorMod(x, period) / period);
        float tz = smooth((float) Math.floorMod(z, period) / period);
        long dx = 0x9e3779b97f4a7c15L, dz = 0xd1b54a32d192ed03L;
        long h = seed + i * dx + j * dz;
        float a = signed(mix(h)), b = signed(mix(h + dx));
        float c = signed(mix(h + dz)), d = signed(mix(h + dx + dz));
        return (a + tx * (b - a)) * (1 - tz) + (c + tx * (d - c)) * tz;
    }
}
