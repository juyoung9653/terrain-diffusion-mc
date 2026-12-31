package com.github.xandergos.terraindiffusionmc.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Index the one-column viewers of a surface region. Each candidate still goes
 * through BCC's contains and distance methods. Preserve all viewers sharing
 * a column, including overlapping and disjoint vertical ranges.
 */
public final class CubicViewIndex {
    public interface Bounds {
        int minX();
        int maxX();
        int minZ();
        int maxZ();
    }

    private Long2ObjectOpenHashMap<List<Object>> buckets;
    private boolean checked;
    private long queries;
    private long skipped;

    public void invalidate() {
        checked = false;
        buckets = null;
    }

    public Collection<?> candidates(Collection<?> views, int x, int z) {
        if (views.size() < 32) return views;
        if (!checked) {
            checked = true;
            var index = new Long2ObjectOpenHashMap<List<Object>>(views.size());
            for (Object view : views) {
                // An ordinary player view requires the original general scan.
                if (!(view instanceof Bounds b) || b.minX() != b.maxX() || b.minZ() != b.maxZ()) return views;
                long key = column(b.minX(), b.minZ());
                List<Object> bucket = index.get(key);
                if (bucket == null) {
                    bucket = new ArrayList<>(1);
                    index.put(key, bucket);
                }
                bucket.add(view);
            }
            buckets = index;
        }
        if (buckets == null) return views;
        var result = buckets.get(column(x, z));
        queries++;
        skipped += views.size() - (result == null ? 0 : result.size());
        return result == null ? List.of() : result;
    }

    public long queries() { return queries; }
    public long skipped() { return skipped; }

    private static long column(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }
}
