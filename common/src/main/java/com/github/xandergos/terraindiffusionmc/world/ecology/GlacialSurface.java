package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;

import static com.github.xandergos.terraindiffusionmc.world.ecology.FeatureEcologyMath.broadPatch;

/** A shallow ice mantle on natural glacial terrain. All fields use absolute coordinates. */
final class GlacialSurface {
    enum Cap { BEDROCK, MORAINE, FIRN, ICE, FISSURE }
    record Column(Cap cap, int thickness, int cut) { }
    private static final Column BARE = new Column(Cap.BEDROCK, 0, 0);
    private static final Column RUBBLE = new Column(Cap.MORAINE, 1, 0);

    private GlacialSurface() { }

    static Column column(EcologyClassifier.Sample climate, float retention, float elevation,
                         long seed, int x, int z, int scale) {
        // The classifier already accounts for relief over a wider area than a
        // single cliff face. A very cold but level tundra must remain tundra.
        if (climate.biomeId() != 19 || climate.temperature() > -8 || elevation <= 0) return BARE;
        float slope = climate.slope();
        float basin = broadPatch(seed ^ 0x494345464C4FL, x, z, 12 + 7 * scale);
        float wind = broadPatch(seed ^ 0x4649524EL, x, z, 7 + 2 * scale);
        float cold = Math.clamp((-8 - climate.temperature()) / 3, 0, 1);
        // Steep rock ribs shed snow. Shaded hollows retain a thicker, whiter cap.
        float balance = .23F + .34F * cold + .60F * basin + .25F * retention
                - .33F * slope - .14F * wind;
        if (balance < .06F || slope > 2.3F) return BARE;
        if (balance < .17F) return slope < .85F ? RUBBLE : BARE;
        int depth = 2 + (int) (Math.clamp(balance, 0F, 1F) * Math.min(5, scale + 1));

        // Broken transverse seams follow local height contours. Vary their
        // spacing along the slope and stop them in unstrained accumulation snow.
        float strain = broadPatch(seed ^ 0x53545241494EL, x, z, 14 + 3 * scale);
        double phase = elevation / 47.0 + 2.4 * basin + .32 * wind;
        double distance = Math.abs(phase - Math.rint(phase));
        if (depth >= 4 && slope > .24F && strain > .43F && distance < .055) {
            int cut = distance < .025 && strain > .60F ? 2 : 1;
            return new Column(Cap.FISSURE, depth, cut);
        }
        boolean snow = .56F * wind + .34F * strain + .26F * retention - .15F * slope > .31F;
        return new Column(snow ? Cap.FIRN : Cap.ICE, depth, 0);
    }
}
