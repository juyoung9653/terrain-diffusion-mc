package com.github.xandergos.terraindiffusionmc.client;

/** Standalone JDK 21 check. Integrate displacement before drag, as in LivingEntity.travel. */
public final class RiverPlayerDriftTest {
    public static void main(String[] args) {
        for (double retention : new double[] {.8F, .9F, .96F, .54600006F}) {
            band(.134, retention, .60, .75);
            band(.36, retention, .75, .90);
            band(.51, retention, .75, .90);
            band(.70, retention, .85, .95);
            band(.95, retention, .98, 1);
        }
        double last = 0;
        for (int i = 1; i <= 1000; i++) {
            double speed = i / 1000.;
            double floating = RiverPlayerDrift.fraction(speed, false, 1);
            require(floating > last && (i == 1 || floating - last <= .0005), "continuous current response");
            last = floating;
            double shallow = RiverPlayerDrift.fraction(speed, true, .25);
            double waist = RiverPlayerDrift.fraction(speed, true, .5);
            double deep = RiverPlayerDrift.fraction(speed, true, 1);
            require(shallow < waist && waist < deep && deep < floating, "footing and immersion");
            require(deep == RiverPlayerDrift.fraction(speed, true, 2), "fully submerged");
        }
        require(RiverPlayerDrift.fraction(.14, true, 1) < .02, "weak current with feet planted");
        require(RiverPlayerDrift.fraction(.95, true, .5) > .20, "shallow rapids");
        for (double invalid : new double[] {0, -1, Double.NaN, 1.01})
            require(RiverPlayerDrift.impulseScale(invalid, false, 1, .8) == 0, "invalid flow");

        double speed = .7;
        double afloat = RiverCrest.step(speed) * RiverPlayerDrift.fraction(speed, false, 1);
        double landed = .8 * afloat + speed * RiverPlayerDrift.impulseScale(speed, true, .5, .8);
        require(.8 * afloat < landed && landed < afloat, "no abrupt stop on landing");
        require(RiverPlayerDrift.impulseScale(speed, false, 0, .8) == 0, "no push on leaving the water");
        double x = 0, z = 0;
        // Diagonal current and opposing input. Both axes retain their own momentum.
        double scale = RiverPlayerDrift.impulseScale(speed, false, 1, .8);
        for (int i = 0; i < 100; i++) {
            x = .8 * x - .6 * speed * scale + .02;
            z = .8 * z + .8 * speed * scale;
        }
        require(Math.abs(x + .6 * afloat - .10) < 1e-9 && Math.abs(z - .8 * afloat) < 1e-9,
                "steering remains additive");
        reentry();
        System.out.println("PASS RiverPlayerDriftTest");
    }

    private static void reentry() {
        for (double speed : new double[] {.134, .43, .7, .95}) {
            double crest = RiverCrest.step(speed);
            double base = RiverPlayerDrift.impulseScale(speed, false, .1, .8);
            for (double motion : new double[] {-.1, 0, crest, 3 * crest}) {
                require(RiverPlayerDrift.impulseScale(speed, false, .1, .8, motion, .2) == base,
                        "no rebound from rest, upstream motion or external boost");
            }
            double motion = .4 * crest;
            double recovered = RiverPlayerDrift.impulseScale(speed, false, .1, .8, motion, .2);
            double fading = RiverPlayerDrift.impulseScale(speed, false, .1, .8, motion, .1);
            require(recovered > fading && fading > base && motion + recovered * speed <= crest,
                    "bounded recovery on descent");
            require(RiverPlayerDrift.impulseScale(speed, false, .1, .8, motion, 0) == base,
                    "steering and level swimming keep the ordinary impulse");
            require(RiverPlayerDrift.impulseScale(speed, false, .5, .8, motion, .2) == base,
                    "no rebound at depth");
            require(RiverPlayerDrift.impulseScale(speed, true, .1, .8, motion, .2)
                    == RiverPlayerDrift.impulseScale(speed, true, .1, .8), "unchanged when standing");
            require(RiverPlayerDrift.impulseScale(speed, false, 0, .8, motion, .2) == 0,
                    "no impulse in air");
        }
        require(RiverPlayerDrift.impulseScale(0, false, .1, .8, .04, .2) == 0, "no marked flow");
    }

    private static void band(double speed, double retention, double min, double max) {
        double move = 0;
        double impulse = speed * RiverPlayerDrift.impulseScale(speed, false, .5, retention);
        for (int tick = 0; tick < 400; tick++) move = retention * move + impulse;
        double ratio = move / RiverCrest.step(speed);
        require(min <= ratio && ratio <= max, "idle displacement at " + speed + " was " + ratio);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
