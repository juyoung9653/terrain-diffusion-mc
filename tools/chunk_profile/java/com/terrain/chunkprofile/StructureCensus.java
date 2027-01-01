package com.terrain.chunkprofile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Measure every owner in the square, including custom placements and negative coordinates. */
final class StructureCensus {
    private static final String TRACE = "com.github.xandergos.terraindiffusionmc.world.structure.StructurePlacementAudit";
    private final int x, z, size;

    StructureCensus(int x, int z, int size, boolean overworld) {
        if (size < 1 || size > 128) throw new IllegalArgumentException("Invalid structure census size");
        this.x=x;
        this.z=z;
        this.size=size;
        if (!overworld) return;
        try {
            Class.forName(TRACE).getMethod("begin",int.class,int.class,int.class,int.class)
                    .invoke(null,x,z,x+size-1,z+size-1);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot initialize structure census before world load", failure);
        }
    }

    private static List<String> starts(ServerLevel level,int x,int z,ChunkStatus status) {
        var chunk = level.getChunkSource().getChunk(x,z,status,true);
        if (chunk == null || !chunk.getPersistedStatus().isOrAfter(status))
            throw new IllegalStateException("Unfinished owner "+x+","+z+" at "+status);
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var ids = new TreeSet<String>();
        chunk.getAllStarts().forEach((type,start) -> {
            if (start != null && start.isValid() && start.getChunkPos().equals(chunk.getPos()))
                ids.add(registry.getKey(type).toString());
        });
        return List.copyOf(ids);
    }

    Map<String,Object> run(MinecraftServer server, ServerLevel level, IntConsumer progress) throws Exception {
        var coverage = server.submit(() -> StructureBiomeCoverage.snapshot(server.overworld())).get(120,TimeUnit.SECONDS);
        if (!"ok".equals(coverage.get("status"))) throw new IllegalStateException("Expected TD overworld");
        if (level != server.overworld())
            Class.forName(TRACE).getMethod("beginNative",Object.class,int.class,int.class,int.class,int.class)
                    .invoke(null,level.getChunkSource().getGeneratorState(),x,z,x+size-1,z+size-1);
        var owners = new ArrayList<ChunkPos>();
        var expected = new ArrayList<List<String>>();
        for (int i=0; i<size; i++) {
            int row = z+i;
            server.submit(() -> {
                for (int col=x; col<x+size; col++) {
                    var ids = starts(level,col,row,ChunkStatus.STRUCTURE_STARTS);
                    if (ids.isEmpty()) continue;
                    owners.add(new ChunkPos(col,row));
                    expected.add(ids);
                }
            }).get(1800,TimeUnit.SECONDS);
            progress.accept(i+1);
        }
        var confirmed = new ArrayList<Map<String,Object>>();
        for (int i=0; i<owners.size(); i++) {
            var p = owners.get(i);
            var ids = server.submit(() -> starts(level,p.x,p.z,ChunkStatus.FULL)).get(1800,TimeUnit.SECONDS);
            if (!ids.equals(expected.get(i))) throw new IllegalStateException("Starts changed by FULL at "+p);
            for (String id : ids) confirmed.add(Map.of("id",id,"x",p.x,"z",p.z));
        }
        server.submit(() -> server.saveEverything(false,true,true)).get(300,TimeUnit.SECONDS);
        Object events = Class.forName(TRACE).getMethod("finish").invoke(null);
        if (!(events instanceof List<?> rows) || (level == server.overworld() && rows.isEmpty()))
            throw new IllegalStateException("No structure observations");
        var result = new TreeMap<String,Object>();
        result.put("dimension",level.dimension().location().toString());
        result.put("coverage",coverage);
        result.put("bounds",List.of(x,z,x+size-1,z+size-1));
        result.put("ownersChecked",size*size);
        result.put("startsFull",confirmed);
        result.put("events",events);
        // Whole-session activity includes warmup and nearby starts outside this square.
        // Never count these implementation counters as site outcomes or saved structures.
        if (level==server.overworld()) {
            var runtime=Class.forName(TRACE.replace("StructurePlacementAudit","StructurePlacementRuntime"));
            result.put("sessionDiagnostics",runtime.getMethod("diagnostics").invoke(null));
        }
        result.put("saveFlushed",true);
        return result;
    }
}
