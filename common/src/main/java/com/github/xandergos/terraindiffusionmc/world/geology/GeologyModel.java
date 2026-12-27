package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Seeded geology in TD coordinates: x/scale, (y-63)/scale, z/scale. */
public final class GeologyModel {
    public static final int ROCK_STONE = 1, ROCK_SANDSTONE = 2, ROCK_CALCITE = 3,
            ROCK_TUFF = 4, ROCK_GRANITE = 5, ROCK_DIORITE = 6, ROCK_DEEPSLATE = 7;
    public static final int ORE_COAL = 16, ORE_COPPER = 17, ORE_IRON = 18, ORE_GOLD = 19,
            ORE_REDSTONE = 20, ORE_LAPIS = 21, ORE_DIAMOND = 22;
    public static final int ANDESITE = 8, BASALT = 9, DRIPSTONE = 10, RED_SANDSTONE = 11,
            TERRACOTTA = 12, LIMESTONE = 13, SCORIA = 14, SCORCHIA = 15,
            OCHRUM = 23, VERIDIUM = 24, CRIMSITE = 25, ASURINE = 26;
    public static final int ICE = 27, SALT = 28, SULFUR = 29, GYPSUM = 30, GLOW = 31;
    /** Only used to adapt actual mod feature attempts, never placed as an additional ore. */
    public static final int ORE_ZINC = 32, ORE_EMERALD = 33;
    public static final int MIN_ROOF = 24, SEA_LEVEL = 63;
    private static final int CELL = 112, LEVEL = 92, ORE_CELL = 84;
    private final long seed;
    private final int minY, scale, profileVersion;
    private final boolean realistic;
    private final double depthScale;
    // Per-generation-pass cache. No shared mutable state or neighbor chunk reads.
    private final Map<Long, PassageTile> tiles = new LinkedHashMap<>(8, .75f, true);

    public GeologyModel(long seed, int minY) { this(seed, minY, 1, 1); }

    /** The three-argument form is the persisted V1 geology contract. */
    public GeologyModel(long seed, int minY, int scale) { this(seed, minY, scale, 1); }

    /**
     * V2 keeps the same analytic, column-local pass but selects a regional
     * lithology province before evaluating beds and passages.  Its caller must
     * persist this value with the world profile; it is never inferred at runtime.
     */
    public GeologyModel(long seed, int minY, int scale, int profileVersion) {
        this(seed, minY, scale, profileVersion, false);
    }

    /** Unexpanded worlds still need the full sequence above bedrock. Only compress buried depths. */
    public static GeologyModel realistic(long seed, int minY, int scale) {
        return new GeologyModel(seed, minY, minY == -64 ? 1 : scale, 2, true);
    }

    private GeologyModel(long seed, int minY, int scale, int profileVersion, boolean realistic) {
        if (minY < -2032 || minY > -64 || (minY & 15) != 0 || scale < 1 || scale > 6
                || profileVersion < 1 || profileVersion > 2)
            throw new IllegalArgumentException("Invalid geology floor/scale/profile: "
                    + minY + "/" + scale + "/" + profileVersion);
        this.seed = seed;
        this.minY = minY;
        this.scale = scale;
        this.profileVersion = profileVersion;
        this.realistic = realistic;
        depthScale = realistic && minY == -64 ? .34 : scale;
    }

    public Column column(int x, int z, int surfaceY) { return column(x, z, surfaceY, 12, 30); }
    public Column column(int x, int z, int surfaceY, float temperature, float waterDepthMeters) {
        return column(x, z, surfaceY, temperature, waterDepthMeters, null);
    }
    Column column(int x, int z, int surfaceY, float temperature, float waterDepthMeters, IntUnaryOperator upperBeds) {
        return new Column(x, z, surfaceY, temperature, waterDepthMeters, upperBeds);
    }
    int floor() { return minY; }

    /** A predicted exposed contact. airY is inside the conduit and can be flooded. */
    public record CaveMarker(int y, int material, int airY, boolean flooded) {}
    private record Deposit(int wall, int air, int material, int last) {}
    private static final Deposit[] NO_DEPOSITS = new Deposit[0];

    double normalizedY(int y) {
        return (y - SEA_LEVEL) / (y < SEA_LEVEL ? depthScale : scale);
    }

    // Biomes sample the same contact and water table before there is a chunk to carve.
    // Keep this path independent of the passage cache, vein construction and lake planning.
    record CaveSite(Lithology rock, double alteration, int waterY) {}

    CaveSite caveSite(int x, int z, int ground, float depth) {
        double gx = x / (double) scale, gz = z / (double) scale;
        return new CaveSite(lithology(gx, gz), alteration(gx, gz), head(gx, gz, ground, depth));
    }

    private double alteration(double x, double z) {
        return smooth(x, z, 777, 48) + .3 * smooth(x, z, 778, 11);
    }

    private int head(double x, double z, int ground, float depth) {
        double head = -166 - depth * 2.15 + smooth(x, z, 811, 700) * 52 + smooth(x, z, 812, 170) * 18;
        return Math.min(ground - MIN_ROOF - 4, (int) Math.floor(SEA_LEVEL + head * depthScale));
    }

    static int dryMineral(int host, double gy, double fracture, double alteration, float temperature, float depth) {
        if (host == ROCK_SANDSTONE && depth > 32 && alteration > .12) return SALT;
        if (host == ROCK_CALCITE && depth > 20 && alteration < -.08) return GYPSUM;
        if ((host == ROCK_TUFF || host == ROCK_GRANITE) && fracture > .53
                && alteration > -.1 && (temperature > 5 || gy < -100)) return SULFUR;
        return 0;
    }
    /** Cheap, immutable geological context for planners; inputs are normalized TD coordinates. */
    public RiverContext riverContext(double x, double y, double z) {
        Lithology here = lithology(x, z);
        double dx = lithology(x + 4, z).phase - lithology(x - 4, z).phase;
        double dz = lithology(x, z + 4).phase - lithology(x, z - 4).phase;
        return new RiverContext(here.rock(y), here.fracture(y), Math.atan2(dx, -dz));
    }
    public record RiverContext(int rock, double fracture, double faultBearing) { }
    public static boolean isOre(int material) { return material >= ORE_COAL && material <= ORE_DIAMOND; }
    public static int ore(int material) { return isOre(material) ? material : 0; }

    public final class Column {
        private final int x, z, surfaceY, waterY;
        private final Lithology lithology;
        private final Interval[] caves;
        private final Deposit[] deposits;
        private final IntUnaryOperator upperBeds;
        private final Vein[] veins;
        private final float temperature, waterDepth;
        private final double alteration;

        private Column(int x, int z, int surfaceY, float temperature, float waterDepth, IntUnaryOperator upperBeds) {
            this.x = x; this.z = z; this.surfaceY = surfaceY;
            this.upperBeds = upperBeds;
            this.temperature = temperature;
            this.waterDepth = waterDepth;
            double gx = x / (double) scale, gz = z / (double) scale;
            lithology = lithology(gx, gz);
            alteration = realistic ? alteration(gx, gz) : 0;
            // A confined aquifer responds to recharge, with lower heads in well-drained terrain.
            // The upper bound keeps each column's cap dry, including along the ocean floor.
            if (realistic) {
                waterY = head(gx, gz, surfaceY, waterDepth);
            } else {
                // Historical hydraulic head is independent of the floor and of the local hill height.
                waterY = (int) Math.floor(SEA_LEVEL + scale * (profileVersion == 1
                        ? -285 + smooth(gx, gz, 811, 700) * 24
                        : -232 + smooth(gx, gz, 811, 700) * 58
                                + smooth(gx, gz, 812, 170) * 22));
            }
            caves = intervals(x, z, surfaceY);
            veins = veins(gx, gz);
            deposits = realistic && caves.length > 0 ? deposits() : NO_DEPOSITS;
        }

        public int cavity(int y) {
            if (y <= minY + 8 || y >= surfaceY - MIN_ROOF) return 0;
            for (Interval interval : caves) {
                if (y < interval.low) return 0;
                if (y <= interval.high) return y <= waterY ? 2 : 1;
            }
            return 0;
        }

        public int waterY() { return waterY; }

        public int rock(int y) {
            if (upperBeds != null) {
                int upper = upperBeds.applyAsInt(y);
                if (upper != 0) return upper;
            }
            double gy = normalizedY(y);
            int host = lithology.rock(gy);
            if (!realistic) return host;
            double bed = gy + lithology.fold;
            int seam = Math.floorMod((int) Math.floor(bed + lithology.facies * 14), 37);
            // Thin metal-bearing alteration zones border intrusions. Keep crushable rocks sparse.
            if (seam < 3 && Math.abs(alteration) > .58 && gy < -34 && gy > -280) {
                if (host == ROCK_GRANITE || host == ROCK_DIORITE) return alteration > 0 ? CRIMSITE : ASURINE;
                if (host == ROCK_TUFF || host == ROCK_CALCITE) return alteration > 0 ? OCHRUM : VERIDIUM;
            }
            return switch (host) {
                case ROCK_SANDSTONE -> seam < 5 ? TERRACOTTA : lithology.facies > .2 ? RED_SANDSTONE : host;
                case ROCK_CALCITE -> seam < 6 ? DRIPSTONE : seam < 23 ? LIMESTONE : host;
                case ROCK_TUFF -> seam < 8 ? BASALT : lithology.facies > .4 ? SCORIA
                        : lithology.facies < -.4 ? SCORCHIA : host;
                case ROCK_GRANITE, ROCK_DIORITE -> seam < 10 ? ANDESITE : host;
                default -> host;
            };
        }

        private Deposit[] deposits() {
            ArrayList<Deposit> result = new ArrayList<>();
            for (Interval cave : caves) {
                deposit(result, cave.low, -1);
                deposit(result, cave.high, 1);
            }
            return result.isEmpty() ? NO_DEPOSITS : result.toArray(Deposit[]::new);
        }

        private int substrate(int y) {
            int upper = upperBeds == null ? 0 : upperBeds.applyAsInt(y);
            return upper != 0 ? upper : lithology.rock(normalizedY(y));
        }

        private void deposit(List<Deposit> result, int air, int step) {
            int wall = air + step;
            if (wall <= minY + 8 || wall >= surfaceY - MIN_ROOF) return;
            int host = substrate(wall);
            double gy = normalizedY(wall);
            // Evaporites need an unsaturated wall. Sulfur favours fractured, warm igneous
            // contacts. Cold near-surface caves and damp aquifer margins have other skins.
            boolean dry = Math.min(air, wall) > waterY;
            int material = 0;
            if (dry) material = temperature < -2 && surfaceY - wall < 84 * scale ? ICE
                    : dryMineral(host, gy, lithology.fracture(gy), alteration, temperature, waterDepth);
            if (material == 0) {
                if (waterDepth < 18 && Math.abs(wall - waterY) < 20 * scale && alteration > .14
                        && unit(x, z, wall, 781) < .075) material = GLOW;
                else return;
            }
            // Follow the rock into the wall, never into the passage or through another bed.
            int thickness = material == ICE || material == GLOW ? 1
                    : 1 + Math.min(2, (int) (Math.abs(alteration) * 3.2));
            int last = wall;
            for (int i = 1; i < thickness; i++) {
                int y = wall + i * step;
                if (y <= minY + 8 || y >= surfaceY - MIN_ROOF || y <= waterY
                        || cavity(y) != 0 || substrate(y) != host) break;
                last = y;
            }
            result.add(new Deposit(wall, air, material, last));
        }

        /** Only the first block of a lens is directly exposed. */
        public int lining(int y) {
            for (Deposit d : deposits) if (d.wall == y) return d.material;
            return 0;
        }

        public List<CaveMarker> caveMarkers() {
            if (deposits.length == 0) return List.of();
            List<CaveMarker> markers = new ArrayList<>();
            for (Deposit d : deposits) {
                if (material(d.wall) == d.material)
                    markers.add(new CaveMarker(d.wall, d.material, d.air, d.air <= waterY));
            }
            return markers;
        }

        public int material(int y) {
            return material(y, 0);
        }

        /** A folded upper unit must control both the visible wall and ore eligibility. */
        int material(int y, int upperHost) {
            int host = upperHost == 0 ? rock(y) : upperHost;
            double gy = normalizedY(y);
            for (Vein vein : veins) {
                if (gy >= vein.low && gy <= vein.high && acceptsHost(vein.ore, host)
                        // Block-sized mineral grains, even when a whole vein is enlarged.
                        && unit(x, z, y, vein.ore + 900) < vein.density) return vein.ore;
            }
            for (Deposit d : deposits) {
                if (y >= Math.min(d.wall, d.last) && y <= Math.max(d.wall, d.last)) return d.material;
            }
            return host;
        }
    }

    private Lithology lithology(double x, double z) {
        double phase = x * .009 - z * .006 + smooth(x, z, 76, 310) * 1.3;
        double fold = smooth(x, z, 71, 340) * 42 + smooth(x, z, 72, 100) * 13;
        double facies = smooth(x, z, 73, 220);
        // Buried lenticular intrusions interrupt the stratigraphy in three dimensions.
        double intrusion = Math.max(0, (smooth(x, z, 74, 130) - .16) * 170);
        double intrusionY = -155 + smooth(x, z, 75, 290) * 40;
        if (profileVersion == 1) return new Lithology(fold, facies, phase, intrusion, intrusionY, 1, 0);

        // A continent-sized province chooses a rock sequence; a second field moves
        // contacts without turning the result into repeated vertical stripes.
        int province = Math.min(3, (int) Math.floor((smooth(x, z, 770, 1450) + 1) * 2));
        double contact = smooth(x, z, 771, 430) * 54 + smooth(x, z, 772, 115) * 16;
        double v2Fold = fold + contact;
        double v2Intrusion = Math.max(0, (smooth(x, z, 773, 180) - .30) * 210);
        double v2IntrusionY = -168 + smooth(x, z, 774, 330) * 74;
        return new Lithology(v2Fold, facies, phase, v2Intrusion, v2IntrusionY, 2, province);
    }

    record Lithology(double fold, double facies, double phase,
                             double intrusion, double intrusionY, int profile, int province) {
        double fracture(double y) {
            double p = phase + y * .006;
            double within = p - Math.floor(p / Math.PI) * Math.PI;
            return Math.max(0, 1 - Math.min(within, Math.PI - within) * 5);
        }

        int rock(double y) {
            // Preserve V1 exactly: its coordinates and profile are part of saved-world identity.
            if (profile == 1) return legacyRock(y);
            int side = (int) Math.floor((phase + y * .0045) / Math.PI);
            double throwDepth = Math.max(0, Math.min(1, (y + 350) / 220));
            double bed = y + fold + ((side & 1) == 0 ? 18 : -18) * throwDepth;
            if (bed < -292) return ROCK_DEEPSLATE;
            if (Math.abs(y - intrusionY) < intrusion) return province == 2 ? ROCK_DIORITE : ROCK_GRANITE;
            if (fracture(y) > .965 && bed < -74) return province == 1 ? ROCK_DIORITE : ROCK_GRANITE;
            return switch (province) {
                // Continental sedimentary shelves: sandstone cap, carbonate lenses, then basement.
                case 0 -> bed > 34 ? ROCK_SANDSTONE : bed > -92 ? (Math.floorMod((int) Math.floor(bed / 19), 5) == 0 ? ROCK_CALCITE : ROCK_SANDSTONE) : bed > -190 ? ROCK_STONE : ROCK_GRANITE;
                // Karst province retains a carbonate interval but never makes it global.
                case 1 -> bed > 48 ? ROCK_CALCITE : bed > -112 ? (Math.floorMod((int) Math.floor(bed / 16), 4) == 0 ? ROCK_STONE : ROCK_CALCITE) : bed > -222 ? ROCK_STONE : ROCK_TUFF;
                // Uplift/intrusive province has thin sediment cover over mixed crystalline rock.
                case 2 -> bed > 62 ? ROCK_STONE : bed > -72 ? (Math.floorMod((int) Math.floor(bed / 23), 3) == 0 ? ROCK_DIORITE : ROCK_GRANITE) : bed > -208 ? ROCK_GRANITE : ROCK_TUFF;
                // Old basin: layered tuff/stone with a deep deepslate basement.
                default -> bed > 42 ? ROCK_STONE : bed > -125 ? (Math.floorMod((int) Math.floor(bed / 21), 4) == 0 ? ROCK_SANDSTONE : ROCK_STONE) : bed > -238 ? ROCK_TUFF : ROCK_DEEPSLATE;
            };
        }

        private int legacyRock(double y) {
            int side = (int) Math.floor((phase + y * .006) / Math.PI);
            double throwDepth = Math.max(0, Math.min(1, (y + 340) / 180));
            double bed = y + fold + ((side & 1) == 0 ? 14 : -14) * throwDepth;
            if (bed < -275) return ROCK_DEEPSLATE;
            if (Math.abs(y - intrusionY) < intrusion) return facies > 0 ? ROCK_DIORITE : ROCK_GRANITE;
            if (fracture(y) > .94 && bed < -55) return ROCK_GRANITE;
            if (bed < -195) return facies > .12 ? ROCK_TUFF : ROCK_GRANITE;
            if (bed < -140) return ROCK_STONE;
            int bedIndex = Math.floorMod((int) Math.floor(bed / 13), 7);
            if (bed < -28) return bedIndex == 0 ? ROCK_STONE : ROCK_CALCITE;
            if (bed < 28) return bedIndex < 2 ? ROCK_STONE : ROCK_SANDSTONE;
            return facies + Math.sin(bed * .04) * .11 > .05 ? ROCK_CALCITE : ROCK_SANDSTONE;
        }
    }

    public static boolean acceptsHost(int ore, int host) {
        if (ore == ORE_ZINC)
            return host == LIMESTONE || host == ROCK_CALCITE || host == DRIPSTONE || host == ASURINE;
        host = switch (host) {
            case RED_SANDSTONE, TERRACOTTA -> ROCK_SANDSTONE;
            case DRIPSTONE, LIMESTONE -> ROCK_CALCITE;
            case SCORIA, BASALT, SCORCHIA -> ROCK_TUFF;
            case ANDESITE, VERIDIUM, ASURINE -> ROCK_DIORITE;
            case CRIMSITE, OCHRUM -> ROCK_GRANITE;
            default -> host;
        };
        return switch (ore) {
            case ORE_COAL -> host == ROCK_STONE || host == ROCK_SANDSTONE || host == ROCK_CALCITE;
            case ORE_COPPER -> host == ROCK_STONE || host == ROCK_CALCITE || host == ROCK_DIORITE;
            case ORE_IRON -> host == ROCK_STONE || host == ROCK_GRANITE || host == ROCK_TUFF || host == ROCK_DIORITE;
            case ORE_GOLD -> host == ROCK_GRANITE || host == ROCK_DIORITE;
            case ORE_REDSTONE -> host == ROCK_GRANITE || host == ROCK_DEEPSLATE;
            case ORE_LAPIS -> host == ROCK_CALCITE || host == ROCK_DIORITE || host == ROCK_DEEPSLATE;
            case ORE_DIAMOND -> host == ROCK_DEEPSLATE;
            case ORE_EMERALD -> host == ROCK_GRANITE || host == ROCK_CALCITE;
            default -> false;
        };
    }

    private Interval[] intervals(int x, int z, int surfaceY) {
        List<Interval> raw = new ArrayList<>();
        double gx = x / (double) scale, gz = z / (double) scale;
        double roughness = (smooth(gx, gz, 921, 7) * .8 + smooth(gx, gz, 922, 3) * .35) * scale;
        // A corrugated cap avoids a flat horizontal roof where a conduit nears terrain.
        int roof = surfaceY - MIN_ROOF - (int) ((smooth(gx, gz, 923, 19) + 1) * 4 * scale);
        for (Segment segment : tile(gx, gz, surfaceY).segments) {
            if (x < segment.minX || x > segment.maxX || z < segment.minZ || z > segment.maxZ) continue;
            Interval interval = segment.intersectColumn(x, z, roughness);
            if (interval == null) continue;
            int low = Math.max(minY + 9, interval.low), high = Math.min(roof - 1, interval.high);
            if (low <= high) raw.add(new Interval(low, high));
        }
        raw.sort(Comparator.comparingInt(Interval::low));
        List<Interval> merged = new ArrayList<>();
        for (Interval next : raw) {
            if (!merged.isEmpty() && next.low <= merged.getLast().high + 1) {
                Interval previous = merged.removeLast();
                merged.add(new Interval(previous.low, Math.max(previous.high, next.high)));
            } else merged.add(next);
        }
        return merged.toArray(Interval[]::new);
    }

    private synchronized PassageTile tile(double x, double z, int surfaceY) {
        int cx = (int) Math.floor(x / CELL), cz = (int) Math.floor(z / CELL);
        int low = (int) Math.floor(normalizedY(minY) / LEVEL) - 1;
        int high = (int) Math.floor(normalizedY(surfaceY) / LEVEL) + 1;
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        PassageTile cached = tiles.get(key);
        if (cached != null && cached.high >= high) return cached;
        List<Segment> segments = new ArrayList<>();
        for (int gx = cx - 2; gx <= cx + 2; gx++) for (int gz = cz - 2; gz <= cz + 2; gz++) {
            for (int level = low; level <= high; level++) {
                if (!hasNode(gx, gz, level)) continue;
                Node here = node(gx, gz, level);
                Lithology geology = lithology(here.x, here.z);
                boolean carbonate = geology.rock(here.y) == ROCK_CALCITE;
                double caveField = profileVersion == 1 ? 0
                        : smooth(here.x, here.z, 843, 460)
                                + smooth(here.x, here.z, 844, 105) * .42;
                double probability = profileVersion == 1
                        ? (carbonate ? .96 : .65 + geology.fracture(here.y) * .3)
                        // Low-potential regions terminate rather than carrying a
                        // uniform conduit graph across every province.
                        : Math.max(.10, Math.min(.94, .38 + caveField * .25
                                + geology.fracture(here.y) * .38
                                + (carbonate ? .18 : 0)));
                if (realistic) probability = Math.min(.98, probability + .24);
                // Scatter/route in every direction. A single preferred outlet makes
                // merging branches rather than the old repeated x/z quadrilateral mesh.
                double angle = smooth(here.x, here.z, 841, 380) * Math.PI * 1.5
                        + unit(0, 0, level, 842) * Math.PI * 2;
                double vx = Math.cos(angle), vz = Math.sin(angle);
                Node first = null, second = null;
                double firstScore = Double.POSITIVE_INFINITY, secondScore = Double.POSITIVE_INFINITY;
                for (int ox = -1; ox <= 1; ox++) for (int oz = -1; oz <= 1; oz++) {
                    if ((ox == 0 && oz == 0) || !hasNode(gx + ox, gz + oz, level)) continue;
                    Node candidate = node(gx + ox, gz + oz, level);
                    double dx = candidate.x - here.x, dz = candidate.z - here.z;
                    double distance = Math.hypot(dx, dz), alignment = (dx*vx + dz*vz) / distance;
                    if (distance > CELL * 1.9 || alignment < -.15) continue;
                    double score = distance + CELL * .85 * (1 - alignment);
                    if (score < firstScore) {
                        second = first; secondScore = firstScore; first = candidate; firstScore = score;
                    } else if (score < secondScore) { second = candidate; secondScore = score; }
                }
                if (first != null && unit(gx, gz, level, 501) < probability)
                    passage(segments, here, first, gx, gz, level, 502, false);
                double branchChance = profileVersion == 1 ? (carbonate ? .16 : .06)
                        : Math.max(.015, (carbonate ? .13 : .035) + caveField * .055);
                if (realistic) branchChance += .12;
                if (second != null && unit(gx, gz, level, 503) < branchChance)
                    passage(segments, here, second, gx, gz, level, 504, false);
                // Inclined fractures connect different elevations; shafts no longer form a grid.
                double shaftChance = profileVersion == 1 ? .12 + geology.fracture(here.y) * .55
                        : Math.max(.025, .07 + geology.fracture(here.y) * .36 + caveField * .10);
                if (realistic) shaftChance += .11;
                if (hasNode(gx, gz, level + 1)
                        && unit(gx, gz, level, 505) < shaftChance)
                    passage(segments, here, node(gx, gz, level + 1), gx, gz, level, 506, true);
                double chamberChance = profileVersion == 1 ? (carbonate ? .28 : 0)
                        : Math.max(0, carbonate ? .12 + caveField * .10
                                : geology.rock(here.y) == ROCK_TUFF ? .035 + caveField * .025 : 0);
                if (realistic) chamberChance = .0025 + chamberChance * .32;
                if (unit(gx, gz, level, 507) < chamberChance) {
                    double radius = profileVersion == 1 ? 10 + unit(gx, gz, level, 508) * 9
                            : 7 + unit(gx, gz, level, 508) * (carbonate ? 10 : 5);
                    double aspect = profileVersion == 1 ? .45 + unit(gx, gz, level, 509) * .35
                            : .42 + unit(gx, gz, level, 509) * .30;
                    if (realistic) {
                        // Solution chambers widen into low lakes, while fractured basement opens vertically.
                        radius = (carbonate ? 11 : 7) + unit(gx, gz, level, 510) * 6;
                        aspect = carbonate ? .45 : geology.rock(here.y) == ROCK_TUFF ? .62 : 1.2;
                    }
                    segments.add(segment(here, here, radius, aspect));
                }
            }
        }
        // The wider graph halo guarantees crossing curves are found on both sides
        // of a tile edge. Keep only segments whose padded bounds touch this tile.
        double tileMinX = cx * (double) CELL * scale, tileMinZ = cz * (double) CELL * scale;
        double tileMaxX = tileMinX + CELL * scale, tileMaxZ = tileMinZ + CELL * scale;
        segments.removeIf(s -> s.maxX < tileMinX || s.minX > tileMaxX || s.maxZ < tileMinZ || s.minZ > tileMaxZ);
        PassageTile result = new PassageTile(high, List.copyOf(segments));
        tiles.put(key, result);
        if (tiles.size() > 8) tiles.remove(tiles.keySet().iterator().next());
        return result;
    }

    private boolean hasNode(int gx, int gz, int level) {
        if (profileVersion == 1) return unit(gx, gz, level, 480) > .16;
        double potential = smooth(gx * CELL, gz * CELL, 845, 520)
                + smooth(gx * CELL, gz * CELL, 846, 130) * .35;
        return unit(gx, gz, level, 480) > Math.max(.10, Math.min(.58, .29 - potential * .18));
    }

    private Node node(int gx, int gz, int level) {
        double x = gx * (double) CELL + 6 + unit(gx, gz, level, 481) * (CELL - 12);
        double z = gz * (double) CELL + 6 + unit(gx, gz, level, 482) * (CELL - 12);
        double y = level * LEVEL + (unit(gx, gz, level, 483) - .5) * 60
                - lithology(x, z).fold * .45;
        return new Node(x, y, z);
    }

    private void passage(List<Segment> out, Node a, Node b, int gx, int gz, int level, int salt, boolean shaft) {
        double dx = b.x - a.x, dz = b.z - a.z, length = Math.max(1, Math.hypot(dx, dz));
        double bend1 = (unit(gx, gz, level, salt + 20) - .5) * 64;
        double bend2 = (unit(gx, gz, level, salt + 40) - .5) * 64;
        Node c1 = new Node(a.x + dx / 3 - dz / length * bend1,
                a.y + (b.y - a.y) / 3 + (unit(gx, gz, level, salt + 60) - .5) * 24,
                a.z + dz / 3 + dx / length * bend1);
        Node c2 = new Node(a.x + dx * 2 / 3 - dz / length * bend2,
                a.y + (b.y - a.y) * 2 / 3 + (unit(gx, gz, level, salt + 80) - .5) * 24,
                a.z + dz * 2 / 3 + dx / length * bend2);
        Node previous = a;
        double phase = unit(gx, gz, level, salt + 100) * Math.PI * 2;
        for (int step = 1; step <= 8; step++) {
            double t = step / 8.0, u = 1 - t;
            Node next = new Node(u*u*u*a.x + 3*u*u*t*c1.x + 3*u*t*t*c2.x + t*t*t*b.x,
                    u*u*u*a.y + 3*u*u*t*c1.y + 3*u*t*t*c2.y + t*t*t*b.y,
                    u*u*u*a.z + 3*u*u*t*c1.z + 3*u*t*t*c2.z + t*t*t*b.z);
            Lithology geology = lithology((previous.x + next.x) / 2, (previous.z + next.z) / 2);
            int rock = geology.rock((previous.y + next.y) / 2);
            double radius = (rock == ROCK_CALCITE ? 5.6 : rock == ROCK_TUFF ? 4.0 : 2.7)
                    + geology.fracture((previous.y + next.y) / 2) * 2.6 + (1 + Math.sin(t * 7 + phase)) * 1.1;
            if (profileVersion == 2) {
                double potential = smooth((previous.x + next.x) / 2, (previous.z + next.z) / 2, 847, 180);
                radius = Math.max(1.8, radius * (.82 + potential * .18));
            }
            if (realistic) radius = Math.max(2.25, radius * .66);
            out.add(segment(previous, next, shaft ? radius * .72 : radius, shaft ? 1 : .63));
            previous = next;
        }
    }

    private Segment segment(Node a, Node b, double radius, double aspect) {
        return new Segment(world(a), world(b), radius * scale, aspect, 1.2 * scale);
    }

    private Node world(Node n) {
        return new Node(n.x * scale, SEA_LEVEL + n.y * (n.y < 0 ? depthScale : scale), n.z * scale);
    }

    private Vein[] veins(double x, double z) {
        List<Vein> result = new ArrayList<>();
        int cx = (int) Math.floor(x / ORE_CELL), cz = (int) Math.floor(z / ORE_CELL);
        for (int gx = cx - 1; gx <= cx + 1; gx++) for (int gz = cz - 1; gz <= cz + 1; gz++) {
            int ore = ORE_COAL + (int) (unit(gx, gz, 0, 661) * 7);
            double angle = unit(gx, gz, 0, 662) * Math.PI * 2;
            double dx = x - (gx * ORE_CELL + 12 + unit(gx, gz, 0, 663) * 60);
            double dz = z - (gz * ORE_CELL + 12 + unit(gx, gz, 0, 664) * 60);
            double along = dx * Math.cos(angle) + dz * Math.sin(angle);
            double across = -dx * Math.sin(angle) + dz * Math.cos(angle);
            double extent = 14 + unit(gx, gz, 0, 665) * 20;
            if (Math.abs(along) > extent) continue;
            // Winding mineralized sheets split into two strands toward their ends.
            double split = Math.max(0, along / extent) * 4;
            double center = Math.sin(along / 7 + angle) * 3;
            double distance = Math.min(Math.abs(across - center - split), Math.abs(across - center + split));
            double width = (3 + unit(gx, gz, 0, 666) * 4) * Math.sqrt(1 - along * along / (extent * extent));
            if (distance >= width) continue;
            double v = unit(gx, gz, 0, 667);
            double y = switch (ore) {
                case ORE_COAL -> -15 + v * 60;
                case ORE_COPPER -> -85 + v * 65;
                case ORE_IRON -> -160 - v * 55;
                case ORE_GOLD -> -190 - v * 55;
                case ORE_REDSTONE -> -250 - v * 55;
                case ORE_LAPIS -> -285 - v * 25;
                default -> -320 + v * 15;
            };
            y += along * .16 + smooth(x, z, 668, 27) * 7;
            double thickness = (1.3 + v * 2.5) * (1 - distance / width);
            result.add(new Vein(y - thickness, y + thickness, ore, .35 + v * .4));
        }
        return result.toArray(Vein[]::new);
    }

    private double unit(long x, long z, long level, long salt) {
        long h = seed + salt * 0x9E3779B97F4A7C15L + x * 0xC2B2AE3D27D4EB4FL
                + z * 0x165667B19E3779F9L + level * 0xD6E8FEB86659FD93L;
        h ^= h >>> 30; h *= 0xBF58476D1CE4E5B9L; h ^= h >>> 27; h *= 0x94D049BB133111EBL;
        return ((h ^ (h >>> 31)) >>> 11) * 0x1.0p-53;
    }

    private double smooth(double x, double z, long salt, double wavelength) {
        double px = x / wavelength, pz = z / wavelength;
        int ix = (int) Math.floor(px), iz = (int) Math.floor(pz);
        double fx = px - ix, fz = pz - iz;
        fx = fx * fx * (3 - 2 * fx); fz = fz * fz * (3 - 2 * fz);
        double a = unit(ix, iz, 0, salt), b = unit(ix + 1, iz, 0, salt);
        double c = unit(ix, iz + 1, 0, salt), d = unit(ix + 1, iz + 1, 0, salt);
        return ((a + (b - a) * fx) * (1 - fz) + (c + (d - c) * fx) * fz) * 2 - 1;
    }

    private record PassageTile(int high, List<Segment> segments) {}
    private record Node(double x, double y, double z) {}
    private record Interval(int low, int high) {}
    private record Vein(double low, double high, int ore, double density) {}

    /** Elliptic capsule, exact column intersection in a vertically stretched metric. */
    private static final class Segment {
        final Node a, b;
        final double radius, aspect, minX, maxX, minZ, maxZ;
        Segment(Node a, Node b, double radius, double aspect, double padding) {
            this.a = a; this.b = b; this.radius = radius; this.aspect = aspect;
            minX = Math.min(a.x, b.x) - radius - padding; maxX = Math.max(a.x, b.x) + radius + padding;
            minZ = Math.min(a.z, b.z) - radius - padding; maxZ = Math.max(a.z, b.z) + radius + padding;
        }

        Interval intersectColumn(double x, double z, double roughness) {
            double r = Math.max(radius * .6, radius + roughness);
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (Node endpoint : new Node[]{a, b}) {
                double dx = x - endpoint.x, dz = z - endpoint.z;
                double square = r*r - dx*dx - dz*dz;
                if (square >= 0) {
                    double extent = Math.sqrt(square);
                    low = Math.min(low, endpoint.y / aspect - extent);
                    high = Math.max(high, endpoint.y / aspect + extent);
                }
            }
            double dx = b.x - a.x, dy = (b.y - a.y) / aspect, dz = b.z - a.z;
            double horizontal = dx*dx + dz*dz, length = horizontal + dy*dy;
            double qx = x - a.x, qz = z - a.z, h = qx*dx + qz*dz;
            if (horizontal > 1e-9) {
                double aa = horizontal / length, bb = -2*h*dy / length;
                double cc = qx*qx + qz*qz - h*h / length - r*r;
                double discriminant = bb*bb - 4*aa*cc;
                if (discriminant >= 0) {
                    double root = Math.sqrt(discriminant);
                    double lo = (-bb - root) / (2*aa), hi = (-bb + root) / (2*aa);
                    if (Math.abs(dy) > 1e-9) {
                        double t0 = -h/dy, t1 = (length-h)/dy;
                        lo = Math.max(lo, Math.min(t0,t1)); hi = Math.min(hi, Math.max(t0,t1));
                    } else if (h < 0 || h > length) { lo = 1; hi = 0; }
                    if (lo <= hi) { low = Math.min(low,a.y/aspect+lo); high = Math.max(high,a.y/aspect+hi); }
                }
            } else if (qx*qx + qz*qz <= r*r) {
                low = Math.min(low,Math.min(a.y,b.y)/aspect); high = Math.max(high,Math.max(a.y,b.y)/aspect);
            }
            if (low > high) return null;
            int bottom = (int) Math.ceil(low*aspect), top = (int) Math.floor(high*aspect);
            return bottom <= top ? new Interval(bottom,top) : null;
        }
    }
}
