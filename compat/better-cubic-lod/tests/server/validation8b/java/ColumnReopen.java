package com.github.xandergos.terraindiffusionmc.diagnostic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.visitors.CollectToTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Exercise the installed game IO worker against a detached copy after the timed run. */
final class ColumnReopen {
    static ChunkStorage open(MinecraftServer server, Path dir) {
        return new ChunkStorage(new RegionStorageInfo("probe",Level.OVERWORLD,"chunk"),
                dir,server.getFixerUpper(),false);
    }

    static void compare(ChunkStorage io, Map<ChunkPos,CompoundTag> expected) throws Exception {
        for (var e:expected.entrySet()) {
            var p=e.getKey();
            var read=io.read(p).get(30,TimeUnit.SECONDS).orElseThrow();
            CubicBench.check(read.equals(e.getValue()),"Wrong NBT after reopen "+p);
            var visitor=new CollectToTag();
            io.chunkScanner().scanChunk(p,visitor).get(30,TimeUnit.SECONDS);
            CubicBench.check(read.equals(visitor.getResult()),"Wrong scan "+p);
        }
    }

    static void verify(MinecraftServer server, Path world, Map<String,Object> report) throws Exception {
        Path tmp=Files.createTempDirectory(world.getParent(),"column-reopen-");
        try {
            Path copy=Files.createDirectory(tmp.resolve("region"));
            Path cubes=Files.createDirectory(tmp.resolve("cubes"));
            server.submit(()->{
                if (!server.saveEverything(true,true,true)) throw new IllegalStateException("Flush failed");
                try (var files=Files.list(world.resolve("region"))) {
                    long active=files.filter(p->p.toString().endsWith(".bclc.pending")).count();
                    report.put("afterSaveJournals",active);
                    System.out.println("[BCC-BENCH] after saveEverything journals="+active);
                } catch(IOException ex) { throw new java.io.UncheckedIOException(ex); }
                var chunkMap=server.overworld().getChunkSource().chunkMap;
                chunkMap.flushWorker();
                try (var files=Files.list(world.resolve("region"))) {
                    int journals=0;
                    long journalBytes=0;
                    for (Path f:files.toList()) {
                        String n=f.getFileName().toString();
                        if (n.endsWith(".bclc.pending")) {
                            journals++;
                            journalBytes+=Files.size(f);
                            Files.copy(f,copy.resolve(n));
                        }
                        else if (n.endsWith(".bclc") || n.endsWith(".marker")) Files.copy(f,copy.resolve(n));
                        else throw new IOException("Unexpected file after flush "+n);
                    }
                    try (var again=Files.list(world.resolve("region")); var copied=Files.list(copy)) {
                        var originals=again.toList();
                        CubicBench.check(originals.size()==copied.count(),"Changed region list");
                        for (var f:originals) CubicBench.check(Files.mismatch(f,copy.resolve(f.getFileName()))==-1,"Live write "+f);
                    }
                    report.put("snapshotJournalBytes",journalBytes);
                    System.out.println("[BCC-BENCH] stable snapshot journals="+journals+" bytes="+journalBytes);
                    Files.copy(world.resolve("cubes/bcl-packed-v1.marker"),cubes.resolve("bcl-packed-v1.marker"));
                } catch(IOException ex) { throw new java.io.UncheckedIOException(ex); }
            }).get(240,TimeUnit.SECONDS);

            var expected=new LinkedHashMap<ChunkPos,CompoundTag>();
            try (var io=open(server,copy)) {
                for (var p:CubicBench.area(62,70)) {
                    var tag=io.read(p).get(30,TimeUnit.SECONDS).orElseThrow();
                    CubicBench.check(tag.getInt("xPos")==p.x && tag.getInt("zPos")==p.z
                            && "minecraft:full".equals(tag.getString("Status")),"Wrong saved column "+p);
                    expected.put(p,tag.copy());
                }
                compare(io,expected);
                for (var e:expected.entrySet()) if (e.getKey().z==-76) {
                    e.getValue().putString("bclReopenProbe","modified-"+e.getKey().x);
                    io.write(e.getKey(),e.getValue().copy()).get(30,TimeUnit.SECONDS);
                }
                io.flushWorker();
            }
            try (var io=open(server,copy)) {
                compare(io,expected);
            }
            // An unmarked path must still use Anvil with this same set of mods.
            Path ordinary=Files.createDirectories(tmp.resolve("ordinary/region"));
            var pos=new ChunkPos(62,-76);
            try (var io=open(server,ordinary)) {
                io.write(pos,expected.get(pos).copy()).get(30,TimeUnit.SECONDS);
                io.flushWorker();
            }
            try (var io=open(server,ordinary)) {
                compare(io,Map.of(pos,expected.get(pos)));
            }
            CubicBench.check(Files.exists(ordinary.resolve("r.1.-3.mca")),"No standard region");
            try (var files=Files.list(copy)) {
                CubicBench.check(files.allMatch(f->f.toString().endsWith(".bclc")
                        || f.toString().endsWith(".marker")),"Unexpected fallback or pending journal after close");
            }
            report.put("columnReopen",Map.of("columns",expected.size(),"edited",8,"standard",1));
            System.out.println("[BCC-BENCH] column reopen "+report.get("columnReopen"));
        } finally {
            try (var walk=Files.walk(tmp)) {
                for (Path p:walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
