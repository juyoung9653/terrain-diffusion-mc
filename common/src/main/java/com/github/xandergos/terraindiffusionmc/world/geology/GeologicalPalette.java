package com.github.xandergos.terraindiffusionmc.world.geology;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Set;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Resolved on the first worldgen call, after optional mod registrations have finished. */
public final class GeologicalPalette {
    private static final BlockState[] ROCKS = new BlockState[32];
    private static final OreAffinity[] FAMILIES = OreAffinity.values();
    private static final EnumMap<OreAffinity, TagKey<Block>> ORES = new EnumMap<>(OreAffinity.class);
    private static final BlockState[][] VARIANTS = new BlockState[ORE_EMERALD + 1][ICE];
    private static final Set<Block> VEIN_ROCKS = new HashSet<>();

    static {
        ROCKS[ROCK_GRANITE] = Blocks.GRANITE.defaultBlockState();
        ROCKS[ROCK_DIORITE] = Blocks.DIORITE.defaultBlockState();
        ROCKS[ROCK_TUFF] = Blocks.TUFF.defaultBlockState();
        ROCKS[ROCK_CALCITE] = Blocks.CALCITE.defaultBlockState();
        ROCKS[ROCK_SANDSTONE] = Blocks.SANDSTONE.defaultBlockState();
        ROCKS[ANDESITE] = Blocks.ANDESITE.defaultBlockState();
        ROCKS[BASALT] = Blocks.BASALT.defaultBlockState();
        ROCKS[DRIPSTONE] = Blocks.DRIPSTONE_BLOCK.defaultBlockState();
        ROCKS[RED_SANDSTONE] = Blocks.RED_SANDSTONE.defaultBlockState();
        ROCKS[TERRACOTTA] = Blocks.TERRACOTTA.defaultBlockState();
        ROCKS[LIMESTONE] = create("limestone", Blocks.CALCITE);
        ROCKS[SCORIA] = create("scoria", Blocks.SMOOTH_BASALT);
        ROCKS[SCORCHIA] = create("scorchia", Blocks.BASALT);
        ROCKS[OCHRUM] = create("ochrum", Blocks.YELLOW_TERRACOTTA);
        ROCKS[VERIDIUM] = create("veridium", Blocks.CYAN_TERRACOTTA);
        ROCKS[CRIMSITE] = create("crimsite", Blocks.RED_TERRACOTTA);
        ROCKS[ASURINE] = create("asurine", Blocks.BLUE_TERRACOTTA);
        ROCKS[ICE] = Blocks.PACKED_ICE.defaultBlockState();
        ROCKS[SALT] = CaveMinerals.ROCK_SALT.defaultBlockState();
        ROCKS[SULFUR] = CaveMinerals.NATIVE_SULFUR.defaultBlockState();
        ROCKS[GYPSUM] = CaveMinerals.GYPSUM.defaultBlockState();
        ROCKS[GLOW] = Blocks.SHROOMLIGHT.defaultBlockState();
        for (OreAffinity family : FAMILIES) {
            ORES.put(family, TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(
                    "terrain-diffusion-mc", "ore_affinities/" + family.name)));
            for (int host = 1; host < ICE; host++) {
                BlockState rock = ROCKS[host];
                if (rock == null || !acceptsHost(family.id, host)) continue;
                var variant = family.variant(BuiltInRegistries.BLOCK.getKey(rock.getBlock()).toString(),
                        key -> BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(key)).orElse(null));
                if (variant == null) continue;
                VARIANTS[family.id][host] = variant.defaultBlockState();
                if (isOre(family.id)) VEIN_ROCKS.add(variant);
            }
        }
    }

    private GeologicalPalette() {}

    private static BlockState create(String path, Block fallback) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("create", path))
                .orElse(fallback).defaultBlockState();
    }

    static BlockState state(int rock) {
        return ROCKS[rock];
    }

    static boolean riverRock(BlockState state) {
        // Only our registered ore equivalents can be carved like the original veins.
        if (VEIN_ROCKS.contains(state.getBlock())) return true;
        for (BlockState rock : ROCKS) if (rock != null && state.is(rock.getBlock())) return true;
        return false;
    }

    static BlockState vein(int ore, int host, BlockState fallback) {
        BlockState variant = VARIANTS[ore][host];
        return variant == null ? fallback : variant;
    }

    private static OreAffinity affinity(BlockState output) {
        for (OreAffinity family : FAMILIES) if (output.is(ORES.get(family))) return family;
        return null;
    }

    /** Retain the feature's biome, size, discard and original tags. Add only compatible new hosts. */
    public static FeaturePlaceContext<OreConfiguration> adaptOre(FeaturePlaceContext<OreConfiguration> context) {
        OreConfiguration config = context.config();
        ArrayList<OreConfiguration.TargetBlockState> targets = null;
        for (var target : config.targetStates) {
            // Never preflight random or mod-specific tests, including mixed configurations.
            if (target.target.getClass() != TagMatchTest.class && target.target.getClass() != BlockMatchTest.class)
                return context;
        }
        for (var target : config.targetStates) {
            // Exclude Aether holystone, sculk stone, Nether and other dimension-specific targets.
            if (!target.target.test(Blocks.STONE.defaultBlockState(), context.random())) continue;
            OreAffinity family = affinity(target.state);
            if (family == null) continue;
            boolean standard = target.state == target.state.getBlock().defaultBlockState()
                    && BuiltInRegistries.BLOCK.getKey(target.state.getBlock()).toString().equals(family.baseOre);
            hosts: for (int host = 1; host < ICE; host++) {
                BlockState rock = ROCKS[host];
                if (rock == null || !acceptsHost(family.id, host)) continue;
                // Preserve existing preferences and avoid duplicate discard rolls when an
                // absent Create stone resolves to a vanilla host already added here.
                for (var existing : targets == null ? config.targetStates : targets)
                    if (existing.target.test(rock, context.random())) continue hosts;
                if (targets == null) targets = new ArrayList<>(config.targetStates);
                BlockState output = standard ? vein(family.id, host, target.state) : target.state;
                targets.add(OreConfiguration.target(new BlockMatchTest(rock.getBlock()), output));
            }
        }
        if (targets == null) return context;
        return new FeaturePlaceContext<>(context.topFeature(), context.level(), context.chunkGenerator(),
                context.random(), context.origin(), new OreConfiguration(targets, config.size, config.discardChanceOnAirExposure));
    }
}
