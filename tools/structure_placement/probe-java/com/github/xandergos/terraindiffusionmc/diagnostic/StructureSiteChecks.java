package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.world.structure.PolicyStructureStart;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureSiteCompatibility;
import com.github.xandergos.terraindiffusionmc.world.structure.StructureTerrain;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Checks the shipped monument template and native jigsaw assemblies without placing them. */
final class StructureSiteChecks {
    private static final String ID = "betteroceanmonuments:ocean_monument";
    private static final ResourceLocation START_TEMPLATE = ResourceLocation.parse("betteroceanmonuments:start");
    private static final String MARKER = "verify-structure-sites.txt";

    private StructureSiteChecks() { }

    static Map<String, Object> verify(ServerLevel level, ChunkPos owner) {
        if (!Files.exists(level.getServer().getServerDirectory().resolve(MARKER)))
            return Map.of("status", "skipped", "reason", "missing " + MARKER);
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        if (registry.get(ResourceLocation.parse(ID)) == null)
            throw new AssertionError("Structure-site verification requested but Better Ocean Monuments is not installed");
        StructureTemplate template = level.getServer().getStructureManager().getOrCreate(START_TEMPLATE);
        var policy = StructurePlacementConfig.snapshotFor(registry).resolve(ID);
        int sea = level.getSeaLevel();
        BlockPos origin = new BlockPos(0, sea - 48, 0);
        Map<String, Object> rotations = new LinkedHashMap<>();
        for (Rotation rotation : Rotation.values()) {
            BoundingBox box = template.getBoundingBox(new StructurePlaceSettings().setRotation(rotation), origin);
            var bounds = new StructureSiteCompatibility.Bounds(box.minX(), box.minY(), box.minZ(),
                    box.maxX(), box.maxY(), box.maxZ());
            var deep = StructureSiteCompatibility.check(ID, bounds, policy.maxCutBlocks(),
                    policy.maxTerrainSamples(), sea, (x, z) -> new StructureSiteCompatibility.Heights(bounds.minY(), sea - 1));
            if (!deep.applicable() || !deep.accepted())
                throw new AssertionError("Controlled deep monument template site was rejected for " + rotation + ": " + deep);
            int edgeX = bounds.maxX(), edgeZ = bounds.maxZ();
            int shallowFloor = Math.addExact(bounds.minY(), policy.maxCutBlocks() + 1);
            var shallow = StructureSiteCompatibility.check(ID, bounds, policy.maxCutBlocks(),
                    policy.maxTerrainSamples(), sea, (x, z) -> x == edgeX && z == edgeZ
                            ? new StructureSiteCompatibility.Heights(shallowFloor, sea - 1)
                            : new StructureSiteCompatibility.Heights(bounds.minY(), sea - 1));
            if (shallow.accepted() || !shallow.applicable()
                    || !shallow.reason().startsWith("shallow floor at " + edgeX + "," + edgeZ))
                throw new AssertionError("Single shallow monument edge was not rejected for " + rotation + ": " + shallow);
            rotations.put(rotation.name(), Map.of("bounds", java.util.List.of(box.minX(), box.minY(), box.minZ(),
                    box.maxX(), box.maxY(), box.maxZ()), "columns", bounds.columnCount(),
                    "deep", deep.reason(), "shallowEdge", shallow.reason()));
        }
        return Map.of("status", "passed", "id", ID, "template", START_TEMPLATE.toString(),
                "sampleSource", "controlled deep water with one shallow final footprint cell", "rotations", rotations,
                "automaticGround", automaticGround(level,owner));
    }

    // Compare both policies on identical, unplaced pieces. This tests eligibility, not site viability.
    private static Map<String,Object> automaticGround(ServerLevel level, ChunkPos owner) {
        var registry=level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var chunks=level.getChunkSource();
        var generator=chunks.getGenerator();
        var rows=new LinkedHashMap<String,Object>();
        for (String id:java.util.List.of("towns_and_towers:village_birch_forest",
                "towns_and_towers:pillager_outpost_forest","structory:firetower","structory:abandoned_chapel",
                "structory:taiga_ruin_underground","structory:boat","towns_and_towers:village_ocean",
                "minecraft:village_plains")) {
            var structure=registry.get(ResourceLocation.parse(id));
            if (structure==null) continue;
            var start=structure.generate(level.registryAccess(),generator,generator.getBiomeSource(),
                    chunks.randomState(),level.getServer().getStructureManager(),level.getSeed(),owner,0,level,b -> true);
            if (!start.isValid()) throw new AssertionError("Missing native assembly for "+id);
            var saved=(PolicyStructureStart)(Object)start;
            var policy=StructurePlacementConfig.defaults();
            saved.terrainDiffusion$policyVersion(7);
            boolean old=StructureTerrain.shapes(start,policy,level.registryAccess());
            saved.terrainDiffusion$policyVersion(8);
            boolean current=StructureTerrain.shapes(start,policy,level.registryAccess());
            boolean control=id.equals("minecraft:village_plains");
            boolean added=switch (id) {
                case "towns_and_towers:village_birch_forest","towns_and_towers:pillager_outpost_forest",
                        "structory:firetower","structory:abandoned_chapel" -> true;
                default -> false;
            };
            if (old!=control || current!=(control || added))
                throw new AssertionError("Unexpected AUTO ground policy for "+id+": "+old+" -> "+current);
            rows.put(id,Map.of("pieces",start.getPieces().size(),"step",structure.step().name(),"v7",old,"v8",current));
        }
        return rows;
    }
}
