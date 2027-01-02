package com.github.xandergos.terraindiffusionmc.world.structure;

/** Minecraft-independent geometry shared by the planner and adversarial checks. */
public final class PlacementGeometry {
    private PlacementGeometry() {}

    /** Alternate native jigsaw layouts; never used for terrain or population-grid seeds. */
    public static long layoutSeed(long seed,String id,int chunkX,int chunkZ,int attempt) {
        if (attempt < 0) throw new IllegalArgumentException("Negative assembly attempt");
        return attempt == 0 ? seed : priority(seed,"td-layout/"+id+"/"+attempt,chunkX,chunkZ);
    }

    public record Rect(int minX, int minZ, int maxX, int maxZ) {
        public boolean contains(Rect other) {
            return minX <= other.minX && minZ <= other.minZ && maxX >= other.maxX && maxZ >= other.maxZ;
        }
        public Rect union(Rect other) {
            return new Rect(Math.min(minX,other.minX),Math.min(minZ,other.minZ),
                    Math.max(maxX,other.maxX),Math.max(maxZ,other.maxZ));
        }
        public Rect inflate(int amount) {
            return new Rect(minX - amount, minZ - amount, maxX + amount, maxZ + amount);
        }
        public boolean conflicts(Rect other, int gap) {
            long dx = Math.max(0L, Math.max((long)minX - other.maxX - 1, (long)other.minX - maxX - 1));
            long dz = Math.max(0L, Math.max((long)minZ - other.maxZ - 1, (long)other.minZ - maxZ - 1));
            boolean overlap=minX<=other.maxX && maxX>=other.minX && minZ<=other.maxZ && maxZ>=other.minZ;
            return dx * dx + dz * dz < (long)gap * gap || overlap;
        }
        public int distance(int x, int z) {
            return Math.max(Math.max(0, Math.max(minX - x, x - maxX)), Math.max(0, Math.max(minZ - z, z - maxZ)));
        }

        /** Rounded terraces with gentle, world-anchored contour variation; foundations stay exact. */
        public int terrainDistance(int x, int z) {
            double dx = Math.max(0L, Math.max((long)minX - x, (long)x - maxX));
            double dz = Math.max(0L, Math.max((long)minZ - z, (long)z - maxZ));
            double distance = Math.hypot(dx, dz);
            if (distance == 0) return 0;
            double contour = terrainContour(x, z);
            return Math.max(1, (int)Math.floor(distance + 1.25 * contour * Math.min(1, distance / 6)));
        }
    }

    private static double terrainContour(int x, int z) {
        return Math.sin(x * 0.11 + Math.sin(z * 0.071))
                * Math.cos(z * 0.097 + Math.sin(x * 0.053));
    }

    /** One planner thread, one column at a time. Keep the original floating-point order. */
    static final class BlendLookup {
        // The largest configured blend radius is 32, plus two contour cells.
        private static final int LIMIT = 34;
        private static final double[][] DISTANCE = new double[LIMIT + 1][LIMIT + 1];
        static {
            for (int x = 0; x <= LIMIT; x++) for (int z = 0; z <= LIMIT; z++)
                DISTANCE[x][z] = Math.hypot(x, z);
        }
        private final int radius;
        private int x, z;
        private double contour;

        BlendLookup(int radius) { this.radius = radius; }
        void move(int x, int z) {
            this.x = x;
            this.z = z;
            contour = Double.NaN;
        }

        int distance(Rect rect, int terrainVersion) {
            long dx = Math.max(0L, Math.max((long)rect.minX - x, (long)x - rect.maxX));
            long dz = Math.max(0L, Math.max((long)rect.minZ - z, (long)z - rect.maxZ));
            if (Math.max(dx, dz) > radius + 2) return Integer.MAX_VALUE;
            if ((dx | dz) == 0) return 0;
            if (Double.isNaN(contour)) contour = terrainContour(x, z);
            double d = DISTANCE[(int)dx][(int)dz];
            int distance = Math.max(1, (int)Math.floor(d + 1.25 * contour * Math.min(1, d / 6)));
            if (distance > radius) return Integer.MAX_VALUE;
            // Keep the varied outer cutoff, but measure steps from the exact one-cell rim.
            if (terrainVersion >= 10)
                return 1 + (int)DISTANCE[Math.max(0,(int)dx-1)][Math.max(0,(int)dz-1)];
            return distance;
        }
    }

    /** The varied rounded contour can extend two cells beyond its axis-aligned radius. */
    public static int terrainBlendDistance(Rect rect, int x, int z, int radius, int terrainVersion) {
        if (rect.distance(x,z) > (long)radius + (terrainVersion >= 5 ? 2 : 0)) return Integer.MAX_VALUE;
        int distance=terrainVersion >= 2 ? rect.terrainDistance(x,z) : rect.distance(x,z);
        if (distance > radius) return Integer.MAX_VALUE;
        if (terrainVersion >= 10 && distance > 0) {
            long dx = Math.max(0L, Math.max((long)rect.minX-x, (long)x-rect.maxX)-1);
            long dz = Math.max(0L, Math.max((long)rect.minZ-z, (long)z-rect.maxZ)-1);
            return 1 + (int)Math.hypot(dx,dz);
        }
        return distance;
    }

    /** Broad foundations should mostly fit the existing land within one block. */
    public static boolean naturalFoundation(long columns, long deepColumns, int terrainVersion) {
        if (terrainVersion < 5) return true;
        if (columns < 0 || deepColumns < 0 || deepColumns > columns) return false;
        // Small contacts include fences, stairs and decorations, not broad earth platforms.
        return columns < 16 || deepColumns <= columns / 2;
    }

    public record Candidate(String id, int chunkX, int chunkZ, int radius, int gap, long priority, int tier) {
        public Candidate(String id,int chunkX,int chunkZ,int radius,int gap,long priority) {
            this(id,chunkX,chunkZ,radius,gap,priority,1);
        }
        public Candidate withTier(int value) { return new Candidate(id,chunkX,chunkZ,radius,gap,priority,value); }
        public Rect envelope() {
            int x = chunkX * 16 + 8, z = chunkZ * 16 + 8;
            return new Rect(x - radius, z - radius, x + radius, z + radius);
        }
        public int comparePriority(Candidate other) {
            int order = Integer.compare(tier,other.tier);
            if (order == 0) order = Long.compareUnsigned(priority, other.priority);
            if (order == 0) order = id.compareTo(other.id);
            if (order == 0) order = Integer.compare(chunkX, other.chunkX);
            if (order == 0) order = Integer.compare(chunkZ, other.chunkZ);
            return order;
        }
        public boolean defeats(Candidate other) {
            return comparePriority(other)<0 && envelope().conflicts(other.envelope(), Math.max(gap, other.gap));
        }
    }

    public record Voxel(int x,int y,int z) {
        public Voxel rotate(int quarterTurns) {
            return switch (Math.floorMod(quarterTurns,4)) {
                case 1 -> new Voxel(-z,y,x);
                case 2 -> new Voxel(-x,y,-z);
                case 3 -> new Voxel(z,y,-x);
                default -> this;
            };
        }
        public Voxel offset(int dx,int dy,int dz) { return new Voxel(x+dx,y+dy,z+dz); }
    }
    public record Occupied(java.util.Set<Voxel> blocks) {
        public Occupied {
            // Dense coordinate hashes form long linear-probe clusters in Set.copyOf's SetN table.
            var copy=new java.util.HashSet<Voxel>(java.util.Objects.requireNonNull(blocks));
            if (copy.contains(null)) throw new NullPointerException("blocks contains null");
            blocks=copy.isEmpty() ? java.util.Set.of() : java.util.Collections.unmodifiableSet(copy);
        }
        public Occupied at(int rotation,int x,int y,int z) {
            if (blocks.isEmpty()) return this;
            var world=new java.util.HashSet<Voxel>();
            for (Voxel block:blocks) world.add(block.rotate(rotation).offset(x,y,z));
            return new Occupied(world);
        }
        public boolean overlaps(Occupied other) {
            java.util.Objects.requireNonNull(other);
            var smaller=blocks;
            var larger=other.blocks;
            if (smaller.size()>larger.size()) {
                smaller=other.blocks;
                larger=blocks;
            }
            for (Voxel block:smaller) if (larger.contains(block)) return true;
            return false;
        }
    }
    /** Unknown replacement states retain occupancy; only native no-write final states are ignored. */
    public static boolean jigsawWritesBlock(String finalState) {
        return finalState==null || !java.util.Set.of("minecraft:air","air","minecraft:structure_void","structure_void").contains(finalState);
    }

    /** Member identity is independent of the set ID used for seed and priority. */
    public record Gap(String id, int base, int sameId, int desertVillage) {
        public Gap {
            if (base<0 || sameId<0 || desertVillage<0) throw new IllegalArgumentException("Negative structure gap");
        }
        public Gap(int base) { this("",base,0,0); }

        public int against(Gap other) {
            int gap=Math.max(base,other.base);
            if (desertVillage>0 && other.desertVillage>0) gap=Math.max(gap,Math.max(desertVillage,other.desertVillage));
            if (id.equals(other.id)) gap=Math.max(gap,Math.max(sameId,other.sameId));
            return gap;
        }

        /** Broad phase only: the rival's selected member is not yet known. */
        public int searchGap(int rivalBase, java.util.Set<String> rivalIds, boolean hasDesertVillage) {
            int gap=Math.max(base,rivalBase);
            if (hasDesertVillage) gap=Math.max(gap,desertVillage);
            return sameId>gap && rivalIds.contains(id) ? sameId : gap;
        }
    }

    /** Only locally viable candidates participate; arbitration never follows winner chains. */
    public record Viable(Candidate candidate, Rect bounds, Rect influence, Gap gap) {
        public Viable(Candidate candidate, Rect bounds, Rect influence) {
            this(candidate,bounds,influence,new Gap(candidate.gap));
        }
        public boolean defeats(Viable other) {
            return candidate.comparePriority(other.candidate)<0 &&
                    (bounds.conflicts(other.bounds,gap.against(other.gap))
                            || influence.conflicts(other.influence,0));
        }
    }

    /** Bounded memoization with no locks held during worldgen and no waiting on in-flight work. */
    public static final class PreflightCache<K,V> {
        private final int capacity;
        private final java.util.LinkedHashMap<K,V> values=new java.util.LinkedHashMap<>(16,0.75f,true);
        public PreflightCache(int capacity) {
            if (capacity<1) throw new IllegalArgumentException("Positive capacity required");
            this.capacity=capacity;
        }
        public V get(K key,java.util.function.Supplier<V> factory) {
            synchronized(values) { V found=values.get(key); if (found!=null) return found; }
            V computed=java.util.Objects.requireNonNull(factory.get());
            synchronized(values) {
                V found=values.get(key);
                if (found!=null) return found;
                values.put(key,computed);
                if (values.size()>capacity) values.remove(values.keySet().iterator().next());
                return computed;
            }
        }
        public int size() { synchronized(values) { return values.size(); } }
    }

    /**
     * Final safety gate, scoped to one dimension. Only accepted starts are retained;
     * speculative results must never be inserted or read back into preflight eligibility.
     * No assembly, terrain sampling, or other callbacks execute while holding this lock.
     */
    public static final class AcceptedIndex<K,D> {
        private record Entry<D>(D descriptor,Rect bounds,Rect influence,Gap gap) {
            Rect area() { return bounds.inflate(gap.against(gap)).union(influence); }
            boolean conflicts(Entry<?> other) {
                return bounds.conflicts(other.bounds,gap.against(other.gap))
                        || influence.conflicts(other.influence,0);
            }
        }
        private final java.util.Map<K,Entry<D>> accepted=new java.util.HashMap<>();
        private final java.util.Map<Long,java.util.List<Entry<D>>> cells=new java.util.HashMap<>();
        private final java.util.List<Entry<D>> oversized=new java.util.ArrayList<>();

        public boolean accept(K key,D descriptor,Rect bounds,Rect influence,int gap) {
            return accept(key,descriptor,bounds,influence,new Gap(gap));
        }
        public synchronized boolean accept(K key,D descriptor,Rect bounds,Rect influence,Gap gap) {
            java.util.Objects.requireNonNull(key);
            java.util.Objects.requireNonNull(descriptor);
            var entry=new Entry<>(descriptor,bounds,influence,gap);
            var previous=accepted.get(key);
            // Same-owner retries may reproduce a start, but may never replace its reservation.
            if (previous!=null) return previous.equals(entry);
            Rect area=entry.area();
            int minX=Math.floorDiv(area.minX,512),maxX=Math.floorDiv(area.maxX,512);
            int minZ=Math.floorDiv(area.minZ,512),maxZ=Math.floorDiv(area.maxZ,512);
            boolean large=((long)maxX-minX+1)*((long)maxZ-minZ+1)>4096;
            if (large) {
                for (var other:accepted.values()) if (entry.conflicts(other)) return false;
            } else {
                for (int x=minX;x<=maxX;x++) for (int z=minZ;z<=maxZ;z++)
                    for (var other:cells.getOrDefault(cell(x,z),java.util.List.of()))
                        if (entry.conflicts(other)) return false;
                for (var other:oversized) if (entry.conflicts(other)) return false;
            }
            accepted.put(key,entry);
            if (large) oversized.add(entry);
            else for (int x=minX;x<=maxX;x++) for (int z=minZ;z<=maxZ;z++)
                cells.computeIfAbsent(cell(x,z),ignored->new java.util.ArrayList<>()).add(entry);
            return true;
        }
        public synchronized int size() { return accepted.size(); }
        private static long cell(int x,int z) { return ((long)x<<32) ^ (z&0xffffffffL); }
    }

    public static long priority(long seed, String id, int x, int z) {
        long h = seed;
        for (int i = 0; i < id.length(); i++) h = mix(h ^ id.charAt(i));
        return mix(h ^ ((long)x << 32) ^ (z & 0xffffffffL));
    }
    public static double densityFraction(long seed,String id,int x,int z) {
        return (priority(seed,id+"#density",x,z)>>>11)*0x1.0p-53;
    }
    private static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }
    public static boolean boundedEarthwork(int original, int target, int cut, int fill) {
        return target - original <= fill && original - target <= cut;
    }
    /** Lowest natural block checked before accepting a terrain plan. */
    public static int supportFloor(int original,int maxCut) { return original-maxCut-1; }
    public static int constrainedHeight(int original,int lower,int upper) {
        if (lower>upper) throw new IllegalArgumentException("Incompatible height intervals");
        return Math.max(lower,Math.min(upper,original));
    }
    /** Keep retries local; at a chunk edge use the opposite half-offset instead of duplicating zero. */
    public static int localOffset(int position, int delta, int chunkMin) {
        if (position<chunkMin || position>chunkMin+15) return position;
        int proposed=position+delta;
        if (proposed>=chunkMin && proposed<=chunkMin+15) return proposed;
        return Math.max(chunkMin,Math.min(chunkMin+15,position-delta/2));
    }
    /** Terrain Slabs places the half step on the low side. Keep the first rise one cell later
     * than the first drop so the first slab in either direction sits two cells from the floor. */
    public static int gradeAllowance(int distance, int terrainVersion) {
        if (terrainVersion >= 10) return Math.max(0,distance-1) / 2;
        return terrainVersion >= 3 ? (distance + 1) / 2 : distance / 2;
    }

    public static int gradeDrop(int distance, int terrainVersion) {
        return terrainVersion >= 10 ? distance / 2 : gradeAllowance(distance,terrainVersion);
    }

    /** Block stairs approximate a 1:2 grade: at most one rise over any two columns. */
    public static boolean slope(int a, int b, int distance) {
        return Math.abs((long)a - b) <= (distance + 1) / 2;
    }
}
