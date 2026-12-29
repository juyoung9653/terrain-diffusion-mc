package com.github.xandergos.terraindiffusionmc.world.structure;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/** Expose the placement block tags shipped under 1.20's path by Fallen Adventurers. */
public final class LegacyPlacementBlockTags {
    private static final String NAMESPACE = "realmrpg_skeletons";
    private static final String BLOCK_TAGS = "tags/block";
    private static final FileToIdConverter CURRENT = FileToIdConverter.json(BLOCK_TAGS);
    private static final FileToIdConverter LEGACY = FileToIdConverter.json("tags/blocks");

    private LegacyPlacementBlockTags() {
    }

    public static Map<ResourceLocation, List<Resource>> addMissing(
            String directory, Map<ResourceLocation, List<Resource>> current, ResourceManager resources) {
        if (!BLOCK_TAGS.equals(directory) || !resources.getNamespaces().contains(NAMESPACE)) return current;

        Map<ResourceLocation, List<Resource>> merged = new HashMap<>(current);
        LEGACY.listMatchingResourceStacks(resources).forEach((file, stack) -> {
            if (!NAMESPACE.equals(file.getNamespace())) return;
            ResourceLocation id = LEGACY.fileToId(file);
            String name = id.getPath();
            if (name.endsWith("_can_generate_on") || name.endsWith("_can_replace")
                    || name.equals("skeletons_cannot_generate_on")) {
                merged.putIfAbsent(CURRENT.idToFile(id), stack);
            }
        });
        return merged;
    }
}
