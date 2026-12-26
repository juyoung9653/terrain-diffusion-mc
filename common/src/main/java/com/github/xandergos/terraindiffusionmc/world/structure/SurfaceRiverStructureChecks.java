package com.github.xandergos.terraindiffusionmc.world.structure;

import com.github.xandergos.terraindiffusionmc.world.river.RiverGeometry;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** One candidate's river queries, evaluated after native assembly and before terrain writes. */
final class SurfaceRiverStructureChecks {
    private static final RiverGeometry.Column DRY = new RiverGeometry.Column(false, 0, Integer.MIN_VALUE, 0, 0, 0);
    private final StructureRiverView rivers;
    private final Map<Long, Boolean> touchedChunks = new HashMap<>();
    private final Map<Long, RiverGeometry.Column> touchedColumns = new HashMap<>();

    SurfaceRiverStructureChecks(StructureRiverView rivers) {
        this.rivers = rivers;
    }

    private boolean touchesChunk(int cx, int cz) {
        return touchedChunks.computeIfAbsent(StructureTerrain.key(cx, cz), ignored -> rivers.touchesChunk(cx, cz));
    }

    RiverGeometry.Column column(int x, int z) {
        if (!touchesChunk(x >> 4, z >> 4)) return DRY;
        return touchedColumns.computeIfAbsent(StructureTerrain.key(x, z), ignored -> rivers.column(x, z));
    }

    boolean intersects(StructureStart start) {
        for (var piece : start.getPieces()) {
            if (intersects(piece)) return true;
        }
        return false;
    }

    private boolean intersects(StructurePiece piece) {
        var box = piece.getBoundingBox();
        boolean feature = piece instanceof PoolElementStructurePiece pool && pool.getElement() instanceof FeaturePoolElement;
        // These vanilla pieces derive their placement Y again in FEATURES, after river carving.
        boolean followsTerrain = feature || piece instanceof ScatteredFeaturePiece
                || piece instanceof BuriedTreasurePieces.BuriedTreasurePiece
                || piece instanceof OceanRuinPieces.OceanRuinPiece || piece instanceof ShipwreckPieces.ShipwreckPiece
                || piece instanceof PoolElementStructurePiece pool
                        && pool.getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING;
        Set<Long> writes = null;
        for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            if (!touchesChunk(cx, cz)) continue;
            int minX = Math.max(box.minX(), cx * 16), maxX = Math.min(box.maxX(), cx * 16 + 15);
            int minZ = Math.max(box.minZ(), cz * 16), maxZ = Math.min(box.maxZ(), cz * 16 + 15);
            for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) {
                var column = column(x, z);
                if (!SurfaceRiverStructureRules.intersects(column, box.minY(), box.maxY(), followsTerrain)) continue;
                if (feature) return true;
                if (writes == null) {
                    if (!StructurePieceOccupancy.hasBlocks(piece)) return false;
                    if (followsTerrain) return true;
                    writes = StructurePieceOccupancy.templateWritePositions(piece);
                    if (writes == null) return true;
                }
                // In audited rigid templates, air is a write and structure void is a gap.
                // A bridge deck can pass with its piers on land even if its full box overlaps.
                int lower = Math.max(box.minY(), SurfaceRiverStructureRules.bottom(column));
                int upper = Math.min(box.maxY(), SurfaceRiverStructureRules.top(column));
                for (int y = lower; y <= upper; y++) if (writes.contains(BlockPos.asLong(x, y, z))) return true;
            }
        }
        return false;
    }
}
