package com.github.xandergos.terraindiffusionmc.world.river;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverHydraulics.Sediment;
import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverMorphology.field;
import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverMorphology.smooth;

/** V6 river margins. The centreline and its water levels are shared with V5. */
final class SurfaceRiverShore {
    static final double MAX_BANK_FACTOR = SurfaceRiverMorphology.MAX_BANK_FACTOR + .58;
    static final double MAX_MOUTH_EXTRA = 1.8;
    static final double WET_NEIGHBOUR_MARGIN = 1.75;

    private SurfaceRiverShore() { }

    record Bank(double distance, int water, double detailWeight, int ground) { }

    static Bank bank(long seed, int x, int z, int scale, double distance, double span,
                     double inside, double slope, int water, int original) {
        double outer = smooth(.12, .65, -inside);
        double inner = smooth(.05, .75, inside);
        double grade = smooth(.025, .12, slope);
        double steepWall = smooth(7 * scale, 13 * scale, original - water);
        double calm = (1 - grade) * (1 - .66 * outer) * (1 - .6 * steepWall);
        double patch = field(seed ^ 0x42414e4b5636L, x, z, scale, 15);
        double steepShelf = grade * (.10 + .25 * patch + .08 * inner) * (1 - .55 * steepWall);
        double extent = 1 + Math.max(steepShelf, calm * (.13 + .19 * patch + .11 * inner));
        double blend = smooth(0, span * extent, distance);
        // A full block at the water's own Y can hold it back. Save the raised
        // lip for steep or exposed sides and let a buried point bar reach the edge.
        double naturalLip = (.89 - .45 * inner) * smooth(.48, .77, patch);
        double lip = Math.clamp(Math.max(naturalLip, 1 - 1.34 * calm + .2 * (patch - .5)), 0, 1);
        int ground = (int) Math.round(water + lip + (original - water - lip) * blend);
        if (distance <= WET_NEIGHBOUR_MARGIN) ground = Math.max(water, ground);
        double detail = 1 - calm * (1 - smooth(1.35, 5.25 + 1.5 * inner, distance));
        return new Bank(distance, water, detail, ground);
    }

    static SurfaceRiverMorphology.Bed rapid(SurfaceRiverMorphology.Bed bed, long seed, int x, int z,
                                            int scale, double offset, double slope) {
        double force = smooth(.040, .105, slope);
        if (force == 0) return bed;
        double shoulder = Math.abs(offset);
        double side = smooth(.12, .45, shoulder) * (1 - smooth(.65, .98, shoulder));
        double shape = 2 * field(seed ^ 0x52415049445636L, x, z, scale, 9) - 1;
        double change = 1.58 * force * side * shape * Math.signum(offset);
        return new SurfaceRiverMorphology.Bed(bed.depth() + change, bed.riffle(), bed.rockLedge());
    }

    static Sediment material(long seed, int x, int z, SurfaceRiverPlan.Sample sample, int cut) {
        if (cut < 1) return Sediment.ORIGINAL;
        double patch = field(seed ^ 0x4241525636L, x, z, sample.scale(), 9);
        double inside = sample.normalizedOffset() * sample.bend();
        double grade = smooth(.025, .095, sample.slope());
        if (cut >= 2 && grade > .45 && inside < .15 && patch > .59) return Sediment.ROCK;
        if (sample.shoreDistance() < 4.5 && sample.column().groundY() - sample.shoreWater() <= 1) {
            double deposition = .36 * (1 - grade) + .32 * Math.max(0, inside);
            if (patch < deposition) return Sediment.SAND;
            if (patch > .70 && grade < .82) return Sediment.GRAVEL;
        }
        return SurfaceRiverMorphology.bankMaterial(seed, x, z, sample.scale(), cut,
                sample.slope(), sample.normalizedOffset(), sample.bend());
    }
}
