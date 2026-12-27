package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.function.BiConsumer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

/** Stable registry names on both loaders, independent of the world's generation profile. */
public final class CaveMinerals {
    static final Block ROCK_SALT = mineral(MapColor.TERRACOTTA_WHITE, SoundType.CALCITE, 1.0F);
    static final Block NATIVE_SULFUR = mineral(MapColor.COLOR_YELLOW, SoundType.TUFF, 1.2F);
    static final Block GYPSUM = mineral(MapColor.QUARTZ, SoundType.CALCITE, .8F);

    private CaveMinerals() {}

    private static Block mineral(MapColor color, SoundType sound, float hardness) {
        return new Block(BlockBehaviour.Properties.of().mapColor(color).sound(sound)
                .strength(hardness, 3.0F).requiresCorrectToolForDrops());
    }

    public static void registerBlocks(BiConsumer<ResourceLocation, Block> register) {
        register.accept(id("rock_salt"), ROCK_SALT);
        register.accept(id("native_sulfur"), NATIVE_SULFUR);
        register.accept(id("gypsum"), GYPSUM);
    }

    public static void registerItems(BiConsumer<ResourceLocation, Item> register) {
        registerBlocks((id, block) -> register.accept(id, new BlockItem(block, new Item.Properties())));
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", path);
    }
}
