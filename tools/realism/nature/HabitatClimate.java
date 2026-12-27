package com.github.xandergos.terraindiffusionmc.pipeline;

/** Access the same inland, coastal and wetland classifiers used in LocalTerrainProvider. */
public final class HabitatClimate {
    public static final int BORDER = 96;

    public static EcologyClassifier.Sample[] samples(long seed, int x, int z, int n, float[] h,
                                                     BroadEcologyClimate climate) {
        return samples(seed, x, z, n, h, climate, BORDER, 4, Boolean.getBoolean("td.audit.stands"));
    }

    public static EcologyClassifier.Sample[] samples(long seed, int x, int z, int n, float[] h,
                                                     BroadEcologyClimate climate, int border, int step,
                                                     boolean independent) {
        // Remaining marine-only halo is unavailable. Extend boundary values, then reject
        // warm lowlands in the survey. The forest simulation supplies a complete halo.
        int pad = Math.max(0, MacroBiomeContext.CONTEXT_PAD - border + 1), stride = n + pad*2;
        float[] field = new float[stride*stride];
        for (int i=0; i<stride; i++) for (int j=0; j<stride; j++)
            field[i*stride+j] = h[Math.clamp(i-pad,0,n-1)*n + Math.clamp(j-pad,0,n-1)];
        int w = n - 2*border;
        var shore = MacroBiomeContext.terrain(field,z-pad,x-pad,stride,stride,1,30,
                z+border,x+border,w,w,seed,true);
        var slopes = BiomeClassifier.computeSlopeRatio(h,n-2,n-2,30);
        var samples = new EcologyClassifier.Sample[n*n];
        for (int r=border; r<n-border; r++) for (int c=border; c<n-border; c++) {
            int wx=x+c,wz=z+r;
            if (wx%step!=0 || wz%step!=0) continue;
            int p=r*n+c, k=(r-border)*w+c-border;
            var b=climate.sample(wx,wz);
            samples[p]=EcologyClassifier.select(wx,wz,h[p],slopes[(r-1)*(n-2)+c-1],
                    b.temperature(),b.precipitation(),b.elevation(),shore.waterDistanceBlocks(k),
                    shore.openWaterFraction(k),shore.reliefSlope(k),shore.valleyPotential(k),
                    shore.marinePotential(k),shore.alpineRelief(k),independent).sample();
        }
        return samples;
    }
}
