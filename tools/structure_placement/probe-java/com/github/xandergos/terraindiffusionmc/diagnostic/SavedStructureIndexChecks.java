package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.world.structure.SavedStructureIndex;
import com.github.xandergos.terraindiffusionmc.world.structure.PlacementGeometry.Rect;
import net.minecraft.nbt.*;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.Arrays;

final class SavedStructureIndexChecks {
    static int run(Path parent) throws Exception {
        Path root=Files.createTempDirectory(parent,"saved-index-check-");
        var config=StructurePlacementConfig.validate(new StructurePlacementConfig.Document(),
                new StructurePlacementConfig.Distances(1,1000,java.util.Map.of(
                        "removed_mod:building",1700,"terralith:fortified_desert_village",1700)));
        int checks=0;
        Path empty=root.resolve("empty");Files.createDirectories(empty.resolve("region"));
        Files.createFile(empty.resolve("region/r.0.0.mca"));
        Object emptyIdentity=new Object();SavedStructureIndex.load(emptyIdentity,empty,config);
        require(SavedStructureIndex.size(emptyIdentity)==0,"empty vanilla region rejected");checks++;
        for(int compression=1;compression<=4;compression++) for(boolean external:new boolean[]{false,true}) {
            Path world=root.resolve(compression+"-"+external);Files.createDirectories(world.resolve("region"));
            CompoundTag piece=new CompoundTag();piece.putIntArray("BB",new int[]{-10,60,-10,10,80,10});
            ListTag children=new ListTag();children.add(piece);
            String savedId=external?"terralith:fortified_desert_village":"removed_mod:building";
            CompoundTag start=new CompoundTag();start.putString("id",savedId);start.put("Children",children);
            start.putInt("TDPlacementPolicy",external?1:0);
            CompoundTag starts=new CompoundTag();starts.put(savedId,start);
            String structuresKey = compression <= 2 ? "structures" : "Structures";
            String startsKey = (compression % 2 == 1) ? "starts" : "Starts";
            CompoundTag structures=new CompoundTag();structures.put(startsKey,starts);
            CompoundTag data=new CompoundTag();data.put(structuresKey,structures);
            CompoundTag chunk=data;
            if (external) {
                chunk=new CompoundTag();
                chunk.put("Level",data);
                CompoundTag ignored = new CompoundTag();
                ignored.putString("id","removed_mod:missing_bounds");
                CompoundTag shadowStarts = new CompoundTag();
                shadowStarts.put("removed_mod:missing_bounds",ignored);
                CompoundTag shadowStructures = new CompoundTag();
                shadowStructures.put("starts",shadowStarts);
                chunk.put("structures",shadowStructures);
            }
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(var output=new DataOutputStream(RegionFileVersion.fromId(compression).wrap(bytes))) {NbtIo.write(chunk,output);}
            byte[] payload=bytes.toByteArray();
            ByteBuffer region=ByteBuffer.allocate(12288);region.putInt(0,2<<8|1);region.position(8192);
            region.putInt(external?1:payload.length+1);region.put((byte)(compression|(external?128:0)));
            if(external)Files.write(world.resolve("region/c.-32.0.mcc"),payload);else region.put(payload);
            Path file=world.resolve("region/r.-1.0.mca");Files.write(file,region.array());
            Object identity=new Object();SavedStructureIndex.load(identity,world,config);
            require(SavedStructureIndex.size(identity)==1,"missing saved start");checks++;
            require(SavedStructureIndex.conflicts(identity,new Rect(122,0,130,8),100),"99-block gap allowed");checks++;
            require(!SavedStructureIndex.overlaps(identity,new Rect(23,0,30,8)),"terrain-only overlap query applied saved gap");checks++;
            require(SavedStructureIndex.overlaps(identity,new Rect(22,0,30,8)),"touching terrain envelope missed");checks++;
            require(!SavedStructureIndex.conflicts(identity,new Rect(123,0,130,8),100),"100-block gap rejected");checks++;
            require(SavedStructureIndex.conflicts(identity,new Rect(222,0,230,8),200),"larger new gap ignored");checks++;
            require(SavedStructureIndex.conflicts(identity,new Rect(1022,0,1030,8),100,"mmv:desert_village")==external,
                    "999-block saved desert pair misclassified");checks++;
            require(!SavedStructureIndex.conflicts(identity,new Rect(1023,0,1030,8),100,"minecraft:village_desert"),
                    "exact saved desert gap rejected");checks++;
            require(!SavedStructureIndex.conflicts(identity,new Rect(123,0,130,8),100,"minecraft:village_plains"),
                    "saved desert gap applied to plains member");checks++;
            require(SavedStructureIndex.conflicts(identity,new Rect(1722,0,1730,8),100,savedId),
                    "1699-block same-ID gap missed across index cells");checks++;
            require(!SavedStructureIndex.conflicts(identity,new Rect(1723,0,1730,8),100,savedId),
                    "exact saved same-ID gap rejected");checks++;
            require(Arrays.equals(region.array(),Files.readAllBytes(file)),"region mutated during indexing");checks++;
            if (compression == 3 && external) {
                Path externalChunk = world.resolve("region/c.-32.0.mcc");
                Files.write(externalChunk,Arrays.copyOf(payload,payload.length/2));
                requireRejected(world,config,"truncated external NBT accepted");checks++;
                piece.remove("BB");
                try (var out=new DataOutputStream(RegionFileVersion.fromId(compression).wrap(Files.newOutputStream(externalChunk)))) {
                    NbtIo.write(chunk,out);
                }
                requireRejected(world,config,"missing component bounds accepted");checks++;
                chunk.put("Level",new CompoundTag());
                try (var out=new DataOutputStream(RegionFileVersion.fromId(compression).wrap(Files.newOutputStream(externalChunk)))) {
                    NbtIo.write(chunk,out);
                }
                Object shadowed=new Object();
                SavedStructureIndex.load(shadowed,world,config);
                require(SavedStructureIndex.size(shadowed)==0,"empty legacy Level must shadow root structures");checks++;
            }
            Files.write(file,new byte[]{0,1,2});
            requireRejected(world,config,"corrupt region silently skipped");checks++;
        }
        return checks;
    }
    private static void requireRejected(Path world, StructurePlacementConfig.Snapshot config, String message) {
        try { SavedStructureIndex.load(new Object(),world,config); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError(message);
    }
    private static void require(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
