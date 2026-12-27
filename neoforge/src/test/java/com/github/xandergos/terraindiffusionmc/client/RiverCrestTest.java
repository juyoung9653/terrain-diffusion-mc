package com.github.xandergos.terraindiffusionmc.client;

/** Standalone with JDK 21. No Minecraft bootstrap or graphics context. */
public final class RiverCrestTest {
    public static void main(String[] args) {
        require(RiverCrest.ENABLED == (args.length == 0), "client rendering switch");
        double previous = 0;
        for (int i = 1; i <= 127; i++) {
            double speed = i / 127.;
            double step = RiverCrest.step(speed);
            require(step > previous && step < .2, "bounded, faster in riffles");
            previous = step;
        }
        require(RiverCrest.step(0) == 0, "still water");
        require(RiverCrest.envelope(0, 0) == 0 && RiverCrest.envelope(1, 0) == 0, "no pop at birth or death");
        require(RiverCrest.envelope(.5f, 0) == 1 && RiverCrest.envelope(.5f, 24 * 24) == 0, "distance fade");
        for (int i = -2; i <= 2; i++) {
            float along = i / 2f;
            boolean tip = Math.abs(i) == 2;
            float alpha = RiverCrest.opacity(along, 0);
            require(tip ? alpha == 0 : alpha > .1f, "both reflection tones survive the shader cutoff");
            require(RiverCrest.opacity(along, 1) < .4f, "no opaque whitecaps");
            for (int t = 0; t < 360; t++) {
                float phase = (float) Math.toRadians(t);
                float bend = RiverCrest.bend(along, phase);
                float width = RiverCrest.halfWidth(along, phase);
                require(tip ? width == 0 : width > 0, "tapered ends");
                require(Math.hypot(.44 * along, Math.abs(bend) + width) < RiverCrest.RADIUS, "bank clearance");
                float drift = RiverCrest.bend(along, phase + .038f) - bend;
                require(Math.abs(drift) < .003, "cross-current movement below a quarter of the slowest step");
            }
        }
        System.out.println("PASS RiverCrestTest");
    }

    private static void require(boolean passed, String what) {
        if (!passed) throw new AssertionError(what);
    }
}
