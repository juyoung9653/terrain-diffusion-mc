package com.github.xandergos.terraindiffusionmc.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** Pure bounded planning. Hints affect order, never acceptance or absence claims. */
public final class FastLocateSearch {
    public static final int DEFAULT_RADIUS = 32768, MAX_RADIUS = 131072;
    public static final int TILE_LIMIT = 256, START_LIMIT = 128, PATCH_LIMIT = 81;
    public static final int REGION_LIMIT = 8192, REGIONS_PER_PATCH = 128, REGION_BATCH = 32;
    public static final int DEFAULT_SECONDS = 300, MAX_SECONDS = 1800, PATCH_BATCH = 9;
    public record Point(int x, int z) {
        public Point quart() { return new Point(Math.floorDiv(x, 4) * 4, Math.floorDiv(z, 4) * 4); }
        public Point tile(int size) { return new Point(Math.floorDiv(x, size) * size, Math.floorDiv(z, size) * size); }
        public long distanceSquared(Point other) {
            long dx = (long) x - other.x, dz = (long) z - other.z;
            return dx * dx + dz * dz;
        }
    }
    public record Candidate(Point point, int score, int sector) { }

    /** A binary positive can be verified before ranking finishes when no later probe can outrank it. */
    static boolean guaranteedFirst(Candidate best, Point origin, java.util.stream.Stream<Point> remaining) {
        long distance = best.point().distanceSquared(origin);
        return best.score() == 1 && remaining.allMatch(other -> other.distanceSquared(origin) > distance);
    }

    public record ColumnMatch<B>(int y, B biome) { }

    /** A column can produce one surface label and zero or more cave labels. */
    public static <B> ColumnMatch<B> findBiomeHeight(int[] heights, int highest, boolean wantsCaves,
            Predicate<B> isCave, Set<B> accepted, IntFunction<B> exact) {
        B highBiome = null;
        for (int n = 0; n < heights.length; n++) {
            int y = heights[n];
            B biome = y == highest && highBiome != null ? highBiome : exact.apply(y);
            if (accepted.contains(biome)) return new ColumnMatch<>(y, biome);
            if (!wantsCaves) {
                if (!isCave.test(biome)) return null;
                if (n == 0 && y != highest) {
                    // Deep origins can traverse many cave layers before reaching the surface.
                    // A nonmatching surface rules out the whole column. For a matching surface
                    // keep the original Y order so visitors get the first matching height.
                    highBiome = exact.apply(highest);
                    if (!isCave.test(highBiome) && !accepted.contains(highBiome)) return null;
                }
            }
        }
        return null;
    }

    public record BiomeSample<D>(Point point, int y, D column) { }
    record StoredPoint(Point point, int y) { }
    private record SampleArea<B>(B biome, Point area) { }
    public record ProbeHint<B>(Point point, B biome) { }
    record SurveyKey(Point origin, int y, int radius, int tileSize) { }

    /** One geometry per scoped BiomeSamples. A job edits a private copy and publishes it
     * only on normal completion. No tile maps, planner, tasks or server references. */
    static final class SurveyCursor<B, D> {
        final SurveyKey key;
        final LinkedHashMap<B, BiomeSample<D>> rows = new LinkedHashMap<>(); // one exact column per confirmed ID
        final LinkedHashMap<B, StoredPoint> stored = new LinkedHashMap<>(); // positions only, always re-read
        long next;
        long overviewRound;
        long storedRound;
        // Same source/provider/generation AND same rectangle. Immutable, coarse-only;
        // exact source and stored rows are still verified on every invocation.
        private Object overview;

        <T> T overview(Class<T> type) { return type.cast(overview); }
        void rememberOverview(Object overview) { this.overview = overview; }

        SurveyCursor(SurveyKey key, SurveyCursor<B, D> prior) {
            this.key = key;
            if (prior != null && prior.key.equals(key)) {
                next = prior.next; overviewRound = prior.overviewRound; storedRound = prior.storedRound;
                rows.putAll(prior.rows); stored.putAll(prior.stored);
                overview = prior.overview;
            }
        }
    }

    /** Stores only a single exact terrain column for each regional observation. */
    public static final class BiomeSamples<B, D> {
        private static final int LIMIT = 1024;
        private final LinkedHashMap<SampleArea<B>, BiomeSample<D>> samples = new LinkedHashMap<>();
        SurveyCursor<B, D> lastSurvey; // replaced/read on server thread only
        // Source/provider/generation-scoped alongside the exact columns. A key is the
        // complete clipped probe grid (including its bounds); never cache a target score,
        // native climate buffer, or inference future. At most two full searches of 3x3 grids.
        private final LinkedHashMap<List<Point>, List<ProbeHint<B>>> patches = new LinkedHashMap<>(16, .75f, true);

        List<ProbeHint<B>> hints(List<Point> grid) { return patches.get(grid); }

        void rememberHints(List<Point> grid, List<ProbeHint<B>> labels) {
            patches.put(List.copyOf(grid), List.copyOf(labels));
            if (patches.size() > 2 * PATCH_LIMIT) patches.pollFirstEntry();
        }

        public void remember(B biome, Point point, int y, Supplier<D> column) {
            var key = new SampleArea<>(biome, point.tile(512));
            if (samples.containsKey(key)) return;
            samples.put(key, new BiomeSample<>(point, y, column.get()));
            if (samples.size() > LIMIT) samples.pollFirstEntry();
        }

        public BiomeSample<D> nearest(Set<B> accepted, Point origin, int radius) {
            BiomeSample<D> nearest = null;
            long distance = Long.MAX_VALUE;
            for (var entry : samples.entrySet()) {
                var sample = entry.getValue();
                if (!accepted.contains(entry.getKey().biome()) || !inside(sample.point(), origin, radius)) continue;
                long d = sample.point().distanceSquared(origin);
                if (d < distance) { nearest = sample; distance = d; }
            }
            return nearest;
        }

        /** Snapshot at most one in-range exact column per target before admitting any native work. */
        List<BiomeSample<D>> nearestEach(Set<B> accepted, Point origin, int radius) {
            var nearest = new LinkedHashMap<B, BiomeSample<D>>();
            samples.forEach((key, sample) -> {
                if (accepted.contains(key.biome()) && inside(sample.point(), origin, radius))
                    nearest.merge(key.biome(), sample, (a, b) ->
                            a.point().distanceSquared(origin) <= b.point().distanceSquared(origin) ? a : b);
            });
            return List.copyOf(nearest.values());
        }
    }

    /** Middle and outer distance bands get an early turn after the local batch. */
    static List<Integer> distanceBatches(int count) {
        List<Integer> order = new ArrayList<>();
        order.add(0);
        if (count == 1) return order;
        order.add(count - 1);
        var gaps = new ArrayDeque<int[]>();
        gaps.add(new int[]{1, count - 2});
        while (!gaps.isEmpty()) {
            int[] gap = gaps.removeFirst();
            if (gap[0] > gap[1]) continue;
            int mid = (gap[0] + gap[1]) / 2;
            order.add(mid);
            gaps.addLast(new int[]{gap[0], mid - 1});
            gaps.addLast(new int[]{mid + 1, gap[1]});
        }
        return order;
    }

    static final class BiomeTilePlan {
        private final int tileSize, guaranteed;
        private final Set<Point> previewed = new HashSet<>(), reserved = new HashSet<>();
        private final ArrayDeque<Candidate> waiting = new ArrayDeque<>();

        BiomeTilePlan(int tileSize, int batches) {
            this.tileSize = tileSize;
            this.guaranteed = TILE_LIMIT / batches;
        }

        /** Even the smallest original batch allowance admits this many distinct tiles.
         * Duplicates with earlier batches have either already qualified or free a slot. */
        List<Candidate> preview(List<Candidate> ranked) {
            List<Candidate> now = new ArrayList<>();
            int positives = 0, fallbacks = 0;
            for (Candidate candidate : ranked.subList(0, Math.min(guaranteed, ranked.size()))) {
                if (!previewed.add(candidate.point().tile(tileSize))) continue;
                if (candidate.score() > 0 ? ++positives <= 2 : ++fallbacks <= 1) now.add(candidate);
                else waiting.addLast(candidate);
            }
            if (!waiting.isEmpty()) now.add(waiting.removeFirst());
            return now;
        }

        /** Replay in original batch order to preserve every original fallback and the cap. */
        List<Candidate> reserve(List<Candidate> ranked, int remainingPatches) {
            int allowance = batchAllowance(TILE_LIMIT - reserved.size(), remainingPatches);
            List<Candidate> selected = new ArrayList<>();
            for (Candidate candidate : ranked) {
                if (selected.size() == allowance) break;
                if (reserved.add(candidate.point().tile(tileSize))) selected.add(candidate);
            }
            return selected;
        }
    }

    /** Same bounded patches as single locate, but don't spend the first nine on one distance band.
     * Round-robin over Chebyshev rings; rotate the desired bearing between successive samples. */
    static List<Integer> surveyOrder(List<Point> patches, Point origin) {
        var rings = new java.util.TreeMap<Integer, List<Integer>>();
        var order = new ArrayList<Integer>();
        for (int i = 0; i < patches.size(); i++) {
            var p = patches.get(i);
            int ring = Math.max(Math.abs(p.x - origin.x), Math.abs(p.z - origin.z));
            if (ring == 0) order.add(i);
            else rings.computeIfAbsent(ring, ignored -> new ArrayList<>()).add(i);
        }
        var bands = List.copyOf(rings.values());
        if (bands.isEmpty()) return order;
        var bandOrder = distanceBatches(bands.size()); // inner, outer, middle, then fill gaps
        double bearing = 0, turn = Math.PI * (3 - Math.sqrt(5));
        while (order.size() < patches.size()) for (int band : bandOrder) {
            var choices = bands.get(band);
            if (choices.isEmpty()) continue;
            double dx = Math.cos(bearing), dz = Math.sin(bearing), best = -Double.MAX_VALUE;
            int pick = 0;
            for (int j = 0; j < choices.size(); j++) {
                Point p = patches.get(choices.get(j));
                int x = p.x - origin.x, z = p.z - origin.z;
                double alignment = (x * dx + z * dz) / Math.hypot(x, z);
                if (alignment > best) { best = alignment; pick = j; }
            }
            order.add(choices.remove(pick));
            bearing += turn;
        }
        return order;
    }

    enum SurveyPass { FIRST_LOOK, RETRY, EXPLORE, DRAIN }

    /** The first circuit is exactly the original survey. Then interleave three new
     * low-discrepancy samples with one original grid (cached labels, new pending set). */
    static Point surveyPatch(List<Point> base, List<Integer> order, SurveyKey key, long slot) {
        if (slot < order.size()) return base.get(order.get((int) slot));
        long extra = slot - order.size();
        if (extra % 4 == 3) return base.get(order.get((int) (extra / 4 % order.size())));
        long n = 1 + extra - extra / 4;
        int span = 2 * key.radius() + 1;
        return new Point(key.origin().x() - key.radius() + (int) (fraction(n, 2) * span),
                key.origin().z() - key.radius() + (int) (fraction(n, 3) * span));
    }

    private static double fraction(long n, int base) {
        double sum = 0, place = 1.0 / base;
        for (; n > 0; n /= base, place /= base) sum += (n % base) * place;
        return sum;
    }

    /** A job-local pool of at most 9 * PATCH_LIMIT probe sites. Keep all label identities
     * inside each tile, not just the first positive. Re-score after every exact tile. */
    static final class SurveyTiles<B> {
        private static final class Site<B> {
            final Set<B> labels = new HashSet<>();
            long separation;
            int habitats;
        }
        private final int tileSize;
        private final Point origin;
        private final LinkedHashMap<Point, Site<B>> sites = new LinkedHashMap<>();
        private final Set<Point> checked = new HashSet<>();
        private final java.util.Map<B, Integer> attempts = new java.util.HashMap<>();

        SurveyTiles(int tileSize, Point origin, Point exhaustedWarmTile) {
            this.tileSize = tileSize; this.origin = origin.tile(tileSize);
            if (exhaustedWarmTile != null) checked.add(exhaustedWarmTile);
        }

        void offer(List<ProbeHint<B>> probes) {
            Set<B> neighborhood = new HashSet<>();
            for (var probe : probes) if (probe.biome() != null) neighborhood.add(probe.biome());
            for (var probe : probes) {
                var tile = probe.point().tile(tileSize);
                if (checked.contains(tile)) continue;
                var site = sites.computeIfAbsent(tile, t -> {
                    var s = new Site<B>();
                    s.separation = Long.MAX_VALUE;
                    for (var prior : checked) s.separation = Math.min(s.separation, t.distanceSquared(prior));
                    return s;
                });
                if (probe.biome() != null) site.labels.add(probe.biome());
                // Mixed surrounding land covers are useful fallback for a terrain transition
                // that the surface hint can't classify (e.g. local water or relief).
                site.habitats = Math.max(site.habitats, neighborhood.size());
            }
        }

        Point take(Set<B> pending, SurveyPass pass) {
            Point pick = null;
            int bestTier = -1;
            double bestScore = -1;
            long bestSpacing = Long.MIN_VALUE;
            for (var entry : sites.entrySet()) {
                var site = entry.getValue();
                boolean fresh = false;
                double gain = 0, habitat = 0;
                for (B label : site.labels) {
                    int tries = attempts.getOrDefault(label, 0);
                    double weight = 1.0 / (1 + tries);
                    habitat += weight;
                    if (pending.contains(label)) { gain += weight; fresh |= tries == 0; }
                }
                if (pass == SurveyPass.FIRST_LOOK && !fresh || pass == SurveyPass.RETRY && gain == 0) continue;
                boolean fallback = gain == 0;
                int tier = fallback ? (pass == SurveyPass.EXPLORE ? 3 : 0) : fresh ? 2 : 1;
                double score = fallback ? (1 + habitat) * (1 + Math.log1p(site.habitats)) : gain;
                Point tile = entry.getKey();
                long spacing = checked.isEmpty() ? -tile.distanceSquared(origin) : site.separation;
                if (tier > bestTier || tier == bestTier && (score > bestScore || score == bestScore && spacing > bestSpacing)) {
                    pick = tile; bestTier = tier; bestScore = score; bestSpacing = spacing;
                }
            }
            if (pick != null) {
                for (B label : sites.remove(pick).labels) attempts.merge(label, 1, Integer::sum);
                checked.add(pick);
                for (var entry : sites.entrySet()) entry.getValue().separation = Math.min(
                        entry.getValue().separation, pick.distanceSquared(entry.getKey()));
            }
            return pick;
        }
    }

    /** Reserve an equal share for remaining batches so nearby misses cannot consume all far coverage. */
    public static int batchAllowance(int remainingWork, int remainingPatches) {
        int batches = Math.max(1, (remainingPatches + PATCH_BATCH - 1) / PATCH_BATCH);
        return Math.max(0, (remainingWork + batches - 1) / batches);
    }

    /** Reserve planning work across remaining patches, then groups within the current patch. */
    public static int regionAllowance(int remainingWork, int remainingParts) {
        if (remainingParts <= 0) throw new IllegalArgumentException("Planning parts must be positive");
        return Math.max(0, (remainingWork + remainingParts - 1) / remainingParts);
    }

    @FunctionalInterface
    public interface Verifier<T> { T verify(Candidate candidate) throws Exception; }

    /** A hint never produces a result. Only an exact verifier may return one. */
    public static <T> T findVerified(List<Candidate> candidates, Budget budget, Verifier<T> verifier) throws Exception {
        for (Candidate candidate : candidates) {
            if (!budget.takeTile()) break;
            T result = verifier.verify(candidate);
            if (!budget.live()) return null;
            if (result != null) return result;
        }
        return null;
    }

    /** Dense nearby patches plus logarithmic rings: increasing radius retains local coverage. */
    public static List<Point> patches(Point origin, int radius) {
        var unique = new java.util.LinkedHashSet<Point>();
        int inner = Math.min(radius, 2048);
        for (int z = -2; z <= 2; z++) for (int x = -2; x <= 2; x++)
            unique.add(new Point(origin.x + x * inner / 2, origin.z + z * inner / 2));
        for (int distance = Math.min(radius, inner * 2); distance > inner;) {
            for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++)
                if (x != 0 || z != 0) unique.add(new Point(origin.x + x * distance, origin.z + z * distance));
            if (distance == radius) break;
            distance = Math.min(radius, distance * 2);
        }
        // Fill angular gaps in the widest rings without dropping any existing nearby samples.
        for (int distance = radius; distance > inner && unique.size() < PATCH_LIMIT; distance /= 2) {
            for (int z : new int[]{-1, 1}) for (int x : new int[]{-1, 1}) {
                if (unique.size() < PATCH_LIMIT)
                    unique.add(new Point(origin.x + x * distance, origin.z + z * distance / 2));
                if (unique.size() < PATCH_LIMIT)
                    unique.add(new Point(origin.x + x * distance / 2, origin.z + z * distance));
            }
        }
        List<Point> result = new ArrayList<>(unique);
        result.sort(Comparator.comparingLong(p -> p.distanceSquared(origin)));
        return List.copyOf(result);
    }

    /** Native placement-region coordinates intersecting a patch, nearest first and bounded.
     * Each region needs just one native potential-chunk calculation, shared by all tag variants.
     */
    public static List<Point> placementRegions(Point patch, int extent, Point origin, int radius, int spacing) {
        if (spacing <= 0) throw new IllegalArgumentException("Placement spacing must be positive");
        int blocks = Math.multiplyExact(spacing, 16);
        int minX = Math.floorDiv(Math.max(patch.x - extent, origin.x - radius), blocks);
        int maxX = Math.floorDiv(Math.min(patch.x + extent, origin.x + radius), blocks);
        int minZ = Math.floorDiv(Math.max(patch.z - extent, origin.z - radius), blocks);
        int maxZ = Math.floorDiv(Math.min(patch.z + extent, origin.z + radius), blocks);
        int cx = Math.floorDiv(patch.x, blocks), cz = Math.floorDiv(patch.z, blocks);
        int reach = Math.max(Math.max(cx - minX, maxX - cx), Math.max(cz - minZ, maxZ - cz));
        List<Point> result = new ArrayList<>();
        for (int ring = 0; ring <= reach; ring++) {
            for (int z = -ring; z <= ring; z++) for (int x = -ring; x <= ring; x++) {
                if (Math.max(Math.abs(x), Math.abs(z)) != ring) continue;
                int rx = cx + x, rz = cz + z;
                if (rx < minX || rx > maxX || rz < minZ || rz > maxZ) continue;
                result.add(new Point(rx, rz));
                if (result.size() == REGIONS_PER_PATCH) return List.copyOf(result);
            }
        }
        return List.copyOf(result);
    }

    public static boolean inside(Point point, Point origin, int radius) {
        return Math.abs((long) point.x - origin.x) <= radius
                && Math.abs((long) point.z - origin.z) <= radius;
    }

    /** Every fourth slot explores another sector, even when all hints are misleading. */
    public static List<Candidate> ranked(List<Candidate> input, Point origin, int tileSize) {
        var unique = new LinkedHashMap<Point, Candidate>();
        for (Candidate candidate : input) unique.merge(candidate.point.tile(tileSize), candidate,
                (a, b) -> b.score > a.score ? b : a);
        List<Candidate> ranked = new ArrayList<>(unique.values());
        ranked.sort(Comparator.comparingInt(Candidate::score).reversed()
                .thenComparingLong(c -> c.point.distanceSquared(origin))
                .thenComparingInt(c -> c.point.x).thenComparingInt(c -> c.point.z));
        List<Candidate> diverse = new ArrayList<>();
        for (int sector : ranked.stream().mapToInt(Candidate::sector).distinct().sorted().toArray()) {
            final int s = sector;
            ranked.stream().filter(c -> c.sector == s).findFirst().ifPresent(diverse::add);
        }
        List<Candidate> result = new ArrayList<>();
        while (!ranked.isEmpty()) {
            Candidate next = result.size() % 4 == 3 && !diverse.isEmpty()
                    ? diverse.removeFirst() : ranked.getFirst();
            if (ranked.remove(next)) result.add(next);
            diverse.remove(next);
        }
        return List.copyOf(result);
    }

    /** Cancellation marks stale immediately; ownership is released only by the worker's finally. */
    public static final class Budget {
        private final LongSupplier clock;
        private final long deadline;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile int tiles, starts, patches, regions;
        public Budget(LongSupplier clock, long durationNanos) {
            this.clock = clock; this.deadline = clock.getAsLong() + durationNanos;
        }
        public void cancel() { cancelled.set(true); }
        public boolean cancelled() { return cancelled.get(); }
        public boolean live() { return !cancelled() && clock.getAsLong() < deadline; }
        boolean canAdmit(long reserveNanos) { return !cancelled() && deadline - clock.getAsLong() > reserveNanos; }
        public boolean takeTile() { if (!live() || tiles >= TILE_LIMIT) return false; tiles++; return true; }
        public boolean takeStart() { if (!live() || starts >= START_LIMIT) return false; starts++; return true; }
        public boolean takePatch() { if (!live() || patches >= PATCH_LIMIT) return false; patches++; return true; }
        public boolean takeRegion() { if (!live() || regions >= REGION_LIMIT) return false; regions++; return true; }
        public int tiles() { return tiles; }
        public int starts() { return starts; }
        public int patches() { return patches; }
        public int regions() { return regions; }
    }
    private FastLocateSearch() { }
}
