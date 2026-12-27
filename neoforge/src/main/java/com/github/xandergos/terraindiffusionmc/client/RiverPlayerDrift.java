package com.github.xandergos.terraindiffusionmc.client;

/** Drift at rest, in blocks per tick before Minecraft moves and damps the player. */
final class RiverPlayerDrift {
    private RiverPlayerDrift() { }

    static double fraction(double speed, boolean grounded, double immersion) {
        // Normalised river speed, independent of the player's own velocity or input.
        if (!grounded) return .60 + .40 * speed + .10 * speed * (1 - speed);
        double depth = Math.clamp(immersion, 0, 1);
        return .68 * speed * speed * (.20 + .80 * depth * depth);
    }

    static double impulseScale(double speed, boolean grounded, double immersion, double retention) {
        return impulseScale(speed, grounded, immersion, retention, 0, 0);
    }

    static double impulseScale(double speed, boolean grounded, double immersion, double retention,
                               double downstream, double descent) {
        if (!(speed > 0 && speed <= 1 && immersion > 0 && retention >= 0 && retention < 1)) return 0;
        double crest = RiverCrest.step(speed);
        double target = crest * fraction(speed, grounded, immersion);
        // v[n+1] = retention * v[n] + impulse. Replace only the current lost to drag.
        double impulse = target * (1 - retention);
        if (!grounded && descent > 0 && downstream > 0 && retention > 0) {
            // Holding jump briefly carries the feet clear of the water. On the way
            // back in, recover momentum as the surface catches the player. Fade
            // before mid-body depth and as the descent slows. Never brake a push.
            double contact = Math.clamp((.5 - immersion) / .2, 0, 1) * Math.min(1, descent / .2);
            double headroom = Math.min(crest, target / retention) - downstream - impulse;
            impulse += contact * retention * Math.clamp(headroom, 0, downstream);
        }
        return impulse / speed;
    }
}
