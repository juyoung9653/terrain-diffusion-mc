package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;

/** Player-local, transient data. No future waits, tile generation, cache inflation or server seed on the wire. */
public final class WeatherColumns {
    private WeatherColumns() {}

    public record Snapshot(EcologyClassifier.Sample sample, long[] phase) {}

    /** Each 32-column row is one long. 00 is unknown, 01 rain and 10 snow. */
    public static Snapshot read(int x, int z) {
        var provider = LocalTerrainProvider.peekInstance();
        int side = TerrainDiffusionConfig.tileSize();
        long[] rows = new long[32];
        EcologyClassifier.Sample centre = null;
        if (provider == null) return new Snapshot(null, rows);
        for (int oz = Math.floorDiv(z - 16, side) * side; oz < z + 16; oz += side)
            for (int ox = Math.floorDiv(x - 16, side) * side; ox < x + 16; ox += side) {
                var tile = provider.peekHeightmap(oz, ox, oz + side, ox + side);
                if (tile == null || tile.ecology == null) continue;
                var fields = tile.ecology.currentSnapshot();
                if (fields == null) continue;
                for (int wz = Math.max(z - 16, oz); wz < Math.min(z + 16, oz + side); wz++) {
                    for (int wx = Math.max(x - 16, ox); wx < Math.min(x + 16, ox + side); wx++) {
                        int i = (wz - oz) * tile.width + wx - ox;
                        if (wx == x && wz == z)
                            centre = new EcologyClassifier.Sample(fields.biomeIds[i], fields.cover[i], fields.temperature[i],
                                    fields.moisture[i], fields.slope[i], fields.wetness[i], fields.marineInfluence[i]);
                        boolean snow = EcologyClassifier.naturalSnowCover(wx, wz, tile.heightmap[wz - oz][wx - ox],
                                fields.temperature[i], fields.snowRetention[i]);
                        rows[wz - z + 16] |= (snow ? 2L : 1L) << (2 * (wx - x + 16));
                    }
                }
            }
        return new Snapshot(centre, rows);
    }
}
