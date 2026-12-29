package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.ecology.HabitatTrace;
import com.github.xandergos.terraindiffusionmc.world.ecology.NaturalEcology;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;

/** Read-only observation of one top-level decoration, scoped to an opt-in survey. */
public final class HabitatPlants implements AutoCloseable {
    private static final ThreadLocal<HabitatPlants> ACTIVE = new ThreadLocal<>();
    private enum Kind { TREE, FUNGUS, FLOOR, CEILING, REEF, AQUATIC }

    private final PlacementContext context;
    private final WorldGenLevel level;
    private final BlockPos origin;
    private final String feature;
    private final Kind kind;
    private final HabitatPlants previous;
    private final int[] passed;
    private int stage, startsInAir, scansEnded, attempts, successes;
    private BlockPos treeCandidate;

    public static boolean enabled() {
        return HabitatTrace.enabled();
    }

    public static HabitatPlants begin(PlacementContext context, BlockPos origin) {
        if (!HabitatTrace.watches(origin.getX(), origin.getZ())) return null;
        var feature = context.topFeature().orElseThrow();
        var key = context.getLevel().registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getKey(feature);
        if (key == null) return null;
        Kind kind = switch (key.toString()) {
            case "terrain-diffusion-mc:eco_trees" -> Kind.TREE;
            case "terrain-diffusion-mc:cave_fungi" -> Kind.FUNGUS;
            case "minecraft:lush_caves_vegetation" -> Kind.FLOOR;
            case "minecraft:lush_caves_ceiling_vegetation" -> Kind.CEILING;
            case "minecraft:warm_ocean_vegetation" -> Kind.REEF;
            case "minecraft:kelp_warm", "minecraft:kelp_cold", "hybrid_aquatic:bull_kelp",
                    "hybrid_aquatic:delesseria", "hybrid_aquatic:sargassum" -> Kind.AQUATIC;
            default -> key.getNamespace().equals("minecraft") && key.getPath().startsWith("seagrass")
                    ? Kind.AQUATIC : null;
        };
        if (kind == null) return null;
        var source = TerrainDiffusionBiomeSources.find(context.generator().getBiomeSource());
        if (source == null || !source.independentBiomes() || source.naturalTerrainProfile() != 6
                || !source.ecologyShowcase().isEmpty()) return null;
        return new HabitatPlants(context, origin, key.toString(), kind);
    }

    private HabitatPlants(PlacementContext context, BlockPos origin, String feature, Kind kind) {
        this.context = context;
        this.level = context.getLevel();
        this.origin = origin.immutable();
        this.feature = feature;
        this.kind = kind;
        this.passed = new int[context.topFeature().orElseThrow().placement().size()];
        this.previous = ACTIVE.get();
        ACTIVE.set(this);
    }

    public static HabitatPlants current(PlacementContext context) {
        if (!enabled()) return null;
        var active = ACTIVE.get();
        return active != null && context == active.context ? active : null;
    }

    public void startAttempt(BlockPos pos) {
        if (kind == Kind.TREE) treeCandidate = pos.immutable();
    }

    /** The chunk hook has already limited this to watched columns and returned writes.
     * Attribute synchronous writes to the candidate, including writes outside its origin chunk. */
    public static void treeWrite(ChunkAccess chunk, int x, int y, int z, BlockState before, BlockState requested) {
        var active = ACTIVE.get();
        if (active == null || active.treeCandidate == null) return;
        var actual = chunk.getBlockState(new BlockPos(x, y, z));
        HabitatTrace.record(x, y, z, "plant.treeWrite",
                "attempt=" + (active.attempts + 1) + " owner=" + active.origin.getX() + "," + active.origin.getZ()
                + " candidate=" + active.treeCandidate.toShortString() + " before=" + before
                + " requested=" + requested + " observed=" + actual);
    }

    @Override
    public void close() {
        if (previous == null) ACTIVE.remove();
        else ACTIVE.set(previous);
    }

    private static void log(BlockPos pos, String stage, String detail) {
        HabitatTrace.record(pos.getX(), pos.getY(), pos.getZ(), "plant." + stage, detail);
    }

    private String block(BlockPos pos) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
    }

    private String biome(BlockPos pos) {
        return level.getBiome(pos).unwrapKey().map(k -> k.location().toString()).orElse("unknown");
    }

    public Stream<BlockPos> observe(PlacementModifier modifier, Stream<BlockPos> result) {
        int index = stage++;
        return result.peek(pos -> {
            passed[index]++;
            if (modifier instanceof HeightRangePlacement && (kind == Kind.FUNGUS
                    || kind == Kind.CEILING || kind == Kind.FLOOR)) {
                var state = level.getBlockState(pos);
                boolean caveAir = state.is(Blocks.CAVE_AIR);
                if (state.is(Blocks.AIR) || kind == Kind.FUNGUS && caveAir) startsInAir++;
                if (kind == Kind.FLOOR && caveAir && level.getBiome(pos).is(Biomes.LUSH_CAVES)
                        && wetShelf(level, pos))
                    log(pos, "mossMiss", "floor=" + block(pos.below()));
            }
            if (modifier instanceof EnvironmentScanPlacement) {
                var cell = kind == Kind.CEILING ? pos.below() : pos.above();
                if (kind == Kind.FUNGUS || level.getBiome(cell).is(Biomes.LUSH_CAVES))
                    log(cell, "shelf", feature + " support=" + block(pos) + " biome=" + biome(cell)
                            + " cell=" + block(cell) + " light=" + level.getMaxLocalRawBrightness(cell)
                            + (kind == Kind.FUNGUS ? " survives="
                            + Blocks.BROWN_MUSHROOM.defaultBlockState().canSurvive(level, cell) : ""));
            }
        });
    }

    public void scanEnd(BlockPos start, BlockPos stop) {
        scansEnded++;
        if (kind != Kind.FUNGUS || start.getY() - stop.getY() != 10) return;
        var state = level.getBlockState(stop);
        if ((state.is(Blocks.AIR) || state.is(Blocks.CAVE_AIR))
                && biome(stop).equals("terrain-diffusion-mc:cave/fungal"))
            log(stop, "airLimit", "startY=" + start.getY());
    }

    /** Only inspect the returned placement and the actual target block. A successful feature
     * can still leave a different plant at the origin or write to an adjacent column. */
    public void attempt(BlockPos pos, boolean placed) {
        treeCandidate = null;
        attempts++;
        if (placed) successes++;
        if (kind == Kind.AQUATIC && !placed) return;
        String extra = kind == Kind.TREE ? " attempt=" + attempts + " owner=" + origin.getX() + "," + origin.getZ() : "";
        if (kind == Kind.AQUATIC || kind == Kind.REEF) {
            int x = pos.getX(), z = pos.getZ();
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            extra = " surfaceY=" + surface + " top=" + block(new BlockPos(x, surface, z))
                    + " open=" + NaturalEcology.sampleOpenWaterFraction(context.generator(), x, z);
        }
        log(pos, "attempt", feature + " returned=" + placed + " immediate=" + block(pos)
                + " below=" + block(pos.below()) + " biome=" + biome(pos) + extra);
    }

    private static boolean wetShelf(WorldGenLevel level, BlockPos pos) {
        var floor = level.getBlockState(pos.below());
        if (!level.getBlockState(pos).is(Blocks.CAVE_AIR) || !level.getBlockState(pos.above()).isAir()
                || !(floor.is(Blocks.STONE) || floor.is(Blocks.DEEPSLATE)
                || floor.is(Blocks.DIRT) || floor.is(Blocks.ANDESITE)) || !floor.is(BlockTags.MOSS_REPLACEABLE))
            return false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            var next = pos.relative(side);
            if ((pos.getX() >> 4) == (next.getX() >> 4) && (pos.getZ() >> 4) == (next.getZ() >> 4)
                    && level.getBlockState(next).is(Blocks.WATER)) return true;
        }
        return false;
    }

    public void finish(boolean placed) {
        var modifiers = context.topFeature().orElseThrow().placement();
        var counts = new StringBuilder(feature);
        for (int i = 0; i < stage; i++)
            counts.append(' ').append(modifiers.get(i).getClass().getSimpleName()).append('=').append(passed[i]);
        log(origin, "summary", counts + " startsInAir=" + startsInAir + " scanStops=" + scansEnded
                + " attempts=" + attempts + " successes=" + successes + " returned=" + placed);
    }
}
