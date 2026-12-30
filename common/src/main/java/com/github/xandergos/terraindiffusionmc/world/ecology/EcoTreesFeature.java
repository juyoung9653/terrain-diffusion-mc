package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WetlandEcology;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.ecology.CanopyPolicy.Form;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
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

/** Places a continuous ecological mix of direct tree configured features. */
public final class EcoTreesFeature extends Feature<NoneFeatureConfiguration> {
    private static final ResourceKey<ConfiguredFeature<?, ?>> OAK = key("minecraft", "oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> SPREADING_OAK = key("minecraft", "fancy_oak");
    private static final ResourceKey<ConfiguredFeature<?, ?>> BIRCH = key("minecraft", "birch");
    private static final ResourceKey<ConfiguredFeature<?, ?>> SPRUCE = key("minecraft", "spruce");
    private static final ResourceKey<ConfiguredFeature<?, ?>> TALL_BIRCH = key("minecraft", "super_birch_bees_0002");
    private static final ResourceKey<ConfiguredFeature<?, ?>> GIANT_PINE = key("minecraft", "mega_pine");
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
        var surface = NaturalEcology.surfaceSample(generator, origin.getX(), origin.getZ());
        if (surface == null || surface.climate().biomeId() == 0) return false;
        EcologyClassifier.Sample sample = surface.climate();
        WorldGenLevel level = context.level();
        int scale = WorldScaleManager.getCurrentScale();
        WetlandEcology.Weights habitat = WetlandEcology.weights(sample);
        float chance = FeatureEcologyMath.treePlacementChance(sample.treeCover(), level.getSeed(),
                origin.getX(), origin.getZ(), scale);
        float patch = FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x43414E4F5059L,
                origin.getX(), origin.getZ(), Math.max(24, 12 * scale));
        chance *= CanopyPolicy.establishment(sample, habitat, surface.elevation(), patch);
        var source = TerrainDiffusionBiomeSources.find(generator.getBiomeSource());
        if (source.naturalTerrainProfile() >= 2 && source.ecologyShowcase().isEmpty())
            chance *= FeatureEcologyMath.alpineTreeEstablishment(surface.elevation(), sample.temperature(), sample.treeCover());
        boolean stands = surface.terrainBiomeId() == 0 && NaturalEcology.stands(level);
        int x = origin.getX(), z = origin.getZ();
        float stage = stands ? StandEcology.age(sample, level.getSeed(), x, z, scale) : 0;
        if (stands) chance *= StandEcology.density(sample.biomeId(), stage, patch);
        if (context.random().nextFloat() >= chance) return false;

        Registry<ConfiguredFeature<?, ?>> registry = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE);
        boolean coastalCanopy = FeatureEcologyMath.coastalTropicalCanopy(
                sample.temperature(), sample.moisture(), sample.slope(), sample.marineInfluence());
        // Do not trade an exposed sand-tip acacia for another perched tree. The
        // connected-land condition applies only to the humid coastal canopy.
        if (coastalCanopy && !hasCoastalLandFootprint(level, origin)) return false;
        boolean saturatedWetland = FeatureEcologyMath.wetlandSedimentCore(
                habitat.freshwaterSwamp(), habitat.mangrove(),
                sample.wetness(), sample.slope());
        Form choice = choose(surface, habitat, context.random(), saturatedWetland, coastalCanopy);
        if (choice == null) return false;
        if (stands && choice == Form.SWAMP_OAK && habitat.freshwaterSwamp() <= .08f
                && !StandEcology.nearWater(LocalTerrainProvider.getOrogenyWaterTile(x, z), x, z,
                        origin.getY() - 1, 48, 3)) {
            choice = CanopyPolicy.dryForm(sample, habitat, surface.elevation(), coastalCanopy,
                    ForestFloor.draw(level.getSeed(), x, z, 0x445259L));
        }
        if (stands && !coastalCanopy && !saturatedWetland && !choice.wetland()
                && sample.marineInfluence() < .12f) {
            choice = StandEcology.species(choice, sample, level.getSeed(), x, z, scale);
            if (sample.temperature() > 4 && sample.slope() < .28f && sample.moisture() > .5f
                    && (sample.biomeId() <= 10 || sample.biomeId() == 13 || sample.biomeId() == 23)
                    && FeatureEcologyMath.broadPatch(level.getSeed() ^ 0x42414E4BL, x, z, 21) > .47f
                    && StandEcology.nearWater(LocalTerrainProvider.getOrogenyWaterTile(x, z), x, z,
                            origin.getY() - 1, 48, 3))
                choice = Form.SWAMP_OAK;
        }
        BlockPos wetlandRoot = choice.wetland() ? shallowWetlandRoot(level, origin) : null;
        if (choice == Form.MANGROVE && wetlandRoot == null && !mangroveSite(level, origin, sample)) {
            // A saturated mangrove site without real mud/water support is not a
            // dry woodland site.  Leave it empty rather than planting a normal
            // tree in the wet core.
            if (saturatedWetland) return false;
            choice = CanopyPolicy.dryForm(sample, habitat, surface.elevation(), coastalCanopy, context.random().nextFloat());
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
        FluidState fluid = level.getFluidState(treeOrigin);
        BlockState support = choice == Form.MANGROVE
                ? Blocks.MANGROVE_PROPAGULE.defaultBlockState()
                : Blocks.OAK_SAPLING.defaultBlockState();
        // A vanilla tree feature performs its own clearance checks. Its wet root
        // placement is allowed only on a one/two-block source-water bed we have
        // already checked for natural wetland soil; dry trees retain sapling
        // survival exactly as before.
        if (choice.wetland() && !fluid.is(Fluids.WATER) && !support.canSurvive(level, treeOrigin)) return false;
        if (!choice.wetland() && (!fluid.isEmpty() || !support.canSurvive(level, treeOrigin))) return false;
        // Keep the existing establishment draw. Only vary the form of successful inland attempts.
        boolean inland = !choice.wetland() && source.ecologyShowcase().isEmpty()
                && ForestLayers.inland(level, treeOrigin, EcoGroundcoverFeature.ecologyPath(level, treeOrigin), surface);
        float age = 0, variant = 0;
        if (inland) {
            age = stands ? stage : Habitat.maturity(level.getSeed(), x, z, scale);
            variant = ForestFloor.draw(level.getSeed(), origin.getX(), origin.getZ(), 0x43524F574EL);
            choice = Habitat.succession(choice, sample, age, variant);
        }
        // Vanilla giant trunks occupy a 2x2 square towards positive X/Z. Do not let their
        // dirt setters fill an unsupported bank or replace submerged ground.
        if (choice.giant() && !giantFootprint(level, treeOrigin))
            choice = choice == Form.GIANT_SPRUCE ? Form.SPRUCE : Form.JUNGLE;
        var key = treeKey(choice);
        if (inland) {
            if (choice == Form.SHORT_SPRUCE) {
                var crown = CanopyPolicy.spruceCrown(level.getSeed(), origin.getX(), origin.getZ(), scale);
                if (ForestLayers.windPrunedSpruce(level, treeOrigin, variant, crown)) return true;
            }
            if (choice == Form.BIRCH && age > .60f && variant < .64f) key = TALL_BIRCH;
            if (choice == Form.GIANT_SPRUCE && variant < .12f) key = GIANT_PINE;
        }
        ConfiguredFeature<?, ?> tree = choice == Form.SHORT_SPRUCE
                ? directTree(registry, SPRUCE) : directTree(registry, key, terralithVariant(key));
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
                               RandomSource random, boolean saturatedWetland, boolean coastalCanopy) {
        float mangrove = FeatureEcologyMath.clamp01(.88F * wetland.mangrove());
        float swampOak = CanopyPolicy.swampOak(wetland);
        float roll = random.nextFloat();
        if (roll < mangrove) return Form.MANGROVE;
        if (roll < Math.min(1.0F, mangrove + (1.0F - mangrove) * swampOak))
            return Form.SWAMP_OAK;
        if (saturatedWetland) return null;
        return CanopyPolicy.dryForm(surface.climate(), wetland, surface.elevation(), coastalCanopy, random.nextFloat());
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
        if (!level.getFluidState(water).is(Fluids.WATER) || !level.getFluidState(water).isSource()) return null;
        int depth = 0;
        BlockPos cursor = water;
        while (level.getFluidState(cursor).is(Fluids.WATER) && level.getFluidState(cursor).isSource()) {
            if (++depth > 2) return null;
            cursor = cursor.below();
        }
        BlockState bed = level.getBlockState(cursor);
        return isWetlandSoil(bed) ? water.below(depth - 1) : null;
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
