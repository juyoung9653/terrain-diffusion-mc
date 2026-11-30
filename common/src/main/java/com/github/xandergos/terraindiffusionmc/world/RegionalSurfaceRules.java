package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.SurfaceRules;

import java.util.ArrayList;
import java.util.Map;

/** Uses TerraBlender's registration without replacing TD's base noise-settings surfaces. */
public final class RegionalSurfaceRules {
    private RegionalSurfaceRules() {}
    public record Binding(SurfaceRules.RuleSource base, SurfaceRules.RuleSource maple, SurfaceRules.RuleSource combined) {}

    /** RU 0.6 publishes this data-driven rule in the level registry (older versions use TerraBlender). */
    public static SurfaceRules.RuleSource mapleFloor(net.minecraft.core.RegistryAccess access) {
        ResourceKey<net.minecraft.core.Registry<SurfaceRules.RuleSource>> registry =
                ResourceKey.createRegistryKey(ResourceLocation.parse("lithostitched:surface_rule"));
        return access.registry(registry).map(r -> r.get(ResourceLocation.parse("regions_unexplored:overworld/surface/maple_forest")))
                .orElse(null);
    }

    public static SurfaceRules.RuleSource compose(SurfaceRules.RuleSource base, SurfaceRules.RuleSource maple) {
        var branches = new ArrayList<SurfaceRules.RuleSource>();
        if (maple != null) branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(key("regions_unexplored:maple_forest")),
                SurfaceRules.ifTrue(SurfaceRules.waterBlockCheck(-1, 0), maple)));
        try {
            Class<?> wrapper = Class.forName("terrablender.worldgen.surface.NamespacedSurfaceRuleSource");
            Object registered = base;
            if (!wrapper.isInstance(base)) {
                Class<?> manager = Class.forName("terrablender.api.SurfaceRuleManager");
                Class<?> category = Class.forName("terrablender.api.SurfaceRuleManager$RuleCategory");
                registered = manager.getMethod("getNamespacedRules", category, SurfaceRules.RuleSource.class)
                        .invoke(null, category.getField("OVERWORLD").get(null), base);
            }
            Map<?, ?> rules = (Map<?, ?>) wrapper.getMethod("sources").invoke(registered);
            if (rules.get("biomesoplenty") instanceof SurfaceRules.RuleSource bop)
                branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(key("biomesoplenty:seasonal_forest"),
                        key("biomesoplenty:lavender_field"), key("biomesoplenty:redwood_forest")), bop));
            if (maple == null && rules.get("regions_unexplored") instanceof SurfaceRules.RuleSource ru)
                branches.add(SurfaceRules.ifTrue(SurfaceRules.isBiome(key("regions_unexplored:maple_forest")), ru));
        } catch (ClassNotFoundException absent) {
            // Neither the standalone Lithostitched rule nor base TD generation needs TerraBlender.
        } catch (ReflectiveOperationException incompatible) {
            com.mojang.logging.LogUtils.getLogger().warn("TD could not read TerraBlender surface registrations", incompatible);
        }
        if (branches.isEmpty()) return base;
        var modFloor = SurfaceRules.sequence(branches.toArray(SurfaceRules.RuleSource[]::new));
        return SurfaceRules.sequence(SurfaceRules.ifTrue(SurfaceRules.abovePreliminarySurface(),
                SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, modFloor)), base);
    }

    private static ResourceKey<Biome> key(String id) {
        return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(id));
    }
}
