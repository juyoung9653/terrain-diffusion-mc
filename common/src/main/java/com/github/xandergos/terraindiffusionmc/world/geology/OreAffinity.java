package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.function.Function;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Existing ore outputs can opt into a host family. This is not a feature placement list. */
enum OreAffinity {
    COAL(ORE_COAL, "coal"), COPPER(ORE_COPPER, "copper"), IRON(ORE_IRON, "iron"),
    GOLD(ORE_GOLD, "gold"), REDSTONE(ORE_REDSTONE, "redstone"), LAPIS(ORE_LAPIS, "lapis"),
    DIAMOND(ORE_DIAMOND, "diamond"), ZINC(ORE_ZINC, "zinc"), EMERALD(ORE_EMERALD, "emerald");

    final int id;
    final String name;
    final String baseOre;

    OreAffinity(int id, String name) {
        this.id = id;
        this.name = name;
        this.baseOre = (id == ORE_ZINC ? "create:" : "minecraft:") + name + "_ore";
    }

    /** Only request actual Excavated Variants registrations; never substitute a different metal. */
    <T> T variant(String host, Function<String, T> registry) {
        if (host.equals("minecraft:stone") || host.equals("minecraft:deepslate")) return null;
        if (host.equals("minecraft:dripstone_block")) host = "minecraft:dripstone";
        return registry.apply("excavated_variants:excavated_variants__" + baseOre.replace(':', '_')
                + "__excavated_variants__" + host.replace(':', '_'));
    }
}
