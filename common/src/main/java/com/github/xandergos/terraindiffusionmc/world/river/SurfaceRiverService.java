package com.github.xandergos.terraindiffusionmc.world.river;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureRiverView;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Apply the saved basin after carvers and before features, writing only the current chunk. */
public final class SurfaceRiverService {
    private SurfaceRiverService() { }

    public static SurfaceRiverPlan plan(ServerLevel level) {
        var state = WorldSurfaceRiverState.state(level);
        if (state == null) throw new IllegalStateException("No TD surface river plan for this level");
        if (state.atlas() != null) throw new IllegalStateException("Infinite surface rivers require a block position");
        return state.plan();
    }

    public static int tileSize(ServerLevel level) {
        var state = WorldSurfaceRiverState.state(level);
        return state == null ? 0 : state.atlas() == null ? state.terrain().settings.span() : state.atlas().span();
    }

    public static Map<String, Long> metrics(ServerLevel level) {
        var state = WorldSurfaceRiverState.state(level);
        return state == null || state.atlas() == null ? Map.of() : state.atlas().metrics();
    }

    public static CompletableFuture<SurfaceRiverPlan> prepare(ServerLevel level, int x, int z) {
        var state = WorldSurfaceRiverState.state(level);
        if (state == null) return CompletableFuture.failedFuture(new IllegalStateException("Surface rivers disabled"));
        var atlas = state.atlas();
        return atlas == null ? CompletableFuture.completedFuture(state.plan())
                : atlas.request(atlas.key(x, z)).thenApply(SurfaceRiverAtlas.Core::plan);
    }

    public static SurfaceRiverPlan plan(ServerLevel level, int x, int z) {
        var state = WorldSurfaceRiverState.state(level);
        if (state == null || state.atlas() == null) return plan(level);
        return lookup(state.atlas(), x, z).plan();
    }

    public static RiverGeometry.Column column(ServerLevel level, int x, int z) {
        var state = WorldSurfaceRiverState.state(level);
        if (state != null && state.atlas() != null) return lookup(state.atlas(), x, z).column(x, z);
        if (state == null || !state.terrain().settings.contains(x, z))
            return new RiverGeometry.Column(false, 0, Integer.MIN_VALUE, 0, 0, -3);
        return state.plan().column(x, z, state.terrain().ground(x, z));
    }

    /** Immutable snapshot, including only already-computed catchments. Never schedules terrain. */
    public static java.util.List<SurfaceLakes.Lake> knownLakes(ServerLevel level) {
        var state = WorldSurfaceRiverState.state(level);
        return state == null || state.atlas() == null ? java.util.List.of() : state.atlas().knownLakes();
    }

    /** Called during the pinned CARVERS step, before marking any geology in this chunk. */
    public static SurfaceLakes lakesForCarving(ServerLevel level, int x, int z) {
        var state = WorldSurfaceRiverState.state(level);
        return state == null || state.atlas() == null || state.atlas().version() < SurfaceRiverTiles.LAKES
                ? SurfaceLakes.EMPTY : lookup(state.atlas(), x, z).lakes();
    }

    /** A missing plan is control flow inside a generation step, never evidence of a dry area. */
    public static final class Deferred extends RuntimeException {
        private final long key;
        private Deferred(long key) {
            super(null, null, false, false);
            this.key = key;
        }
    }

    private record Attempt(SurfaceRiverAtlas atlas, Map<Long, SurfaceRiverAtlas.Core> pinned) { }
    private static final ThreadLocal<Attempt> ACTIVE = new ThreadLocal<>();

    private static SurfaceRiverAtlas.Core lookup(SurfaceRiverAtlas atlas, int x, int z) {
        long key = atlas.key(x, z);
        Attempt active = ACTIVE.get();
        if (active == null || active.atlas != atlas) {
            var existing = atlas.cached(key);
            if (existing == null) throw new IllegalStateException("Prepare surface river region first at " + x + ", " + z);
            return existing;
        }
        var core = active.pinned.get(key);
        if (core == null) {
            core = atlas.cached(key);
            if (core == null) throw new Deferred(key);
            active.pinned.put(key, core);
        }
        return core;
    }

    /** Structure candidates request plans on demand. Carvers acquire theirs before mutating the chunk. */
    public static CompletableFuture<ChunkAccess> generate(ServerLevel level, ChunkAccess chunk, boolean carving,
            Supplier<CompletableFuture<ChunkAccess>> work) {
        var state = WorldSurfaceRiverState.state(level);
        if (state == null || state.atlas() == null) return work.get();
        return attempt(new Attempt(state.atlas(), new HashMap<>()), chunk, carving, work);
    }

    private static CompletableFuture<ChunkAccess> attempt(Attempt current, ChunkAccess chunk, boolean carving,
            Supplier<CompletableFuture<ChunkAccess>> work) {
        var previous = ACTIVE.get();
        ACTIVE.set(current);
        try {
            if (carving) lookup(current.atlas, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ());
            return work.get();
        } catch (Deferred missing) {
            // No chunk, atlas, or structure lock is held while inference runs. A
            // successful structure start is skipped by vanilla on subsequent passes.
            return current.atlas.request(missing.key).thenComposeAsync(core -> {
                current.pinned.put(missing.key, core);
                return attempt(current, chunk, carving, work);
            }, Util.backgroundExecutor());
        } finally {
            if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous);
        }
    }

    static StructureRiverView structureView(SurfaceRiverAtlas atlas, boolean realism) {
        return new StructureRiverView() {
            public boolean realisticSettlements() { return realism; }
            public boolean touchesChunk(int cx, int cz) {
                return lookup(atlas, cx << 4, cz << 4).touchesChunk(cx, cz);
            }
            public RiverGeometry.Column column(int x, int z) { return lookup(atlas, x, z).column(x, z); }
            public int ground(int x, int z) { return lookup(atlas, x, z).ground(x, z); }

            private final SurfaceRiverBanks banks = new SurfaceRiverBanks((x, z) -> lookup(atlas, x, z));
            public Bank bank(int x, int z) { return banks.nearest(x, z); }
        };
    }

    public static void apply(WorldGenRegion region, ChunkAccess chunk) {
        var state = WorldSurfaceRiverState.state(region.getLevel());
        if (state == null) return;
        var pos = chunk.getPos();
        var core = state.atlas() == null ? null : lookup(state.atlas(), pos.getMinBlockX(), pos.getMinBlockZ());
        var plan = core == null ? state.plan() : core.plan();
        if (!(core == null ? plan.touchesChunk(pos.x, pos.z) : core.touchesChunk(pos.x, pos.z))) return;
        var terrain = state.terrain();
        long seed = core == null ? terrain.settings.seed() : state.atlas().seed();
        boolean modern = core != null || terrain.version() >= 2;
        boolean naturalBed = core != null && state.atlas().version() >= 5;
        boolean gentleShore = core != null && state.atlas().version() >= 6;
        boolean shapedChannel = core != null && state.atlas().version() >= 7;
        var block = new BlockPos.MutableBlockPos();
        boolean changed = false;
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int x = pos.getMinBlockX() + lx, z = pos.getMinBlockZ() + lz;
            if (core == null && !terrain.settings.contains(x, z)) continue;
            var sample = plan.sample(x, z, core == null ? terrain.ground(x, z) : core.ground(x, z));
            var c = core == null ? sample.column() : core.combine(x, z, sample.column());
            if (!c.active() || c.sealY() < chunk.getMinBuildHeight()
                    || Math.max(c.groundY(), c.waterY()) >= chunk.getMaxBuildHeight()) continue;
            boolean wet = c.waterY() > c.groundY();
            int floor = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, lx, lz);
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
            // combine returns the original record by identity for an unmodified river.
            if (core != null && c != sample.column()) {
                int liner = Math.max(chunk.getMinBuildHeight(), core.liner(x, z, c.sealY()));
                fillLake(chunk, block, x, z, c, top, floor, liner, seed, sample.scale(), core.lakes().delta(x, z));
                changed = true;
                continue;
            }
            int bankDetail = modern && !wet ? sample.bankDetail(floor) : 0;
            int groundY = Math.min(chunk.getMaxBuildHeight() - 1, c.groundY() + bankDetail);
            int clearTop = Math.min(chunk.getMaxBuildHeight() - 1, modern ? top : Math.max(top, c.originalGroundY()));
            var original = chunk.getBlockState(block.set(x, floor, z));
            if (!original.is(BlockTags.DIRT) && !original.is(Blocks.SAND) && !original.is(Blocks.RED_SAND)
                    && !original.is(Blocks.GRAVEL) && !original.is(Blocks.CLAY)
                    && !(modern && original.is(BlockTags.BASE_STONE_OVERWORLD)))
                original = Blocks.STONE.defaultBlockState();

            // Keep the planned wet bed and seal continuous even where a carver
            // removed the expected floor. Tie the liner into nearby real terrain
            // without filling a deep cave or ravine all the way to its floor.
            int anchor = modern ? Math.max(floor, c.sealY() - 2 * sample.scale()) : c.originalGroundY();
            int bottom = Math.min(c.sealY(), anchor);
            if (modern) bottom = Math.max(chunk.getMinBuildHeight(), bottom);
            boolean sandyBank = !wet && sample.variedBanks() && !sample.rockLedge()
                    && SurfaceRiverMaterials.sandyBank(chunk, original, x, floor, z);
            int cut = floor - groundY;
            int cliffHeight = !wet && sample.variedBanks() && sample.rapids() && !sandyBank
                    && sample.shore() != null && cut >= 2 ? groundY - sample.shoreWater() : 0;
            var bank = shapedChannel && !wet
                    ? SurfaceRiverMaterials.bankSediment(seed, x, z, sample, cut, sandyBank, cliffHeight)
                    : SurfaceRiverHydraulics.Sediment.ORIGINAL;
            boolean rockFace = sample.exposedRock() || cliffHeight > 1 && bank == SurfaceRiverHydraulics.Sediment.ROCK;
            for (int y = bottom; y < groundY; y++) {
                var fill = !wet && !rockFace && y >= groundY - 2 ? Blocks.DIRT : Blocks.STONE;
                if (sandyBank && y >= groundY - 2) {
                    boolean red = original.is(Blocks.RED_SAND);
                    fill = y == groundY - 1 ? (red ? Blocks.RED_SAND : Blocks.SAND)
                            : (red ? Blocks.RED_SANDSTONE : Blocks.SANDSTONE);
                }
                chunk.setBlockState(block.set(x, y, z), fill.defaultBlockState(), false);
            }
            block.set(x, groundY - 1, z);
            boolean support = chunk.getBlockState(block).isFaceSturdy(chunk, block, Direction.UP);
            double speed = 0;
            if (naturalBed && wet) {
                speed = SurfaceRiverHydraulics.speedV5(sample);
            } else if (modern && wet) {
                int depth = c.waterY() - groundY;
                speed = sample.confinement() > 1
                        ? SurfaceRiverHydraulics.speedV4(sample.slope(), depth, c.halfWidth(), sample.scale(),
                                sample.normalizedOffset(), sample.bend(), sample.confinement())
                        : SurfaceRiverHydraulics.speedV2(sample.slope(), depth, c.halfWidth(), sample.scale(),
                                sample.normalizedOffset(), sample.bend());
            }
            BlockState surface;
            if (shapedChannel) {
                surface = wet ? SurfaceRiverMaterials.bedV7(original, seed, x, z, sample, support, speed)
                        : SurfaceRiverMaterials.bankV7(original, seed, x, z, sample, support, bank, sandyBank);
            } else if (gentleShore && !wet) {
                surface = SurfaceRiverMaterials.bankV6(original, seed, x, z, sample, support, floor - groundY);
            } else if (naturalBed) {
                surface = wet ? SurfaceRiverMaterials.bedV5(original, seed, x, z, sample, support, speed)
                        : SurfaceRiverMaterials.bankV5(original, seed, x, z, sample, support, floor - groundY);
            } else if (modern) {
                surface = wet ? SurfaceRiverMaterials.bedV2(original, seed, x, z, sample, support, speed)
                        : SurfaceRiverMaterials.bankV2(original, seed, x, z, sample, support, floor - groundY);
            } else {
                surface = wet ? SurfaceRiverMaterials.bed(original, seed, x, z, sample, support)
                        : SurfaceRiverMaterials.bank(original, seed, x, z, sample, support);
            }
            chunk.setBlockState(block.set(x, groundY, z), surface, false);
            int end = Math.max(clearTop, c.waterY());
            for (int y = groundY + 1; y <= end; y++) {
                var fill = y <= c.waterY() ? Blocks.WATER : Blocks.AIR;
                chunk.setBlockState(block.set(x, y, z), fill.defaultBlockState(), false);
            }
            if (wet && chunk.getBlockState(block.set(x, c.waterY(), z)).is(Blocks.WATER)) {
                if (modern) SurfaceRiverCurrents.record(chunk, lx, lz, sample, speed);
                else SurfaceRiverCurrents.record(chunk, lx, lz, sample);
            }
            changed = true;
        }
        if (changed) Heightmap.primeHeightmaps(chunk,
                EnumSet.of(Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG));
    }

    private static void fillLake(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int z,
                                 RiverGeometry.Column c, int top, int floor, int liner, long seed, int scale, int delta) {
        int bed = c.groundY(), water = c.waterY();
        boolean wet = water > bed;
        // A rim is a seal only. Retain the biome soil, exposed rock and small variations
        // wherever the measured ground is already above the waterline.
        int cap = wet ? bed : Math.min(bed, c.sealY() + 2);
        for (int y = liner; y <= cap; y++) {
            var existing = chunk.getBlockState(pos.set(x, y, z));
            if (wet && y == bed) {
                var sediment = SurfaceRiverMaterials.lakeBed(existing, seed, x, z, scale, water - bed, delta);
                chunk.setBlockState(pos, sediment, false);
            } else if (y > floor || !existing.isFaceSturdy(chunk, pos, Direction.UP)
                    || !existing.getFluidState().isEmpty()) {
                chunk.setBlockState(pos, Blocks.CLAY.defaultBlockState(), false);
            }
        }
        if (!wet) return;
        for (int y = bed + 1; y <= Math.max(top, water); y++) {
            chunk.setBlockState(pos.set(x, y, z), (y <= water ? Blocks.WATER : Blocks.AIR).defaultBlockState(), false);
        }
    }
}
