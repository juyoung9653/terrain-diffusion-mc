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
                "automaticGround", automaticGround(level,owner),"zen", zen(level,owner));
    }

    // Controlled assembly only. Natural starts and physical supports are recorded by the census.
    private static Map<String,Object> zen(ServerLevel level,ChunkPos owner) {
        var access=level.registryAccess();
        var registry=access.registryOrThrow(Registries.STRUCTURE);
        var sets=access.registryOrThrow(Registries.STRUCTURE_SET);
        var chunks=level.getChunkSource();
        var generator=chunks.getGenerator();
        var templates=level.getServer().getStructureManager();
        var rows=new LinkedHashMap<String,Object>();
        for (var entry:registry.entrySet()) {
            var key=entry.getKey().location();
            if (!key.getNamespace().startsWith("zens_better_")) continue;
            String family=key.getNamespace().substring("zens_better_".length());
            var set=sets.get(ResourceLocation.withDefaultNamespace(family));
            if (key.getPath().endsWith("_leviathan")) continue;
            if (set==null || set.structures().stream().filter(e -> e.structure().is(entry.getKey())).count()!=1)
                throw new AssertionError("Missing or duplicate Zen member "+key);
            var original=registry.get(ResourceLocation.withDefaultNamespace(key.getPath()));
            if (original!=null && (original==entry.getValue()
                    || set.structures().stream().noneMatch(e -> e.structure().value()==original)))
                throw new AssertionError("Missing original "+key);
            var row=new LinkedHashMap<String,Object>();
            rows.put(key.toString(),row);
            row.put("originalInSet",original!=null);
            row.put("weight",set.structures().stream().filter(e -> e.structure().is(entry.getKey())).findFirst().orElseThrow().weight());
            if (family.equals("nether_fossils") || family.equals("end_cities") || key.getPath().endsWith("_nether")) continue;
            var start=entry.getValue().generate(access,generator,generator.getBiomeSource(),chunks.randomState(),
                    templates,level.getSeed(),owner,0,level,b -> true);
            row.put("assembledPieces",start.getPieces().size());
            if (!start.isValid()) {
                row.put("rejection","native assembly");
                continue;
            }
            var saved=(PolicyStructureStart)(Object)start;
            saved.terrainDiffusion$policyVersion(com.github.xandergos.terraindiffusionmc.world.structure.StructurePlacementRuntime.CURRENT_TERRAIN_POLICY);
            var policy=StructurePlacementConfig.snapshotFor(registry).resolve(key.toString());
            boolean shapes=StructureTerrain.shapes(start,policy,access);
            row.put("ground",shapes);
            if (!shapes) continue;
            var collision=new com.github.xandergos.terraindiffusionmc.world.structure.StructurePieceOccupancy.CollisionContext();
            var pieces=start.getPieces();
            outer: for (int i=0;i<pieces.size();i++) for (int j=i+1;j<pieces.size();j++) {
                var a=pieces.get(i); var b=pieces.get(j);
                if (!collision.hasBlocks(a) || !collision.hasBlocks(b)) continue;
                var box=b.getBoundingBox();
                boolean stacked=com.github.xandergos.terraindiffusionmc.world.structure.StructurePieceOccupancy.CollisionContext.stacked(a,b);
                if (collision.conflicts(a,b,a.getBoundingBox().intersects(box) || stacked)) {
                    row.put("firstOverlap",java.util.List.of(((net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece)a).getElement().toString(),
                            ((net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece)b).getElement().toString()));
                    break outer;
                }
            }
            if (!row.containsKey("firstOverlap")) {
                var plan=StructureTerrain.plan(start,policy,generator,chunks.randomState(),level,new java.util.HashMap<>(),
                        (reason,where) -> row.put("rejection",reason+" "+where));
                row.put("terrainColumns",plan==null ? 0 : plan.columns().size());
            }
        }
        return rows;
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
