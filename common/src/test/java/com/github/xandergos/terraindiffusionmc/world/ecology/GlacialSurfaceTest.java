package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;

public final class GlacialSurfaceTest {
    private static final long SEED = -4246927325587241764L;

    public static void main(String[] args) {
        for (int id = 0; id <= 23; id++) {
            if (id == 19) continue;
            var other = new EcologyClassifier.Sample(id, 0, -12, .4F, .8F);
            require(GlacialSurface.column(other, 0, 2000, SEED, 0, 0, 5).thickness() == 0);
        }
        var glacier = new EcologyClassifier.Sample(19, 0, -11, .4F, .85F);
        for (int scale = 1; scale <= 6; scale++) {
            int snow = 0, exposed = 0, fissures = 0, transitions = 0;
            for (int x = 161970; x < 162178; x++) {
                GlacialSurface.Column previous = null;
                for (int z = -158022; z < -157814; z++) {
                    float elevation = 2080 + (z + 157917) * 1.7F;
                    var ice = GlacialSurface.column(glacier, -.12F, elevation, SEED, x, z, scale);
                    require(ice.equals(GlacialSurface.column(glacier, -.12F, elevation, SEED, x, z, scale)));
                    require(ice.thickness() <= 7 && ice.cut() <= 2);
                    if (ice.cap() == GlacialSurface.Cap.ICE) exposed++;
                    if (ice.cap() == GlacialSurface.Cap.FIRN) snow++;
                    if (ice.cut() > 0) {
                        require(ice.thickness() - ice.cut() >= 2);
                        fissures++;
                    }
                    if (previous != null && previous.cap() != ice.cap()) transitions++;
                    previous = ice;
                }
            }
            require(snow > 3000 && exposed > 3000 && transitions < 9000);
            if (scale == 5) require(fissures > 50 && fissures < 5000);
        }
        System.out.println("GlacialSurfaceTest passed");
    }

    private static void require(boolean check) {
        if (!check) throw new AssertionError();
    }
}
