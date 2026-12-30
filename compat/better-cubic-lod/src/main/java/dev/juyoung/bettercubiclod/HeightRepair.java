package dev.juyoung.bettercubiclod;

import dev.fallingcloud.bettercubicchunks.chunk.CubicColumnState;
import dev.fallingcloud.bettercubicchunks.chunk.ICubicColumn;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/** Repair a stale live height after a cube replaced a section containing the old top. */
public final class HeightRepair {
    private HeightRepair() {}

    public static void repair(long key, LevelChunk chunk, CubicColumnState state, int index) {
        if (!state.isValidIndex(index) || state.sectionYOfIndex(index) != CubePos.y(key)
                || state.status(index) != CubeStatus.FULL) return;
        if (index > state.highestMaterialized() + 1) return;
        boolean upperReady = index + 1 == state.sectionCount() || state.status(index + 1) == CubeStatus.FULL;
        boolean lowerReady = index > 0 && state.status(index - 1) == CubeStatus.FULL;
        if (!upperReady && !lowerReady) return;
        ICubicColumn column = (ICubicColumn) chunk;
        LevelChunkSection[] sections = column.bcc$rawSections();
        if (sections.length != state.sectionCount() || state.minSectionY() != chunk.getMinSection()) return;

        // Only inspect this column's two live maps. No adjacent chunk reads or full-height scans.
        boolean changed = repairMap(chunk, column, state, sections, index, Heightmap.Types.WORLD_SURFACE);
        changed |= repairMap(chunk, column, state, sections, index, Heightmap.Types.OCEAN_FLOOR);
        if (changed) state.markColumnDirty();
    }

    private static boolean repairMap(LevelChunk chunk, ICubicColumn column, CubicColumnState state,
                                     LevelChunkSection[] sections, int index, Heightmap.Types type) {
        if (!chunk.hasPrimedHeightmap(type)) return false;
        Heightmap map = chunk.getOrCreateHeightmapUnprimed(type);
        var opaque = type.isOpaque();
        boolean changed = false;
        int base = chunk.getMinSection();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int oldY = map.getHighestTaken(x, z);
            int oldIndex = (oldY >> 4) - base;
            // A cube above the immediate sky neighbour cannot complete this repair.
            if (oldIndex < index - 1 || !state.isValidIndex(oldIndex)
                    || state.status(oldIndex) != CubeStatus.FULL) continue;
            if (oldIndex + 1 < sections.length && state.status(oldIndex + 1) != CubeStatus.FULL) continue;
            if (column.bcc$isSentinel(oldIndex) || sections[oldIndex] == null) continue;
            var old = sections[oldIndex].getBlockState(x, oldY & 15, z);
            if (!old.isAir()) continue;
            // Only replay a removal once a real replacement exists. BCC's sparse
            // Heightmap.update would otherwise stop at a missing lower section.
            for (int y = oldY - 1; y >= state.minBuildHeight(); y--) {
                int i = (y >> 4) - base;
                if (i != oldIndex && (y & 15) == 15 && (state.status(i) != CubeStatus.FULL
                        || sections[i] == null || column.bcc$isSentinel(i))) break;
                if (!opaque.test(sections[i].getBlockState(x, y & 15, z))) continue;
                changed |= map.update(x, oldY, z, old);
                break;
            }
        }
        return changed;
    }
}
