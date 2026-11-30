package com.github.xandergos.terraindiffusionmc.compat.streams;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import net.minecraft.world.level.chunk.ChunkGenerator;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Stops a native Streams reach before it edits terrain already claimed by a
 * modelled freshwater wetland. This runs at the shared {@code ColumnPlan}
 * boundary, so the carver, water skin and flow passes all see the same empty
 * plan. It deliberately does not inspect or repair live blocks.
 */
public final class StreamsWetlandHandoff2173 {
    /** One dry edge cell protects the wetland bank from native channel and skin writes. */
    private static final int SHORE_MARGIN = 1;
    private static final boolean EXPERIMENTAL_VALLEY_DEPTH = Boolean.getBoolean("td.worldgen.experimentalValleyDepth");
    private static final boolean FIT_VALLEY_WIDTH = EXPERIMENTAL_VALLEY_DEPTH || Boolean.getBoolean("td.worldgen.experimentalValleyWidth");
    private static final int CHUNK_SIZE = 16;
    private static final int CHUNK_MASK_LIMIT = 192;
    private static final Map<Object, WetlandMaskCache> MASKS_BY_ENGINE = new WeakHashMap<>();
    private static final Map<ChunkGenerator, WetlandMaskCache> MASKS_BY_GENERATOR = new WeakHashMap<>();
    private static final ClassValue<Object> NONE_BY_PLAN_CLASS = new ClassValue<>() {
        @Override
        protected Object computeValue(Class<?> planClass) {
            try {
                Field none = planClass.getField("NONE");
                return none.get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Streams 2.17.3 ColumnPlan.NONE is unavailable", e);
            }
        }
    };

    private StreamsWetlandHandoff2173() { }

    /**
     * Binds a small, bounded mask cache to the native engine. A
     * PlannedWaterLevels instance is deliberately never retained: it owns an
     * unbounded mutable tile map and is only safe as a temporary chunk-build
     * helper.
     */
    public static Object registerEngine(Object engine, ChunkGenerator generator, int riverVersion) {
        if (engine == null || generator == null) return engine;
        synchronized (MASKS_BY_ENGINE) {
            if (!appliesTo(generator)) {
                MASKS_BY_ENGINE.remove(engine);
                return engine;
            }
            WetlandMaskCache current = MASKS_BY_ENGINE.get(engine);
            boolean fitSideBank = riverVersion == Streams2171NetworkAdapter.PROFILE;
            if (current == null || current.generator() != generator || current.fitSideBank != fitSideBank) {
                WetlandMaskCache replacement;
                synchronized (MASKS_BY_GENERATOR) {
                    replacement = MASKS_BY_GENERATOR.get(generator);
                    if (replacement == null || replacement.generator() != generator
                            || replacement.fitSideBank != fitSideBank) {
                        replacement = new WetlandMaskCache(generator, fitSideBank);
                        MASKS_BY_GENERATOR.put(generator, replacement);
                    }
                }
                MASKS_BY_ENGINE.put(engine, replacement);
            }
        }
        return engine;
    }

    /**
     * Replaces only native corridor/channel cells at a modelled wetland floor
     * (or its one-cell shore) with the native singleton NONE plan. The binding
     * is consulted first, so non-TD worlds incur neither native-plan reflection
     * nor a mask lookup.
     */
    public static Object maskPlan(Object engine, Object plan, int x, int z) {
        if (plan == null) return null;
        WetlandMaskCache masks;
        synchronized (MASKS_BY_ENGINE) {
            masks = MASKS_BY_ENGINE.get(engine);
        }
        if (masks == null) return plan;
        if (plan == NONE_BY_PLAN_CLASS.get(plan.getClass())) return plan;
        if (!isNativeReach(plan)) return plan;
        // A graph-grade adapter handles the dry component.  Finish only its
        // small native channel rim here, before carving, so quantisation cannot
        // leave a dry berm between two equal water surfaces.
        Object fitted = masks.fitDryPondApproach(engine, plan, x, z);
        if (fitted != null) return fitted;
        if (masks.blocks(x, z)) return NONE_BY_PLAN_CLASS.get(plan.getClass());
        return masks.fitValley(plan, x, z);
    }

    /**
     * The native lake branch in RiverCarverFeature clears with AIR before it
     * reaches ColumnPlan. Preserve only an originally modelled wet column;
     * dry one-cell plan-mask fringe remains available to genuine native lakes.
     * {@code wetlandWaterLevels} is exclusive, so y == level is outside water.
     */
    public static boolean preserveWetlandLakeColumn(ChunkGenerator generator, int x, int y, int z) {
        WetlandMaskCache masks;
        synchronized (MASKS_BY_GENERATOR) {
            masks = MASKS_BY_GENERATOR.get(generator);
        }
        int level = masks == null ? 0 : masks.waterLevelAt(x, z);
        return level > 0 && y < level;
    }

    static double lakeBankDistance(Object engine, int x, int y, int z) {
        WetlandMaskCache masks;
        synchronized (MASKS_BY_ENGINE) { masks = MASKS_BY_ENGINE.get(engine); }
        return masks == null ? Double.POSITIVE_INFINITY : masks.shoreDistance(engine, x, y, z);
    }

    private static boolean appliesTo(ChunkGenerator generator) {
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        return source != null && source.naturalBiomes() && source.ecologyShowcase().isEmpty();
    }

    private static boolean isNativeReach(Object plan) {
        return Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inChannel"))
                || Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inCorridor"));
    }

    private static final class WetlandMaskCache {
        private static final int SHORE_RADIUS = 4, SHORE_HALO = SHORE_RADIUS + 1;
        private static final LakeShoreField NO_LAKE = new LakeShoreField(1, new int[]{LakeShoreField.DRY});
        private static final ClassValue<java.lang.reflect.Method[]> LAKES = new ClassValue<>() {
            @Override protected java.lang.reflect.Method[] computeValue(Class<?> engine) {
                try {
                    // Streams 2.17.3 native bounded lake-near and final surface accessors.
                    return new java.lang.reflect.Method[]{engine.getMethod("noDecompilePermission1",
                            int.class, int.class, int.class), engine.getMethod("lakeSurfaceAt", int.class, int.class)};
                } catch (ReflectiveOperationException e) { throw new IllegalStateException("Unsupported lake API", e); }
            }
        };
        private WeakReference<Object> shoreOwner = new WeakReference<>(null);
        private final Map<Long, LakeShoreField> shores = new LinkedHashMap<>(32, .75F, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Long, LakeShoreField> entry) { return size() > 64; }
        };
        private final WeakReference<ChunkGenerator> generator;
        private final Map<Long, ChunkMask> chunks = new LinkedHashMap<>(CHUNK_MASK_LIMIT + 1, .75F, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, ChunkMask> eldest) {
                return size() > CHUNK_MASK_LIMIT;
            }
        };

        private final boolean fitSideBank;

        private WetlandMaskCache(ChunkGenerator generator, boolean fitSideBank) {
            this.fitSideBank = fitSideBank;
            this.generator = new WeakReference<>(generator);
        }

        private ChunkGenerator generator() {
            return generator.get();
        }

        private synchronized double shoreDistance(Object engine, int x, int y, int z) {
            if (shoreOwner.get() != engine) { shores.clear(); shoreOwner = new WeakReference<>(engine); }
            int minX = x & ~15, minZ = z & ~15;
            long key = ((long) minX << 32) ^ (minZ & 0xffffffffL);
            LakeShoreField field = shores.get(key);
            if (field == null) {
                try {
                    var lookup = LAKES.get(engine.getClass());
                    int side = CHUNK_SIZE + SHORE_HALO * 2;
                    // The circumscribing circle contains every sample of the padded square.
                    if (lookup[0].invoke(engine, minX + 8, minZ + 8, (int) Math.ceil(side / Math.sqrt(2))) == null) {
                        field = NO_LAKE;
                    } else {
                        int[] surfaces = new int[side * side];
                        for (int dz = 0; dz < side; dz++) for (int dx = 0; dx < side; dx++)
                            surfaces[dz * side + dx] = (int) lookup[1].invoke(engine,
                                    minX - SHORE_HALO + dx, minZ - SHORE_HALO + dz);
                        field = new LakeShoreField(side, surfaces);
                    }
                    shores.put(key, field);
                } catch (ReflectiveOperationException e) { throw new IllegalStateException("Could not sample native lake", e); }
            }
            if (field == NO_LAKE) return Double.POSITIVE_INFINITY;
            var shore = field.sample((x & 15) + SHORE_HALO, (z & 15) + SHORE_HALO, SHORE_RADIUS);
            return shore != null && shore.signedDistance() >= 0 && y >= shore.waterY() && y <= shore.waterY() + 2
                    ? shore.signedDistance() : Double.POSITIVE_INFINITY;
        }

        private synchronized boolean blocks(int x, int z) {
            return maskAt(x, z).blocks(x & (CHUNK_SIZE - 1), z & (CHUNK_SIZE - 1));
        }

        private synchronized int waterLevelAt(int x, int z) {
            return maskAt(x, z).waterLevel(x & (CHUNK_SIZE - 1), z & (CHUNK_SIZE - 1));
        }

        private Object fitValley(Object plan, int x, int z) {
            return FIT_VALLEY_WIDTH ? fittedValley(plan, x, z) : plan;
        }

        private synchronized Object fittedValley(Object plan, int x, int z) {
            double width = StreamsRecordAccess.number(plan, "width");
            if (!(width >= 4 && width <= 9) || Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "source"))
                    || Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "terminal"))) return plan;
            double fx = StreamsRecordAccess.number(plan, "flowDirX"), fz = StreamsRecordAccess.number(plan, "flowDirZ");
            double length = Math.hypot(fx, fz), distance = StreamsRecordAccess.number(plan, "distance");
            if (!(length > .01) || distance > width + 2) return plan;
            double lateral = StreamsRecordAccess.number(plan, "lateral");
            double offset = Math.copySign(distance, lateral);
            ChunkMask mask = maskAt(x, z);
            int water = (int) StreamsRecordAccess.number(plan, "waterSurfaceY");
            double fitted = ValleyCrossSection.width(width, (x & 15) + fz / length * offset,
                    (z & 15) - fx / length * offset, fx, fz, water, StreamsRecordAccess.number(plan, "distToJunction"),
                    StreamsRecordAccess.number(plan, "distToOutlet"), mask::cachedGround);
            if (fitted == width) return plan;
            boolean channel = Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inChannel")) && distance <= fitted;
            int bed = (int) StreamsRecordAccess.number(plan, "bedY");
            if (EXPERIMENTAL_VALLEY_DEPTH && channel && width - fitted >= 1 && distance <= fitted * .5 && bed < water) bed--;
            if (!channel && distance > fitted && distance <= width) bed = water;
            return StreamsRecordAccess.copy(plan, Map.of("width", fitted, "inChannel", channel, "bedY", bed,
                    "lateral", lateral * width / fitted));
        }

        private synchronized Object fitDryPondApproach(Object engine, Object plan, int x, int z) {
            ChunkMask centre = maskAt(x, z);
            int localX = x & (CHUNK_SIZE - 1), localZ = z & (CHUNK_SIZE - 1);
            if (centre.waterLevel(localX, localZ) > 0) return null;
            boolean channel = Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inChannel"));
            int water = (int) StreamsRecordAccess.number(plan, "waterSurfaceY");
            int ground = centre.groundTop(localX, localZ);
            double width = StreamsRecordAccess.number(plan, "width");
            if (!(width > 0 && width <= 2.5)) return null;
            PondApproach approach = channel ? pondWaterAtApproach(x, z, plan) : null;
            int target;
            if (approach != null) {
                // Axial outlets keep their established grade and connectivity.
                if (Math.abs(water - approach.pondWaterY()) > 3
                        || ground < approach.pondWaterY() || ground > approach.pondWaterY() + 2)
                    return null;
                int tolerance = approach.distance() - 1;
                target = Math.clamp(water, approach.pondWaterY() - tolerance,
                        approach.pondWaterY() + tolerance);
            } else {
                // A dry corridor can run along a pond whose submerged channel
                // is already masked. Carving its bank anyway cuts a parallel
                // dry ditch below the pond sill (even when distance > width).
                if (!fitSideBank) return null;
                Object mouth = flareMouth(engine, plan, x, z, ground, water, width);
                if (mouth != null) return mouth;
                if (!channel && ground <= water) return null;
                MarshBankContact.Contact shore = MarshBankContact.find(x, z, ground, water, width,
                        StreamsRecordAccess.number(plan, "flowDirX"),
                        StreamsRecordAccess.number(plan, "flowDirZ"), this::waterLevelAt);
                if (shore == null) return null;
                if (!channel) return water < shore.surface()
                        ? NONE_BY_PLAN_CLASS.get(plan.getClass()) : null;
                int tolerance = Math.max(0, shore.distance() - (int) Math.ceil(width) - 1);
                target = Math.max(water, shore.surface() - tolerance);
            }
            if (water - (int) StreamsRecordAccess.number(plan, "bedY") > 2) return null;
            double grade = StreamsRecordAccess.number(plan, "gradeY");
            if (target == water) return plan;
            return StreamsRecordAccess.copy(plan, Map.of(
                    "waterSurfaceY", target, "bedY", target - 1,
                    "gradeY", grade + target - water));
        }

        /**
         * Turns only the final dry fringe beside a level pond into a shallow
         * native mouth. The existing channel and saved graph are untouched.
         */
        private Object flareMouth(Object engine, Object plan, int x, int z, int ground,
                                  int water, double width) {
            if (Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "inChannel"))) return null;
            boolean source = Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "source"));
            boolean terminal = Boolean.TRUE.equals(StreamsRecordAccess.read(plan, "terminal"));
            double distance = StreamsRecordAccess.number(plan, "distance");
            if (source || terminal || ground > water + 2
                    || distance <= width || distance > 3) return null;
            MarshBankContact.Mouth mouth = MarshBankContact.mouth(x, z, water, width,
                    StreamsRecordAccess.number(plan, "flowDirX"),
                    StreamsRecordAccess.number(plan, "flowDirZ"), this::waterLevelAt);
            if (!MarshBankContact.allowsMouthWedge(mouth, ground, water,
                    (int) StreamsRecordAccess.number(plan, "bedY"),
                    StreamsRecordAccess.number(plan, "gradeY"), width, distance,
                    source, terminal) || nativeLakeNear(engine, x, z)) return null;
            int wedgeSurface = mouth.wedgeSurface(water);
            return StreamsRecordAccess.copy(plan, Map.of(
                    "inChannel", true, "width", distance,
                    "waterSurfaceY", wedgeSurface, "bedY", wedgeSurface - 1));
        }

        private boolean nativeLakeNear(Object engine, int x, int z) {
            try {
                return StreamsBankLakeMask.nearColumn2173(engine, x, z, 2);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Unsupported Streams 2.17.3 lake adapter", failure);
            }
        }

        private PondApproach pondWaterAtApproach(int x, int z, Object plan) {
            double flowX = StreamsRecordAccess.number(plan, "flowDirX");
            double flowZ = StreamsRecordAccess.number(plan, "flowDirZ");
            double length = Math.hypot(flowX, flowZ);
            if (!(length > 1.0e-6)) return null;
            int stepX = Math.abs(flowX) >= Math.abs(flowZ) ? (flowX >= 0 ? 1 : -1) : 0;
            int stepZ = stepX == 0 ? (flowZ >= 0 ? 1 : -1) : 0;
            // Both directions are intentional: persisted Streams segments can
            // continue out of a pond, so the receiving water need not be
            // downstream.  Three axial cells make the measured 63-to-66 outlet
            // a 64,65,66 run and return to its 63 baseline on the next cell.
            PondApproach nearest = null;
            for (int direction = -1; direction <= 1; direction += 2) {
                for (int distance = 1; distance <= 3; distance++) {
                    int pond = waterLevelAt(x + stepX * direction * distance, z + stepZ * direction * distance);
                    if (pond <= 0) continue;
                    if (nearest != null && nearest.pondWaterY() != pond - 1) return null;
                    if (nearest == null || distance < nearest.distance()) nearest = new PondApproach(pond - 1, distance);
                    break;
                }
            }
            return nearest;
        }

        private record PondApproach(int pondWaterY, int distance) { }

        private ChunkMask maskAt(int x, int z) {
            int chunkX = Math.floorDiv(x, CHUNK_SIZE);
            int chunkZ = Math.floorDiv(z, CHUNK_SIZE);
            long key = ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
            ChunkMask mask = chunks.get(key);
            if (mask == null) {
                mask = build(chunkX, chunkZ);
                chunks.put(key, mask);
            }
            return mask;
        }

        private ChunkMask build(int chunkX, int chunkZ) {
            ChunkGenerator currentGenerator = generator();
            if (currentGenerator == null) return ChunkMask.EMPTY;
            NaturalEcology.PlannedWaterLevels levels = NaturalEcology.plannedWaterLevels(currentGenerator);
            if (levels == null) return ChunkMask.EMPTY;
            int minX = chunkX * CHUNK_SIZE;
            int minZ = chunkZ * CHUNK_SIZE;
            boolean[] blocked = new boolean[CHUNK_SIZE * CHUNK_SIZE];
            short[] waterLevels = new short[CHUNK_SIZE * CHUNK_SIZE];
            short[] groundTops = new short[CHUNK_SIZE * CHUNK_SIZE];
            Map<Long, LocalTerrainProvider.HeightmapData> groundTiles = new java.util.HashMap<>();
            for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
                for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                    int index = localZ * CHUNK_SIZE + localX;
                    int x = minX + localX, z = minZ + localZ;
                    int level = levels.levelAt(x, z);
                    waterLevels[index] = (short) level;
                    groundTops[index] = (short) originalGroundTop(groundTiles, x, z);
                    blocked[index] = level > 0 || levels.nearestLevel(x, z, SHORE_MARGIN) > 0;
                }
            }
            // Only use DEM tiles fetched above for this chunk's original ground.
            // A missing neighbouring tile has a fixed answer independent of model cache eviction or chunk order.
            int halo = ValleyCrossSection.HALO, side = CHUNK_SIZE + 2 * halo, size = TerrainDiffusionConfig.tileSize();
            short[] cachedGround = new short[side * side];
            Arrays.fill(cachedGround, (short) ValleyCrossSection.MISSING);
            for (var entry : groundTiles.entrySet()) {
                var tile = entry.getValue();
                if (tile == null || tile.heightmap == null) continue;
                int x0 = (int) (entry.getKey() >> 32), z0 = entry.getKey().intValue();
                int left = Math.max(x0, minX - halo), right = Math.min(x0 + size, minX + CHUNK_SIZE + halo);
                for (int z = Math.max(z0, minZ - halo); z < Math.min(z0 + size, minZ + CHUNK_SIZE + halo); z++)
                    System.arraycopy(tile.heightmap[z - z0], left - x0, cachedGround,
                            (z - minZ + halo) * side + left - minX + halo, right - left);
            }
            return new ChunkMask(blocked, waterLevels, groundTops, cachedGround);
        }

        private int originalGroundTop(Map<Long, LocalTerrainProvider.HeightmapData> tiles, int x, int z) {
            int size = TerrainDiffusionConfig.tileSize();
            int x0 = Math.floorDiv(x, size) * size, z0 = Math.floorDiv(z, size) * size;
            long key = ((long) x0 << 32) ^ (z0 & 0xffffffffL);
            LocalTerrainProvider.HeightmapData data = tiles.computeIfAbsent(key,
                    ignored -> LocalTerrainProvider.getInstance().fetchHeightmap(z0, x0, z0 + size, x0 + size));
            if (data == null || data.heightmap == null) return Short.MIN_VALUE;
            return HeightConverter.convertToMinecraftHeight(data.heightmap[z - z0][x - x0]) - 1;
        }
    }

    private record ChunkMask(boolean[] blocked, short[] waterLevels, short[] groundTops, short[] haloGround) {
        private static final ChunkMask EMPTY = new ChunkMask(new boolean[CHUNK_SIZE * CHUNK_SIZE],
                new short[CHUNK_SIZE * CHUNK_SIZE], new short[CHUNK_SIZE * CHUNK_SIZE], new short[0]);

        private ChunkMask {
            if (blocked.length != CHUNK_SIZE * CHUNK_SIZE || waterLevels.length != CHUNK_SIZE * CHUNK_SIZE
                    || groundTops.length != CHUNK_SIZE * CHUNK_SIZE)
                throw new IllegalArgumentException("mask dimensions");
            blocked = Arrays.copyOf(blocked, blocked.length);
            waterLevels = Arrays.copyOf(waterLevels, waterLevels.length);
            groundTops = Arrays.copyOf(groundTops, groundTops.length);
        }

        private boolean blocks(int localX, int localZ) {
            return blocked[localZ * CHUNK_SIZE + localX];
        }

        private int waterLevel(int localX, int localZ) {
            return waterLevels[localZ * CHUNK_SIZE + localX];
        }

        private int groundTop(int localX, int localZ) {
            return groundTops[localZ * CHUNK_SIZE + localX];
        }

        private int cachedGround(int x, int z) {
            int halo = ValleyCrossSection.HALO, side = CHUNK_SIZE + 2 * halo;
            x += halo;
            z += halo;
            if (haloGround.length == 0 || x < 0 || x >= side || z < 0 || z >= side) return ValleyCrossSection.MISSING;
            short meters = haloGround[z * side + x];
            return meters == ValleyCrossSection.MISSING ? ValleyCrossSection.MISSING
                    : HeightConverter.convertToMinecraftHeight(meters) - 1;
        }
    }
}

