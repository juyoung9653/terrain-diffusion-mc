package com.github.xandergos.terraindiffusionmc.world.structure;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.world.level.ChunkPos;

/** One opt-in TD census. No structure, chunk, planner or world references survive a call. */
public final class StructurePlacementAudit {
    private StructurePlacementAudit() {}

    private record Key(String id, int x, int z) {}
    private record Bounds(int minX, int minZ, int maxX, int maxZ) {
        boolean contains(int x, int z) { return minX <= x && x <= maxX && minZ <= z && z <= maxZ; }
    }
    private static final class Window {
        final Map<Key,Row> rows = new ConcurrentHashMap<>();
        final Map<Object,Map<Object,Trace>> traces = Collections.synchronizedMap(new WeakHashMap<>());
        volatile Bounds bounds; // null only for explicitly requested early capture
        final Object nativeState;
        Window(Bounds bounds) { this(bounds,null); }
        Window(Bounds bounds,Object nativeState) { this.bounds = bounds; this.nativeState = nativeState; }
    }
    private static volatile Window active = Boolean.getBoolean("td.structures.auditStartup") ? new Window(null) : null;

    /** Inclusive chunk bounds. The first begin narrows any -Dtd.structures.auditStartup=true capture. */
    public static synchronized void begin(int minX, int minZ, int maxX, int maxZ) {
        if (minX > maxX || minZ > maxZ) throw new IllegalArgumentException("Inverted structure audit bounds");
        Bounds bounds = new Bounds(minX,minZ,maxX,maxZ);
        Window w = active;
        if (w != null && w.bounds == null) {
            w.bounds = bounds;
            w.rows.keySet().removeIf(key -> !bounds.contains(key.x,key.z));
        } else active = new Window(bounds);
    }

    /** Audit one non-TD dimension at a time. Ignore concurrently loading overworld chunks. */
    public static synchronized void beginNative(Object state,int minX,int minZ,int maxX,int maxZ) {
        if (active != null || minX > maxX || minZ > maxZ) throw new IllegalStateException("Invalid native census");
        active = new Window(new Bounds(minX,minZ,maxX,maxZ),Objects.requireNonNull(state));
    }

    static boolean nativeVisit(Object state) {
        Window w=active;
        return w!=null && state!=null && w.nativeState==state;
    }

    /** Call after STARTS work has drained. Only rows with visits > 0 are generator candidates. */
    public static synchronized List<Map<String,Object>> finish() {
        Window w = active;
        active = null;
        if (w == null) return List.of();
        List<Key> keys = new ArrayList<>(w.rows.keySet());
        keys.sort(Comparator.comparing(Key::id).thenComparingInt(Key::x).thenComparingInt(Key::z));
        List<Map<String,Object>> result = new ArrayList<>(keys.size());
        for (Key key : keys) {
            if (w.bounds == null || w.bounds.contains(key.x,key.z)) result.add(w.rows.get(key).snapshot(key));
        }
        return result;
    }

    static Context context(Run visit) {
        Window w = active;
        return w == null || w.nativeState != null ? null : new Context(w,visit);
    }

    static final class Context {
        final Window window;
        final Run visit;
        Trace trace;
        Context(Window window, Run visit) { this.window = window; this.visit = visit; }
    }

    // PreflightCache exposes get-or-compute only. Probe without inserting anything, then
    // compute *outside* all locks and publish the trace only if our computed value wins.
    // Leave the actual cache, keys and Optional payloads intact for the density probe.
    private static final class Miss extends RuntimeException {
        private Miss() { super(null,null,false,false); }
    }
    private static final Miss MISS = new Miss();

    static <K,V> V cached(PlacementGeometry.PreflightCache<K,V> cache, K key, Context audit, Supplier<V> factory) {
        if (audit == null) return cache.get(key,factory);
        Map<Object,Trace> traces = audit.window.traces.computeIfAbsent(cache, ignored -> new WeakHashMap<>());
        synchronized (cache) {
            try {
                V hit = cache.get(key, () -> { throw MISS; });
                audit.trace = traces.get(key);
                if (audit.trace == null) audit.trace = new Trace("preflight_unobserved");
                return hit;
            } catch (Miss absent) { /* normal cache miss */ }
        }
        audit.trace = new Trace("member_not_selected");
        V computed = factory.get(); // a nested village-cell lookup also supplies its trace
        synchronized (cache) {
            V result = cache.get(key, () -> {
                // Retain the exact new weak key after eviction, not an older equal key.
                traces.remove(key);
                traces.put(key,audit.trace);
                return computed;
            });
            audit.trace = traces.get(key);
            if (audit.trace == null) audit.trace = new Trace("preflight_unobserved");
            return result;
        }
    }

    private static Row row(String id, ChunkPos pos) {
        Window w = active;
        if (w == null) return null;
        Bounds bounds = w.bounds;
        if (bounds != null && !bounds.contains(pos.x,pos.z)) return null;
        return w.rows.computeIfAbsent(new Key(id,pos.x,pos.z), ignored -> new Row());
    }

    static Run start(String id, ChunkPos pos, boolean preflight) {
        Window w=active;
        if (w==null || w.nativeState!=null) return null;
        return record(id,pos,preflight);
    }

    static Run record(String id, ChunkPos pos, boolean preflight) {
        Row row = row(id,pos);
        return row == null ? null : new Run(row,new Key(id,pos.x,pos.z),preflight);
    }

    // Published with the cache value, not in a parallel last-write-wins map. Concurrent misses
    // count the work they actually did, but only the cache winner explains the later visit.
    static final class Trace {
        private final Map<Key,String> failures = new HashMap<>();
        String rejection, selectedId;
        ChunkPos selectedOwner;
        Trace(String rejection) { this.rejection = rejection; }
        Trace alternate(String id, ChunkPos pos) {
            Trace copy = new Trace("alternate_origin");
            copy.failures.putAll(failures);
            copy.selectedId = id;
            copy.selectedOwner = pos;
            return copy;
        }
        void failed(Run run) {
            if (run != null) failures.put(run.key,run.reason);
        }
        void policy(String id, ChunkPos pos, String reason) {
            Row row = row(id,pos);
            if (row == null) return;
            failures.put(new Key(id,pos.x,pos.z),reason);
            synchronized (row) { row.lastPreflight = reason; }
        }
    }

    /** Local to one generator visit or one preflight assembly, never shared between workers. */
    static final class Run {
        private final Row row;
        private final Key key;
        private final boolean preflight;
        private final Map<String,Object> details = new LinkedHashMap<>();
        private boolean pending, retry, biomeRejected;
        String reason = "policy_no_attempt";

        private Run(Row row, Key key, boolean preflight) {
            this.row = row;
            this.key = key;
            this.preflight = preflight;
            synchronized (row) {
                if (preflight) row.preflightVisits++;
                else row.visits++;
            }
        }

        <T> Predicate<T> attempt(int index, Predicate<T> predicate) {
            pending = true;
            retry = index > 0;
            biomeRejected = false;
            reason = "native_invalid";
            return biome -> {
                boolean valid = predicate.test(biome);
                biomeRejected = !valid;
                return valid;
            };
        }

        void invalid() { reason = biomeRejected ? "biome_rejected" : "native_invalid"; }

        void endAttempt(boolean viable) {
            if (viable) reason = "viable";
            synchronized (row) {
                if (preflight) {
                    row.preflightAttempts++;
                    if (retry) row.preflightRetries++;
                    row.preflightAttemptReasons.merge(reason,1L,Long::sum);
                } else {
                    row.attempts++;
                    if (retry) row.retries++;
                    row.attemptReasons.merge(reason,1L,Long::sum);
                }
            }
            pending = false;
        }

        void selection(String set, Trace trace, String selection, String selectedId, ChunkPos selected,
                       boolean conservative) {
            details.put("set",set);
            details.put("selectionReason",selection);
            details.put("conservative",conservative);
            if (selectedId != null) {
                details.put("selectedId",selectedId);
                details.put("selectedX",selected.x);
                details.put("selectedZ",selected.z);
            }
            String local = trace == null ? null : trace.failures.get(key);
            if (local != null) details.put("preflightReason",local);
            else if (selection.equals("selected")) details.put("preflightReason",conservative ? "conservative" : "viable");
            reason = local == null ? selection : local;
        }

        void defeated(PlacementGeometry.Viable own, PlacementGeometry.Viable rival, String id, boolean conservative) {
            var a = own.bounds();
            var b = rival.bounds();
            long dx = Math.max(0L,Math.max((long)a.minX()-b.maxX()-1,(long)b.minX()-a.maxX()-1));
            long dz = Math.max(0L,Math.max((long)a.minZ()-b.maxZ()-1,(long)b.minZ()-a.maxZ()-1));
            int gap = own.gap().against(rival.gap());
            boolean overlap = a.conflicts(b,0);
            boolean influence = own.influence().conflicts(rival.influence(),0);
            var candidate = rival.candidate();
            details.put("competitor",Map.of("id",id, "set",candidate.id(), "x",candidate.chunkX(),
                    "z",candidate.chunkZ(), "conservative",conservative, "distanceBlocks",Math.hypot(dx,dz),
                    "requiredGapBlocks",gap, "boundsOverlap",overlap, "influenceOverlap",influence));
            reason = (conservative ? "conservative_" : "competitor_") +
                    (overlap ? "overlap" : a.conflicts(b,gap) ? "distance" : "influence");
        }

        void interrupted(RuntimeException failure) {
            reason = StructurePreflightControl.isDeferred(failure) ? "deferred" : "error";
        }

        void complete() {
            if (pending) endAttempt(false);
            synchronized (row) {
                if (preflight) {
                    row.lastPreflight = reason;
                    return;
                }
                row.visitReasons.merge(reason,1L,Long::sum);
                if (reason.equals("success")) row.successes++;
                // A replay cannot erase a valid return; deferred work is not a placement veto.
                if (row.successes > 0 && !reason.equals("success")) return;
                if (reason.equals("deferred") && row.finalReason != null) return;
                row.finalReason = reason;
                row.details = details;
            }
        }
    }

    private static final class Row {
        long visits, successes, attempts, retries, preflightVisits, preflightAttempts, preflightRetries;
        final Map<String,Long> attemptReasons = new TreeMap<>(), preflightAttemptReasons = new TreeMap<>(),
                visitReasons = new TreeMap<>();
        String lastPreflight, finalReason;
        Map<String,Object> details = Map.of();

        synchronized Map<String,Object> snapshot(Key key) {
            Map<String,Object> out = new LinkedHashMap<>();
            out.put("id",key.id); out.put("x",key.x); out.put("z",key.z);
            out.put("visits",visits);
            out.put("speculativeOnly",visits == 0);
            out.put("successes",successes);
            out.put("finalReason",visits == 0 ? "speculative_only" : finalReason == null ? "in_progress" : finalReason);
            out.put("visitReasons",new TreeMap<>(visitReasons));
            out.put("attempts",attempts);
            out.put("retries",retries);
            out.put("attemptReasons",new TreeMap<>(attemptReasons));
            out.put("preflightVisits",preflightVisits);
            out.put("preflightAttempts",preflightAttempts);
            out.put("preflightRetries",preflightRetries);
            out.put("preflightAttemptReasons",new TreeMap<>(preflightAttemptReasons));
            if (lastPreflight != null) out.put("lastObservedPreflightReason",lastPreflight);
            out.putAll(details);
            return out;
        }
    }
}
