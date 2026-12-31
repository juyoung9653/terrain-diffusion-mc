package dev.juyoung.bettercubiclod;

import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import java.util.HashSet;

/** Read the original starts once they have reached STRUCTURE_REFERENCES.
 * Do not place or replay templates on live columns. */
final class SubsurfaceStructures {
    private SubsurfaceStructures() {}

    static int collect(CubicServerLevel cubes, int x, int z, int low, int high, LongOpenHashSet result) {
        var column=cubes.columnAt(x,z);
        if (column==null || high<low) return 0;
        var starts=new HashSet<>(column.getAllStarts().values());
        column.getAllReferences().forEach((type,refs)-> {
            for (long ref : refs) {
                var owner=cubes.columnAt(ChunkPos.getX(ref),ChunkPos.getZ(ref));
                if (owner!=null) starts.add(owner.getStartForStructure(type));
            }
        });
        int count=0;
        for (StructureStart start : starts) {
            if (start==null || !start.isValid() || !touches(start.getBoundingBox(),x,z,low,high)) continue;
            var pieces=start.getPieces();
            // Vanilla multi-piece starts retain their original layout and only
            // activate pieces intersecting the requested surface or gallery.
            // Custom writers can extend outside individual pieces. Keep their
            // enclosing start intact, constrained to that start's own bounds.
            boolean indivisible=pieces.size()<=1 ||
                    !start.getStructure().getClass().getName().startsWith("net.minecraft.") ||
                    pieces.stream().anyMatch(p->!p.getClass().getName().startsWith("net.minecraft."));
            if (indivisible) add(cubes,start.getBoundingBox(),result);
            else for (var piece : pieces) {
                var box=piece.getBoundingBox();
                if (touches(box,x,z,low,high)) add(cubes,box,result);
            }
            count++;
        }
        return count;
    }

    private static boolean touches(BoundingBox b,int x,int z,int lo,int hi) {
        return (b.minX()>>4)<=x && (b.maxX()>>4)>=x && (b.minZ()>>4)<=z && (b.maxZ()>>4)>=z
                && (b.minY()>>4)<=hi && (b.maxY()>>4)>=lo;
    }

    private static void add(CubicServerLevel cubes, BoundingBox b, LongOpenHashSet result) {
        int lo=Math.max(b.minY()>>4,cubes.level().getMinSection());
        int hi=Math.min(b.maxY()>>4,cubes.level().getMaxSection()-1);
        int minX=b.minX()>>4, maxX=b.maxX()>>4, minZ=b.minZ()>>4, maxZ=b.maxZ()>>4;
        // Malformed/infinite bounds must never schedule a world-sized ticket.
        if (lo>hi || (long)(maxX-minX+1)*(maxZ-minZ+1)>1024) return;
        for (int x=minX;x<=maxX;x++) for (int z=minZ;z<=maxZ;z++)
            for (int y=lo;y<=hi;y++) result.add(CubePos.asLong(x,y,z));
    }
}
