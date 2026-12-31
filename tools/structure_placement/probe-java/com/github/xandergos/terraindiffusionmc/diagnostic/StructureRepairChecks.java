package com.github.xandergos.terraindiffusionmc.diagnostic;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicitly separate native assembly (biome bypass, no writes) from accepted TD starts. */
final class StructureRepairChecks {
    static Map<String, Object> run(MinecraftServer server, List<String> sites, List<StructureStart> accepted) {
        var level = server.overworld();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var pools = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        var required = List.of("epic:base1", "minecraft:village/plains/villagers",
                "villages_unbound:village/jungle/houses", "terrain-diffusion-mc:villages_unbound/baby");
        var poolSizes = new LinkedHashMap<String, Integer>();
        for (String id : required) {
            var pool = pools.get(ResourceLocation.parse(id));
            if (pool == null || pool.size() == 0) throw new AssertionError("Missing pool " + id);
            poolSizes.put(id, pool.size());
        }
        var room = server.getStructureManager().get(ResourceLocation.parse("epic:epic_dungeon/rooms/room15"));
        if (room.isEmpty() || room.get().getSize().getX() == 0) throw new AssertionError("Missing Epic room 15");
        var context = StructurePieceSerializationContext.fromLevel(level);
        var generator = level.getChunkSource().getGenerator();
        var natural = new ArrayList<Map<String,Object>>();
        var nativeSamples = new ArrayList<Map<String,Object>>();
        for (var start : accepted) {
            if ("villages_unbound:village_jungle".equals(String.valueOf(registry.getKey(start.getStructure()))))
                natural.add(count(start, context));
        }
        for (String line : sites) {
            var coords = line.trim().split(",");
            var pos = new ChunkPos(Integer.parseInt(coords[0]), Integer.parseInt(coords[1]));
            for (String kind : List.of("jungle", "cold_ocean")) {
                String id = "villages_unbound:village_" + kind;
                var structure = registry.get(ResourceLocation.parse(id));
                var start = structure.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                        level.getChunkSource().randomState(), server.getStructureManager(), level.getSeed(),
                        pos, 0, level, biome -> true);
                if (!start.isValid()) throw new AssertionError("No assembly for " + id + " at " + pos);
                var row = count(start, context);
                nativeSamples.add(row);
                System.out.println("[TD-REPAIRS] native " + row);
                if ((int)row.get("streets") == 0 || (kind.equals("jungle") && (int)row.get("houses") == 0))
                    throw new AssertionError("Unconnected native layout " + row);
            }
        }
        if (nativeSamples.isEmpty()) throw new AssertionError("No structure repair sites");
        return Map.of("poolSizes", poolSizes, "epicRoom15", true,
                "nativeIgnoringBiome", nativeSamples, "acceptedJungleStarts", natural);
    }

    private static Map<String,Object> count(StructureStart start, StructurePieceSerializationContext context) {
        var pos = start.getChunkPos();
        var children = start.createTag(context, pos).getList("Children", Tag.TAG_COMPOUND);
        String center = "";
        int roads = 0, houses = 0;
        for (int i = 0; i < children.size(); i++) {
            var path = children.getCompound(i).getCompound("pool_element").getString("location");
            if (i == 0) center = path;
            if (path.contains("/streets/")) roads++;
            if (path.contains("/houses/")) houses++;
        }
        return Map.of("owner", List.of(pos.x, pos.z), "center", center, "pieces", children.size(),
                "streets", roads, "houses", houses);
    }
}
