package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.mixin.SinglePoolTemplateAccess;
import com.github.xandergos.terraindiffusionmc.world.structure.StructurePieceOccupancy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicitly separate native assembly (biome bypass, no writes) from accepted TD starts. */
final class StructureRepairChecks {
    /** Same live site and native predicate for every entry. Never write a forced start. */
    static Map<String,Object> biomeSites(MinecraftServer server, ChunkPos owner, List<String> sites) {
        var level = server.overworld();
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var chunks = level.getChunkSource();
        var generator = chunks.getGenerator();
        var source = generator.getBiomeSource();
        var state = chunks.getGeneratorState();
        var pos = owner.getMiddleBlockPosition(level.getSeaLevel());
        var biome = level.getBiome(pos.atY(level.getHeight(
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()) - 1));
        var report = new LinkedHashMap<String,Object>();
        report.put("surface", biome.unwrapKey().orElseThrow().location().toString());
        report.put("occupancy", occupancy(server));
        for (String site : sites) {
            String[] fields = site.split(" ");
            if (fields.length != 2 || !(fields[1].equals("allow") || fields[1].equals("deny")))
                throw new IllegalArgumentException("Expected structure ID and allow/deny");
            String id = fields[0];
            var holder = registry.getHolder(ResourceLocation.parse(id)).orElseThrow();
            var structure = holder.value();
            var targets = com.github.xandergos.terraindiffusionmc.world.structure.ScaledStructureState
                    .destinations(state, structure);
            var valid = com.github.xandergos.terraindiffusionmc.world.structure.LushCaveRuinsCompatibility
                    .validBiomes(source, id, structure.biomes()::contains);
            valid = com.github.xandergos.terraindiffusionmc.world.structure.InstanceStructureCompatibility
                    .validBiomes(source, id, valid, targets);
            boolean eligible = valid.test(biome);
            int placements = state.getPlacementsForStructure(holder).size();
            var start = structure.generate(level.registryAccess(), generator, source,
                    chunks.randomState(), server.getStructureManager(), level.getSeed(), owner, 0, level, valid);
            if (eligible != fields[1].equals("allow") || (eligible && placements == 0)
                    || (!eligible && start.isValid()))
                throw new AssertionError("Unexpected habitat or placement for " + site + " at " + biome);
            report.put(id, Map.of("original", structure.biomes().contains(biome), "eligible", eligible,
                    "placements", placements, "nativeAssembly", start.isValid()));
        }
        return report;
    }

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
        return Map.of("poolSizes", poolSizes, "epicRoom15", true, "occupancy", occupancy(server),
                "nativeIgnoringBiome", nativeSamples, "acceptedJungleStarts", natural);
    }

    // Read real templates and their processors. The pieces never enter the world.
    private static String occupancy(MinecraftServer server) {
        var pairs=new StructurePieceOccupancy.CollisionContext();
        String basic="terrain-diffusion-mc:basic_village/";
        var center=piece(server,basic+"plains/town_centers",basic+"plains/zombie/town_centers/plains_meeting_point_1",-137,65,-429);
        var shaft=piece(server,basic+"common/well_bottoms",basic+"common/well_bottom",-134,62,-426);
        var raised=piece(server,basic+"common/well_bottoms",basic+"common/well_bottom",-134,63,-426);
        if (pairs.conflicts(center,shaft,true) || pairs.conflicts(shaft,center,true) || !pairs.conflicts(center,raised,true))
            throw new AssertionError("Zombie well shaft separation");
        var pools=server.overworld().registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        if (pools.get(ResourceLocation.parse("mmv:mobs/jungle/villager"))==null) return "well only, MMV unavailable";
        var meeting=piece(server,"mmv:village/jungle/town_centers","mmv:1_21_0/jungle/town_centers/meeting_point_3",-566,68,-521);
        String pool="mmv:mobs/jungle/villager", id="mmv:1_21_0/mobs/jungle/villager_unemployed";
        var marker=piece(server,pool,id,-561,69,-516);
        var wall=piece(server,pool,id,-564,69,-519); // chiseled stone bricks at local (2,1,2)
        var stand=piece(server,"mmv:mobs/common/armor_stand","mmv:1_21_0/mobs/common/armor_stand",-561,69,-516);
        if (!pairs.hasBlocks(marker) || pairs.conflicts(meeting,marker,true) || !pairs.conflicts(meeting,wall,true)
                || !pairs.conflicts(wall,meeting,true) || !pairs.conflicts(meeting,stand,true)
                || StructurePieceOccupancy.requiresTerrainSupport(marker,true)
                || !StructurePieceOccupancy.requiresTerrainSupport(stand,true)
                || StructurePieceOccupancy.requiresTerrainSupport(marker,false)!=StructurePieceOccupancy.requiresTerrainSupport(marker))
            throw new AssertionError("MMV marker writes, brick collision or processed stand");
        return "well and MMV passed";
    }

    private static PoolElementStructurePiece piece(MinecraftServer server,String poolId,String id,int x,int y,int z) {
        var pools=server.overworld().registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        var pool=pools.get(ResourceLocation.parse(poolId));
        var manager=server.getStructureManager();
        var pos=new BlockPos(x,y,z);
        for (var element:pool.getShuffledTemplates(net.minecraft.util.RandomSource.create(1))) {
            if (element instanceof SinglePoolTemplateAccess access
                    && ResourceLocation.parse(id).equals(access.terrainDiffusion$templateIdentity().left().orElse(null)))
                return new PoolElementStructurePiece(manager,element,pos,element.getGroundLevelDelta(),Rotation.NONE,
                        element.getBoundingBox(manager,pos,Rotation.NONE),LiquidSettings.APPLY_WATERLOGGING);
        }
        throw new AssertionError("Missing template "+id+" in "+poolId);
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
