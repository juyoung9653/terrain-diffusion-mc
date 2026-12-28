package com.github.xandergos.terraindiffusionmc.world.river;

import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverHydraulics.Sediment;
import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverMorphology.field;
import static com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverMorphology.smooth;

/** Cross-sections, scour and deposits inside the existing river network. */
final class SurfaceRiverChannel {
    static final double MOUTH_WIDTH = 2.65;
    static final double MAX_POOL_WIDTH = 1.6;
    static final double MAX_ROCK_WIDTH = 1.3;
    static final double MAX_SPUR_WIDTH = 2.2;
    private SurfaceRiverChannel() { }

    record Junction(double x, double z, double dx, double dz, double length, double width) {
        double deposit(int bx, int bz) {
            double rx = bx - x, rz = bz - z;
            double along = (rx * dx + rz * dz) / length;
            double side = (rx * dz - rz * dx) / width;
            double distance = Math.hypot(along - .68, side);
            return (1 - smooth(.30, 1, distance)) * smooth(-.12, .35, along);
        }
    }

    record Bed(double depth, double riffle, boolean rock, double deposit, double turn) { }

    static double pool(double upstream, double slope, double fromStart, int scale) {
        double grade = smooth(.055, .22, upstream - slope);
        double reach = fromStart / Math.sqrt(scale);
        return grade * smooth(0, 2.75, reach) * (1 - smooth(5, 14, reach));
    }

    private static double rockField(long seed, int x, int z, int scale) {
        return field(seed ^ 0x524f434b5637L, x, z, scale, 10);
    }

    private static double obstruction(long seed, int x, int z, int scale, double slope, double side) {
        double preferred = field(seed ^ 0x534944455637L, x, z, scale, 32);
        double onSide = smooth(.015, .14, Math.signum(side) * (preferred - .5));
        return smooth(.060, .19, slope) * smooth(.50, .78, rockField(seed, x, z, scale)) * onSide;
    }

    static double rapidWidth(long seed, int x, int z, int scale, double width,
                             double slope, double side, double pool) {
        double unit = Math.sqrt(scale);
        double narrowing = Math.min(MAX_ROCK_WIDTH * unit, .25 * width);
        if (width <= 2.65 || slope <= .060) return MAX_POOL_WIDTH * unit * pool;
        return MAX_POOL_WIDTH * unit * pool - narrowing * obstruction(seed, x, z, scale, slope, side);
    }

    // V8. Offset each drop across the current, not along it. A given elevation
    // and lateral position use one threshold for the whole reach. Keep the
    // nearest raster cell of the centreline and every whole-Y endpoint fixed.
    static double rapid(double slope) {
        return smooth(.035, .073, slope);
    }

    static int rapidWater(long seed, int scale, double gradeY, double slope, double cross, double confluence) {
        double across = Math.abs(cross) - .71;
        double fraction = gradeY - Math.floor(gradeY);
        if (across <= 0 || fraction <= .10 || fraction >= .90 || slope <= .035)
            return (int) Math.round(gradeY);
        double lateral = Math.copySign(across, cross) / Math.sqrt(scale);
        double level = Math.floor(gradeY);
        double tilt = SurfaceRiverHydraulics.noise(seed ^ 0x4c495038L, level, 0) < .5 ? -.76 : .76;
        double ribs = SurfaceRiverHydraulics.noise(seed ^ 0x52494238L, lateral * .34, level);
        double shift = tilt * lateral + (ribs - .5) * 3.1 * smooth(0, 2.3, across);
        // Let the two water sheets meet at their shared level on a junction bar.
        double bound = Math.clamp(.5 * (1 - slope), 0, .4);
        double weight = rapid(slope) * (1 - smooth(.18, .76, confluence));
        return (int) Math.round(gradeY + weight * Math.clamp(shift * slope, -bound, bound));
    }

    /** One field ties exposed spurs to submerged rock and the intervening scours. */
    static double rockRelief(long seed, int x, int z, int scale) {
        return 2 * smooth(.22, .78, field(seed ^ 0x5350555238L, x, z, scale, 5)) - 1;
    }

    // The same outcrop pinches the water and steepens the exposed bank.
    // Stay inside the existing spur inset and unused mouth allowance.
    static double inlandWidth(double width, int scale, double relief) {
        return -relief * Math.min(.18 * width, 1.25 * Math.sqrt(scale));
    }

    static double bendWidth(double width, int scale, double shift, double inside) {
        double strength = smooth(.12, .90, Math.abs(inside));
        double bound = Math.min(.18 * width, 1.25 * Math.sqrt(scale));
        return Math.max(-bound, shift * (1 - .60 * strength)
                - bound * .65 * strength * Math.max(0, inside));
    }

    static SurfaceRiverShore.Bank inlandBank(long seed, int x, int z, int scale, double distance, double span,
                                             double shift, double shape, double inside, double relief,
                                             double slope, double gradeY, int original) {
        int water = (int) Math.round(gradeY);
        double wall = smooth(4 * scale, 10 * scale, original - water);
        double exposure = relief - .75 * inside + .35 * smooth(.01, .035, slope);
        double shelter = Math.clamp(.5 - .48 * exposure, 0, 1);
        // On depositional banks leave a shelf at water level before climbing.
        // Give a high valley wall more room to rejoin the original surface.
        double toe = shelter * (1 - .8 * wall) * Math.min(1.8 * Math.sqrt(scale), .22 * span);
        double extent = Math.clamp(shape + .15 + .15 * shelter + .45 * wall, .85, SurfaceRiverShore.MAX_BANK_FACTOR);
        // Fade out the short outcrops before they can wrinkle the valley wall.
        double back = distance + shift * smooth(1.25, .55 * span, distance);
        // On low floodplains a point bar can spread farther than its waterline.
        // Let broad patches of old ground interrupt the higher contours, but
        // keep both the toe and the steep valley profile in place.
        double blend = smooth(toe, span * extent, back);
        double plain = (1 - smooth(3, 5, original - water)) * (1 - smooth(.015, .035, slope));
        double bench = smooth(.30 * span, 1.58 * span, back);
        double spread = plain * (.15 + .5 * shelter) * smooth(.34 * span, .68 * span, back);
        blend -= Math.clamp(blend - bench, 0, .35) * spread;
        // Follow the unrounded grade near a drop. Raising the rounded upper
        // water level again would put a two-block wall beside the lower pool.
        double lip = gradeY + .74 * (1 - shelter);
        double height = lip + (original - lip) * blend;
        // Raise the coarse margin behind the waterline, leaving the finer
        // shallows low. A strong bend can also build an exposed bar.
        if (plain > 0 && original > water + 1 && height < water + .5 && distance > SurfaceRiverShore.WET_NEIGHBOUR_MARGIN) {
            double foot = smooth(SurfaceRiverShore.WET_NEIGHBOUR_MARGIN, 4 * Math.sqrt(scale), distance);
            double fines = 1 - smooth(.26, .70, shoalPatch(seed, x, z, scale) - .18 * inside);
            double sand = fines * (1 - smooth(.18, .55, inside));
            height += .25 * plain * foot * (.85 - .6 * sand);
        }
        int ground = (int) Math.round(height);
        if (distance <= SurfaceRiverShore.WET_NEIGHBOUR_MARGIN)
            ground = Math.clamp(ground, water, (int) Math.round(gradeY + .85));
        return new SurfaceRiverShore.Bank(distance, water, smooth(1.75, 4 + toe, distance), ground);
    }

    /** Sheltered pockets keep their sand, even in a tightly confined valley. */
    static boolean valleyRock(long seed, int x, int z, int scale, double confinement, double deposit) {
        double exposure = smooth(1.10, 1.20, confinement) * (1 - .8 * deposit);
        return exposure * rockRelief(seed, x, z, scale) > .20;
    }

    static double spurWidth(double width, double slope, int scale, double pool, double relief, double gradeY) {
        double unit = Math.sqrt(scale);
        double strength = rapid(slope) * smooth(2.65, 4.8, width);
        double intrusion = Math.min(MAX_SPUR_WIDTH * unit, .37 * width);
        double spur = relief > 0 ? -intrusion * relief : -.95 * unit * relief;
        double change = Math.min(MAX_POOL_WIDTH * unit, MAX_POOL_WIDTH * unit * pool + strength * spur);
        if (slope <= .060) return change;
        // Vanilla flow can refill the low side of an oblique lip. Pinch the
        // shoulders just below it, then give the water room in the next pool.
        double phase = gradeY + Math.min(.32, 1.45 * slope);
        double distance = Math.abs(phase - Math.floor(phase) - .5);
        double throat = 1 - smooth(.08, Math.min(.46, 4 * slope), distance);
        // Closely spaced drops and existing rock spurs need little extra narrowing.
        double pinch = strength * throat * (1 - smooth(.13, .20, slope * (1 + Math.max(0, relief))));
        double shoulder = Math.min(change, -intrusion * (.86 + .13 * relief));
        return change + pinch * (shoulder - change);
    }

    static Bed rapidBed(Bed bed, double rapid, double relief, double offset) {
        double side = Math.abs(offset);
        double shoulder = smooth(.09, .60, side);
        double rock = rapid * Math.max(0, relief) * shoulder;
        double scour = rapid * Math.max(0, -relief) * (1 - smooth(.54, 1, side));
        double depth = bed.depth - 2.45 * rock + 1.9 * scour - .5 * rapid * relief;
        return new Bed(depth, Math.clamp(bed.riffle + .43 * rock - .46 * scour, -1, 1),
                bed.rock || rock > .34, bed.deposit, bed.turn - .18 * Math.signum(offset) * rock);
    }

    static SurfaceRiverShore.Bank rapidBank(SurfaceRiverShore.Bank bank, double rapid, double relief,
                                            double span, int original, double gradeY) {
        double distance = bank.distance();
        double strength = rapid * (1 - smooth(1.5, span, distance));
        // Keep the submerged spur broad at the toe. Recover the full rock
        // relief behind the first row instead of raising a wall in the water.
        double rise = rapid <= rapid(.060) ? 1 : smooth(.32, 3.0, distance);
        double lip = gradeY + .42 + .30 * rise + (.55 + 1.05 * rise) * relief;
        double blend = smooth(.4 * (1 - rise), span * (1.08 - .20 * relief), distance);
        double ledge = lip + (original - lip) * blend;
        int ground = (int) Math.round(bank.ground() + strength * (ledge - bank.ground()));
        if (distance <= SurfaceRiverShore.WET_NEIGHBOUR_MARGIN) ground = Math.max(bank.water(), ground);
        return new SurfaceRiverShore.Bank(distance, bank.water(), bank.detailWeight() * (1 - .75 * strength), ground);
    }

    static Bed bed(long seed, int x, int z, int scale, double width, double openWidth, double confinement,
                   double slope, double distance, double offset, double turn, double pool,
                   double confluence, double mouth) {
        double riffle = 1 - 2 * field(seed ^ 0x524946464c45L, x, z, scale, 23);
        double patch = field(seed ^ 0x4241525637L, x, z, scale, 14);
        double bend = Math.clamp(turn * 2.45, -1, 1);
        double axis = -.44 * bend;
        double lateral = Math.abs(offset - axis) / (1 - Math.signum(offset - axis) * axis);
        double section = Math.hypot(lateral, Math.sqrt(Math.max(0, distance * distance - offset * offset)));
        double shoulder = smooth(.12, 1, section);
        double core = (1.75 + openWidth * .22 + Math.min(1.15, 5 * slope)) * Math.sqrt(confinement);
        double depth = (core - (1.35 + .40 * Math.min(1, width / 7)) * riffle) * (1 - shoulder * shoulder);
        depth += 2.4 * pool * (1 - shoulder);

        double inside = Math.signum(bend) * offset;
        double side = Math.abs(offset);
        double innerBar = Math.abs(bend) * smooth(.13 + .23 * patch, .65 + .19 * patch, inside) * (.70 + .50 * patch);
        double point = Math.max(confluence * (.66 + .40 * patch),
                mouth * smooth(.25, .78, side) * (.60 + .55 * patch));
        double deposit = Math.clamp(Math.max(innerBar, point) * smooth(.27, .54, distance), 0, 1);
        double toe = Math.min(depth, .88 + .94 * patch);
        depth += (toe - depth) * smooth(.10, .73, deposit);

        double rock = width > 2.65 && slope > .060 ? obstruction(seed, x, z, scale, slope, offset) : 0;
        double rockSide = rock * smooth(.26, .70, side);
        depth -= 2.6 * rockSide;
        double steer = -.22 * Math.signum(offset) * rockSide * (1 - .55 * confluence);
        return new Bed(depth, Math.clamp(riffle + .46 * rockSide - .72 * pool, -1, 1),
                rockSide > .34, deposit, steer);
    }

    static Sediment material(long seed, int x, int z, SurfaceRiverPlan.Sample sample, int depth, double speed) {
        if (sample.mouth() != null) {
            if (sample.column().groundY() == sample.column().originalGroundY()) return Sediment.ORIGINAL;
            if (sample.mouth().sand(seed, x, z, sample.scale(), sample.normalizedOffset())) return Sediment.SAND;
        }
        if (sample.rockLedge()) return Sediment.ROCK;
        if (sample.variedBanks() && depth <= 2 && Math.abs(sample.normalizedOffset()) > .52)
            return shoal(seed, x, z, sample);
        double patch = field(seed ^ 0x5345445637L, x, z, sample.scale(), 7);
        if (sample.rapids() && patch > .40 && patch < .66 && sample.deposition() < .27)
            return Sediment.GRAVEL;
        double energy = Math.clamp(.59 * speed + .36 * smooth(.025, .16, sample.slope()), 0, 1);
        double rock = (.14 + .76 * smooth(.065, .20, sample.slope())) * (1 - .52 * sample.deposition());
        if (sample.slope() > .065 && patch < rock) return Sediment.ROCK;
        double fines = Math.clamp(.47 + .70 * sample.deposition() - .47 * energy
                + (depth <= 2 ? .12 : -.04), 0, .92);
        if (patch < fines) {
            return patch < .13 && energy < .35 && depth >= 2 ? Sediment.CLAY : Sediment.SAND;
        }
        return patch > .69 && energy > .47 ? Sediment.ROCK : Sediment.GRAVEL;
    }

    static double shoalPatch(long seed, int x, int z, int scale) {
        return field(seed ^ 0x5345445637L, x, z, scale, 5);
    }

    /** Carry patches of fines and gravel through the waterline into the shallows. */
    private static Sediment shoal(long seed, int x, int z, SurfaceRiverPlan.Sample sample) {
        double patch = shoalPatch(seed, x, z, sample.scale());
        double shelter = sample.normalizedOffset() * sample.bend() + sample.deposition();
        double energy = smooth(.015, .13, sample.slope());
        if (patch < .43 + .22 * shelter - .25 * energy) return Sediment.SAND;
        if (patch > .82 - .23 * energy + .10 * shelter) return Sediment.ROCK;
        return Sediment.GRAVEL;
    }

    static Sediment bankMaterial(long seed, int x, int z, SurfaceRiverPlan.Sample sample, int cut) {
        if (sample.exposedRock()) return Sediment.ROCK;
        if (cut >= 1 && sample.mouth() != null
                && sample.mouth().sand(seed, x, z, sample.scale(), sample.normalizedOffset())) return Sediment.SAND;
        if (cut >= 1 && sample.rockLedge()) return Sediment.ROCK;
        if (sample.variedBanks() && cut >= 1 && sample.column().groundY() <= sample.shoreWater() + 1) {
            double apron = field(seed ^ 0x42414e4b38L, x, z, sample.scale(), 5);
            if (sample.shoreDistance() < 3.8 * smooth(.32, .76, apron) + sample.deposition())
                return shoal(seed, x, z, sample);
            return Sediment.ORIGINAL;
        }
        if (cut >= 1 && sample.rapids() && sample.deposition() < .27) {
            double patch = field(seed ^ 0x42414e4b38L, x, z, sample.scale(), 5);
            if (patch < .40) return sample.shoreDistance() < 2 ? Sediment.GRAVEL : Sediment.COARSE_DIRT;
            if (patch > .65) return Sediment.ORIGINAL;
        }
        if (cut >= 1 && sample.deposition() > .27) {
            double patch = field(seed ^ 0x5345445637L, x, z, sample.scale(), 7);
            return patch < .44 + .43 * sample.deposition() ? Sediment.SAND : Sediment.GRAVEL;
        }
        return SurfaceRiverShore.material(seed, x, z, sample, cut);
    }
}
