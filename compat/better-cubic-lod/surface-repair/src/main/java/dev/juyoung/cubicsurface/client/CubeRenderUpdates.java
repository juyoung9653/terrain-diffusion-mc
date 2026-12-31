package dev.juyoung.cubicsurface.client;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;

import java.util.Map;
import java.util.WeakHashMap;

/** Both calls run on the render thread, in the same pass as the light queue. */
public final class CubeRenderUpdates {
    private static final Map<ClientLevel, LongOpenHashSet> waiting = new WeakHashMap<>();

    private CubeRenderUpdates() {}

    public static void queue(ClientLevel level, int x, int y, int z) {
        waiting.computeIfAbsent(level, ignored -> new LongOpenHashSet()).add(SectionPos.asLong(x, y, z));
    }

    public static void redraw(ClientLevel level) {
        var sections = waiting.remove(level);
        if (sections == null) return;
        var keys = sections.iterator();
        while (keys.hasNext()) {
            long key = keys.nextLong();
            level.setSectionDirtyWithNeighbors(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key));
        }
    }
}
