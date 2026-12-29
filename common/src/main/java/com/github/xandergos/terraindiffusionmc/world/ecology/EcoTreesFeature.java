package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;

import java.util.List;

/** Places a continuous ecological mix of direct tree configured features. */
public final class EcoTreesFeature extends Feature<NoneFeatureConfiguration> {
    private static final ResourceKey<ConfiguredFeature<?, ?>> OAK = key("minecraft", "oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> SPREADING_OAK = key("minecraft", "fancy_oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> BIRCH = key("minecraft", "birch");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TALL_BIRCH = key("minecraft", "super_birch_bees_0002");
    private static final ResourceKey<ConfiguredFeature<?, ?>> GIANT_PINE = key("minecraft", "mega_pine");
    private static final ResourceKey<ConfiguredFeature<?, ?>> SPRUCE = key("minecraft", "spruce");
    private static final ResourceKey<ConfiguredFeature<?, ?>> PINE = key("minecraft", "pine");
    private static final ResourceKey<ConfiguredFeature<?, ?>> ACACIA = key("minecraft", "acacia");
    private static final ResourceKey<ConfiguredFeature<?, ?>> JUNGLE = key("minecraft", "jungle_tree");
    private static final ResourceKey<ConfiguredFeature<?, ?>> OPEN_JUNGLE = key("minecraft", "jungle_tree_no_vine");
    private static final ResourceKey<ConfiguredFeature<?, ?>> GIANT_JUNGLE = key("minecraft", "mega_jungle_tree");
    private static final ResourceKey<ConfiguredFeature<?, ?>> GIANT_SPRUCE = key("minecraft", "mega_spruce");
    private static final ResourceKey<ConfiguredFeature<?, ?>> SWAMP_OAK = key("minecraft", "swamp_oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> MANGROVE = key("minecraft", "mangrove");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TERRALITH_OAK = key("terralith", "forest/vanilla/oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TERRALITH_BIRCH = key("terralith", "birch/trees_forest");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TERRALITH_SPRUCE = key("terralith", "taiga/mid/spruce_mid");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TERRALITH_PINE = key("terralith", "taiga/mid/pine_mid");

    public EcoTreesFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        BlockPos origin = context.origin();
        ChunkGenerator generator = context.chunkGenerator();
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        boolean independent = source != null && source.independentBiomes();
        int scale = WorldScaleManager.getCurrentScale();
        // Stand survival and short spruce crowns use the slope. No tree reads the cliff transects.
        var surface = !independent ? NaturalEcology.surfaceSample(generator, origin.getX(), origin.getZ())
                : source.habitatRevision() == 2
                ? NaturalEcology.habitatSample(generator, origin.getX(), origin.getZ(), scale)
                : NaturalEcology.reliefSample(generator, origin.getX(), origin.getZ(), scale);
        if (surface == null || surface.climate().biomeId() == 0) return false;
        EcologyClassifier.Sample sample = surface.climate();
        WorldGenLevel level = context.level();
        WetlandEcology.Weights habitat = WetlandEcology.weights(sample);
        float chance = CanopyPolicy.baseChance(sample, habitat, surface.elevation(), level.getSeed(),
                origin.getX(), origin.getZ(), scale);
        boolean realism = Realism.enabled(generator);
        float age = 0;
        String path = null;
        if (realism) {
            path = EcoGroundcoverFeature.ecologyPath(level, origin);
            if (path == null || PlantHabitat.isExtreme(path)) return false;
            age = Habitat.maturity(level.getSeed(), origin.getX(), origin.getZ(), scale);
            chance *= Habitat.density(age, sample);
        }
        StandClimate stand = independent && surface.terrainBiomeId() == 0 && habitat.total() < .05f
                ? StandClimate.at(sample, surface.elevation(), surface.hillslope(), level.getSeed(),
                        origin.getX(), origin.getZ(), scale) : null;
        if (source.naturalTerrainProfile() >= 2 && source.ecologyShowcase().isEmpty())
            chance *= CanopyPolicy.alpineFactor(sample, surface.elevation(), stand != null);
        float recovery = independent && source.naturalTerrainProfile() >= 4 && source.ecologyShowcase().isEmpty()
                ? ForestFloor.treeRecovery(surface.trace().slide(), age) : 1;
        float attempt = context.random().nextFloat();
        float beforeStand = chance;
        if (stand != null) {
            chance = CanopyPolicy.shelteredChance(chance, stand.treeChance(chance),
                    stand.survival(), stand.winter(), stand.wind(), stand.clearing()) * recovery;
        } else chance *= recovery;
        boolean trace = HabitatTrace.enabled() && independent && source.naturalTerrainProfile() == 6
                && source.ecologyShowcase().isEmpty()
                && HabitatTrace.watches(origin.getX() & ~15, origin.getZ() & ~15);
        if (trace) {
            HabitatTrace.record(origin.getX(), origin.getY(), origin.getZ(), "plant.treeDraw",
                    "path=" + path + " temperature=" + sample.temperature() + " moisture=" + sample.moisture()
                    + " slope=" + sample.slope() + " coldFactor=" + CanopyPolicy.coldFactor(sample.temperature())
                    + " before=" + beforeStand + " limited=" + (stand == null ? beforeStand : stand.treeChance(beforeStand))
                    + " wind=" + (stand == null ? "none" : stand.wind()) + " recovery=" + recovery
                    + " after=" + chance + " shrub=" + (stand == null ? 0 : stand.scrubChance() * recovery)
                    + " draw=" + attempt);
        }
        if (stand != null && attempt >= chance && attempt < chance + stand.scrubChance() * recovery) {
            if (trace) HabitatTrace.record(origin.getX(), origin.getY(), origin.getZ(), "plant.treeForm", "scrub");
            return ForestLayers.acaciaScrub(level, origin);
        }
        if (attempt >= chance) return false;

        Registry<ConfiguredFeature<?, ?>> registry = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE);
        boolean coastalCanopy = FeatureEcologyMath.coastalTropicalCanopy(
                sample.temperature(), sample.moisture(), sample.slope(), sample.marineInfluence());
        // Do not trade an exposed sand-tip acacia for another perched tree. The
        // connected-land condition applies only to the humid coastal canopy.
        if (coastalCanopy && !hasCoastalLandFootprint(level, origin)) return false;
        boolean saturatedWetland = FeatureEcologyMath.wetlandSedimentCore(
                habitat.freshwaterSwamp(), habitat.mangrove(),
                sample.wetness(), sample.slope());
        Form choice = choose(surface, habitat, context.random(), saturatedWetland, coastalCanopy, stand != null);
        if (choice == null) return false;
        BlockPos wetlandRoot = choice.wetland() ? shallowWetlandRoot(level, origin) : null;
        if (choice == Form.MANGROVE && wetlandRoot == null && !mangroveSite(level, origin, sample)) {
            // A saturated mangrove site without real mud/water support is not a
            // dry woodland site.  Leave it empty rather than planting a normal
            // tree in the wet core.
            if (saturatedWetland) return false;
            choice = CanopyPolicy.dryForm(sample, habitat, surface.elevation(), coastalCanopy,
                    context.random().nextFloat(), stand != null);
        }
        // Every dry route, including a rejected mangrove, keeps the configured
        // feature's original air placement. Only a verified shallow basin moves
        // the root down into its lowest water cell.
        BlockPos treeOrigin = choice.wetland() && wetlandRoot != null ? wetlandRoot : origin;
        // Check after every fallback has resolved: a rejected mangrove is now
        // a dry choice too. Actual mud overrides a differing climate sample.
        if (!choice.wetland() && !FeatureEcologyMath.allowsDryTree(saturatedWetland,
                level.getBlockState(treeOrigin.below()).is(Blocks.MUD))) return false;
        if (!choice.wetland() && habitat.freshwaterSwamp() + habitat.mangrove() + habitat.riparian() > .1f
                && !hasDryBankFootprint(level, treeOrigin.below())) return false;
        // A swamp oak can use wet mud, but it must still have a bank under its
        // root footprint.  Do not grow it from a one-column corner between
        // deeper water cells; mangrove arches deliberately keep their own
        // water-rooting behaviour.
        if (choice == Form.SWAMP_OAK && !hasGroundedSwampOakFootprint(level, treeOrigin)) return false;
        float variant = 0;
        if (realism && !choice.wetland()) {
            variant = (FeatureEcologyMath.decorationSeed(level.getSeed(), origin.getX(), origin.getZ(),
                    0x43524F574EL) >>> 40) * 0x1.0p-24f;
            choice = Habitat.succession(choice, sample, age, variant);
            if (stand != null) {
                float species = (FeatureEcologyMath.decorationSeed(level.getSeed(), origin.getX(), origin.getZ(),
                        0x53504543494553L) >>> 40) * 0x1.0p-24f;
                choice = stand.tree(choice, age, species);
            }
        }
        FluidState fluid = level.getFluidState(treeOrigin);
        BlockState support = choice == Form.MANGROVE
                ? Blocks.MANGROVE_PROPAGULE.defaultBlockState()
                : Blocks.OAK_SAPLING.defaultBlockState();
        // A vanilla tree feature performs its own clearance checks. Its wet root
        // placement is allowed only on a one/two-block source-water bed we have
        // already checked for natural wetland soil; dry trees retain sapling
        // survival exactly as before.
        boolean supported = choice.wetland()
                ? fluid.is(Fluids.WATER) || support.canSurvive(level, treeOrigin)
                : fluid.isEmpty() && support.canSurvive(level, treeOrigin);
        if (trace) HabitatTrace.record(treeOrigin.getX(), treeOrigin.getY(), treeOrigin.getZ(), "plant.treeSupport",
                "form=" + choice + " below=" + BuiltInRegistries.BLOCK
                        .getKey(level.getBlockState(treeOrigin.below()).getBlock()) + " supported=" + supported);
        if (!supported) return false;
        // Vanilla giant trunks occupy a 2x2 square towards positive X/Z. Do not let their
        // dirt setters fill an unsupported bank or replace submerged ground.
        if (choice.giant() && !giantFootprint(level, treeOrigin))
            choice = choice == Form.GIANT_SPRUCE ? Form.SPRUCE : Form.JUNGLE;
        var key = treeKey(choice);
        if (realism) {
            if (choice == Form.SHORT_SPRUCE) {
                var slope = surface.hillslope();
                var crown = independent && source.naturalTerrainProfile() == 6 && source.ecologyShowcase().isEmpty()
                        ? CanopyPolicy.spruceCrown(level.getSeed(), origin.getX(), origin.getZ(),
                                scale, slope.eastDrop(), slope.southDrop())
                        : CanopyPolicy.Crown.LEGACY;
                if (trace) HabitatTrace.record(treeOrigin.getX(), treeOrigin.getY(), treeOrigin.getZ(),
                        "plant.treeForm", "form=" + choice + " variant=" + variant + " crown=" + crown);
                return ForestLayers.windPrunedSpruce(level, treeOrigin, variant, independent, crown);
            }
            if (choice == Form.BIRCH && age > .60f && variant < .64f) key = TALL_BIRCH;
            if (choice == Form.GIANT_SPRUCE && variant < .12f) key = GIANT_PINE;
        }
        ConfiguredFeature<?, ?> tree = independent || choice == Form.SHORT_SPRUCE
                ? directTree(registry, key) : directTree(registry, key, terralithVariant(key));
        if (trace) HabitatTrace.record(treeOrigin.getX(), treeOrigin.getY(), treeOrigin.getZ(),
                "plant.treeForm", "form=" + choice + " key=" + key.location() + " available=" + (tree != null));
        return tree != null && tree.place(level, generator, context.random(), treeOrigin);
    }

    private static ConfiguredFeature<?, ?> directTree(Registry<ConfiguredFeature<?, ?>> registry,
                                                        ResourceKey<ConfiguredFeature<?, ?>> vanilla,
                                                        ResourceKey<ConfiguredFeature<?, ?>> terralith) {
        if (terralith == vanilla) return directTree(registry, vanilla);
        ConfiguredFeature<?, ?> custom = directTree(registry, terralith);
        return custom != null ? custom : directTree(registry, vanilla);
    }

    private static ConfiguredFeature<?, ?> directTree(Registry<ConfiguredFeature<?, ?>> registry,
                                                        ResourceKey<ConfiguredFeature<?, ?>> key) {
        return registry.getHolder(key)
                .map(Holder::value)
                .filter(feature -> feature.feature() instanceof TreeFeature)
                .orElse(null);
    }

    private static Form choose(NaturalEcology.SurfaceSample surface, WetlandEcology.Weights wetland,
                               RandomSource random, boolean saturatedWetland, boolean coastalCanopy, boolean hasStand) {
        Form wet = CanopyPolicy.wetlandForm(wetland, random.nextFloat());
        if (wet != null || saturatedWetland) return wet;
        return CanopyPolicy.dryForm(surface.climate(), wetland, surface.elevation(), coastalCanopy,
                random.nextFloat(), hasStand);
    }

    /** eco_trees has a dry-only placement filter. Sample the missing flooded columns in the
     * profile-6 bank pass, before lily pads. Neither the dry draw stream nor the JSON changes. */
    static boolean placeInWater(FeaturePlaceContext<NoneFeatureConfiguration> context, BlockPos bank,
                                NaturalEcology.SurfaceSample surface, WetlandEcology.Weights wet, int scale,
                                List<EcoSurfaceFeature.StructureProtection> structures) {
        var level = context.level();
        var s = surface.climate();
        int x = bank.getX(), z = bank.getZ();
        long seed = level.getSeed();
        // Each dry column receives 32/256 attempts on average. Match that budget on water only.
        if (s.temperature() <= 0 || !FeatureEcologyMath.coordinateChance(seed, x, z, 0x54494445L, 32f / 256)
                || !level.getBlockState(bank).isAir() || !level.getBlockState(bank.below()).is(Blocks.WATER))
            return false;
        BlockPos root = shallowWetlandRoot(level, bank);
        if (root == null || !level.getBlockState(root).is(Blocks.WATER)
                || SurfaceRiverCurrents.get(level.getChunk(bank), x & 15, z & 15) != null
                || EcoSurfaceFeature.intersectsStructureEnvelope(structures, root)
                || EcoSurfaceFeature.intersectsStructureEnvelope(structures, root.below())) return false;
        float age = Habitat.maturity(seed, x, z, scale);
        float chance = CanopyPolicy.baseChance(s, wet, surface.elevation(), seed, x, z, scale)
                * Habitat.density(age, s) * ForestFloor.treeRecovery(surface.trace().slide(), age);
        var random = RandomSource.create(FeatureEcologyMath.decorationSeed(seed, x, z, 0x524F4F5453L));
        if (random.nextFloat() >= chance) return false;
        Form choice = CanopyPolicy.wetlandForm(wet, random.nextFloat());
        if (choice == null || choice == Form.SWAMP_OAK && !hasGroundedSwampOakFootprint(level, root))
            return false;
        String rootBiome = EcoGroundcoverFeature.ecologyPath(level, root);
        if (rootBiome == null || !CanopyPolicy.wetlandTrees(rootBiome)) return false;
        // Mangrove roots can spread eight blocks. Keep that footprint away from occupied
        // structure pieces and, as for short spruce, unknown neighbouring structure envelopes.
        int radius = choice == Form.MANGROVE ? 8 : 4;
        for (var protection : structures) {
            var box = protection.piece().getBoundingBox();
            if (box.intersects(x - radius, z - radius, x + radius, z + radius)
                    && box.maxY() >= root.getY() - 15 && box.minY() <= root.getY() + 24) return false;
        }
        for (int cx = (x - radius) >> 4; cx <= (x + radius) >> 4; cx++) {
            for (int cz = (z - radius) >> 4; cz <= (z + radius) >> 4; cz++) {
                if (cx == x >> 4 && cz == z >> 4) continue;
                if (!level.getChunk(cx, cz).getAllReferences().isEmpty()) return false;
            }
        }
        var tree = directTree(level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE), treeKey(choice));
        return tree != null && tree.place(level, context.chunkGenerator(), random, root);
    }

    private static ResourceKey<ConfiguredFeature<?, ?>> treeKey(Form form) {
        return switch (form) {
            case SPRUCE, SHORT_SPRUCE -> SPRUCE;
            case PINE -> PINE;
            case GIANT_SPRUCE -> GIANT_SPRUCE;
            case OAK -> OAK;
            case SPREADING_OAK -> SPREADING_OAK;
            case BIRCH -> BIRCH;
            case ACACIA -> ACACIA;
            case JUNGLE -> JUNGLE;
            case GIANT_JUNGLE -> GIANT_JUNGLE;
            case OPEN_JUNGLE -> OPEN_JUNGLE;
            case MANGROVE -> MANGROVE;
            case SWAMP_OAK -> SWAMP_OAK;
        };
    }

    private static boolean giantFootprint(WorldGenLevel level, BlockPos origin) {
        for (int dx = 0; dx <= 1; dx++) for (int dz = 0; dz <= 1; dz++) {
            BlockPos soil = origin.offset(dx, -1, dz);
            if (!dryLandSoil(level, soil) || level.getBlockState(soil).is(Blocks.MUD)) return false;
        }
        return true;
    }

    private static ResourceKey<ConfiguredFeature<?, ?>> terralithVariant(ResourceKey<ConfiguredFeature<?, ?>> vanilla) {
        if (vanilla == OAK) return TERRALITH_OAK;
        if (vanilla == BIRCH) return TERRALITH_BIRCH;
        if (vanilla == SPRUCE) return TERRALITH_SPRUCE;
        if (vanilla == PINE) return TERRALITH_PINE;
        return vanilla;
    }

    /** Lowland mangrove interiors can root in exposed wet mud between inundations.
     * Retain native propagule support, air clearance and the water-edge route for other soils.
     */
    private static boolean mangroveSite(WorldGenLevel level, BlockPos origin, EcologyClassifier.Sample sample) {
        if (!level.getBlockState(origin).isAir() || !level.getFluidState(origin).isEmpty()
                || !Blocks.MANGROVE_PROPAGULE.defaultBlockState().canSurvive(level, origin))
            return false;
        BlockPos bank = origin.below();
        if (sample.marineInfluence() >= .45f && level.getBlockState(bank).is(Blocks.MUD)) return true;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (shallowStillWater(level, bank.relative(direction))) return true;
        }
        return false;
    }

    /** Returns the lowest source-water cell in a shallow natural wetland column.
     * Tree features receive the same root position vanilla uses for water-grown
     * trees, rather than an air position above the water surface.
     */
    private static BlockPos shallowWetlandRoot(WorldGenLevel level, BlockPos origin) {
        BlockPos water = level.getFluidState(origin).is(Fluids.WATER) ? origin : origin.below();
        int depth = CanopyPolicy.rootingDepth(offset -> {
            FluidState fluid = level.getFluidState(water.below(offset));
            return fluid.is(Fluids.WATER) && fluid.isSource();
        }, offset -> isWetlandSoil(level.getBlockState(water.below(offset))));
        return depth == 0 ? null : water.below(depth - 1);
    }

    private static boolean isWetlandSoil(BlockState state) {
        return state.is(Blocks.MUD) || state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL);
    }

    // Land on two adjoining sides connects the trunk to a bank. A single
    // narrow spit, isolated cap, or water-covered soil beneath a clear surface
    // is not a dry-tree site. Mangrove root arches use their own placement.
    private static boolean hasDryBankFootprint(WorldGenLevel level, BlockPos base) {
        boolean eastWest = false, northSouth = false;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos inner = dryGroundNear(level, base.relative(dir));
            if (inner == null || dryGroundNear(level, inner.relative(dir)) == null) continue;
            if (dir.getAxis() == Direction.Axis.X) eastWest = true;
            else northSouth = true;
            if (eastWest && northSouth) return true;
        }
        return false;
    }

    /** A coastal canopy needs an actual bank, not one grass column on a beach. */
    private static boolean hasCoastalLandFootprint(WorldGenLevel level, BlockPos origin) {
        BlockPos base = origin.below();
        if (!dryLandSoil(level, base)) return false;
        boolean eastWest = false, northSouth = false;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (!dryLandSoil(level, base.relative(direction))) continue;
            if (direction.getAxis() == Direction.Axis.X) eastWest = true;
            else northSouth = true;
        }
        return eastWest && northSouth;
    }

    private static boolean dryLandSoil(WorldGenLevel level, BlockPos pos) {
        return level.getBlockState(pos).is(BlockTags.DIRT)
                && level.getFluidState(pos.above()).isEmpty();
    }

    private static BlockPos dryGroundNear(WorldGenLevel level, BlockPos column) {
        for (int dy = 1; dy >= -1; dy--) {
            BlockPos ground = column.offset(0, dy, 0);
            BlockState soil = level.getBlockState(ground);
            if (!soil.is(Blocks.MUD) && isWetlandSoil(soil)
                    && level.getFluidState(ground.above()).isEmpty()
                    && !level.getBlockState(ground.above()).blocksMotion()) return ground;
        }
        return null;
    }

    /**
     * Every cardinal cell must retain natural ground at the intended tree base
     * or one step below it.  This admits a gentle bank while rejecting a root
     * perched above a two-block water drop.  The check is only for swamp-oak
     * wetland placement, not mangrove root arches or ordinary forest trees.
     */
    private static boolean hasGroundedSwampOakFootprint(WorldGenLevel level, BlockPos treeOrigin) {
        BlockPos base = treeOrigin.below();
        return naturalGroundAtOrOneBelow(level, base.relative(Direction.NORTH))
                && naturalGroundAtOrOneBelow(level, base.relative(Direction.SOUTH))
                && naturalGroundAtOrOneBelow(level, base.relative(Direction.EAST))
                && naturalGroundAtOrOneBelow(level, base.relative(Direction.WEST));
    }

    private static boolean naturalGroundAtOrOneBelow(WorldGenLevel level, BlockPos pos) {
        return isWetlandSoil(level.getBlockState(pos))
                || isWetlandSoil(level.getBlockState(pos.below()));
    }

    private static boolean shallowStillWater(WorldGenLevel level, BlockPos water) {
        FluidState surface = level.getFluidState(water);
        if (!surface.is(Fluids.WATER) || !surface.isSource()) return false;
        BlockPos below = water.below();
        FluidState lower = level.getFluidState(below);
        if (!lower.is(Fluids.WATER)) return true;
        return lower.isSource() && !level.getFluidState(below.below()).is(Fluids.WATER);
    }

    private static ResourceKey<ConfiguredFeature<?, ?>> key(String namespace, String path) {
        return ResourceKey.create(Registries.CONFIGURED_FEATURE, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }
}
