package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureResourceRepairs;
import com.github.xandergos.terraindiffusionmc.world.structure.ZenStructureResources;
import com.github.xandergos.terraindiffusionmc.world.structure.VillagesUnboundCompatibility;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/** Inspect the winning resources of this reload, including fixes supplied by other packs. */
@Mixin(RegistryDataLoader.class)
public abstract class StructurePoolRepairMixin {
    @ModifyExpressionValue(method = "loadContentsFromManager", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/resources/FileToIdConverter;listMatchingResources(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"),
            require = 1, allow = 1)
    private static Map<ResourceLocation, Resource> terrainDiffusion$repairPools(
            Map<ResourceLocation, Resource> resources, @Local(argsOnly = true) ResourceManager manager,
            @Local(argsOnly = true) WritableRegistry<?> registry) {
        if (registry.key().equals(Registries.STRUCTURE) || registry.key().equals(Registries.STRUCTURE_SET))
            return ZenStructureResources.separate(manager, resources, registry.key().equals(Registries.STRUCTURE_SET));
        if (!registry.key().equals(Registries.TEMPLATE_POOL)) return resources;
        String registryId = registry.key().location().toString();
        var pools = FileToIdConverter.json("worldgen/template_pool");
        var templates = new FileToIdConverter("structure", ".nbt");
        Predicate<String> exists = name -> manager.getResource(templates.idToFile(ResourceLocation.parse(name))).isPresent()
                || (name.equals("epic:epic_dungeon/rooms/room15") && manager.getResource(
                        ResourceLocation.parse("epic:structures/epic_dungeon/rooms/room15.nbt")).isPresent());
        Map<ResourceLocation, Resource> result = new LinkedHashMap<>(resources);
        resources.forEach((file, resource) -> {
            String id = pools.fileToId(file).toString();
            boolean village = VillagesUnboundCompatibility.matchesPool(id);
            if (!village && !StructureResourceRepairs.matchesPool(id)) return;
            result.put(file, new Resource(resource.source(), () -> {
                try (var reader = resource.openAsReader()) {
                    JsonElement original = JsonParser.parseReader(reader);
                    JsonElement fixed = village
                            ? VillagesUnboundCompatibility.adapt(registryId, id, original, exists)
                            : StructureResourceRepairs.adapt(registryId, id, original, exists);
                    return new ByteArrayInputStream(fixed.toString().getBytes(StandardCharsets.UTF_8));
                }
            }, resource::metadata));
        });
        ZenStructureResources.separatePools(manager, result);
        // Each synthetic pool is a single existing mod template whose original pool file is missing.
        StructureResourceRepairs.additionalPools(exists).forEach((id, pool) -> {
            var path = pools.idToFile(ResourceLocation.parse(id));
            if (resources.containsKey(path)) return;
            String template = pool.getAsJsonObject().getAsJsonArray("elements").get(0).getAsJsonObject()
                    .getAsJsonObject("element").get("location").getAsString();
            manager.getResource(templates.idToFile(ResourceLocation.parse(template))).ifPresent(source ->
                    result.put(path, new Resource(source.source(),
                            () -> new ByteArrayInputStream(pool.toString().getBytes(StandardCharsets.UTF_8)))));
        });
        return result;
    }
}
