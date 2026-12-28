package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

import java.util.EnumMap;
import java.util.Map;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;
import static com.github.xandergos.terraindiffusionmc.world.geology.CaveEcology.Habitat.*;

/** Vertical guards, input changes and agreement with actual generated contact candidates. */
public final class CaveEcologyTest {
    private static final long SEED = 8984794872968810960L;

    public static void main(String[] args) {
        checkBasement(-2184, -54, -3120, DEEP_DARK, AQUIFER);
        checkBasement(-1232, -24, 660, STONE, DEEP_DARK);
        var ecology = new CaveEcology(30);
        for (int scale : new int[]{1, 2, 6}) {
            int floor = scale == 1 ? -64 : scale == 2 ? -736 : -1968;
            check(ecology, floor, scale);
        }
        // Reuse the same quart in different worlds, climates and floor profiles.
        for (long seed : new long[]{SEED, -71L, SEED}) {
            var reference = new CaveEcology(30);
            for (int y = -52; y < 150; y += 4) {
                for (float t : new float[]{-10, 12, 37}) {
                    var a = ecology.select(seed, -8, y, 32, 1, -64, 158, t, 1.5f, .12f, (short)2880);
                    var b = reference.select(seed, -8, y, 32, 1, -64, 158, t, 1.5f, .12f, (short)2880);
                    assert a == b;
                    if (y >= 134) assert a == null;
                    if (y == 120) assert (a == CaveEcology.Habitat.ICE) == (t < -2);
                }
            }
        }
        // Marine and beach structure checks must still see the actual seabed biome.
        for (int y = 8; y < 128; y++)
            assert ecology.select(SEED, 12, y, 12, 1, -64, 32, 18, 1, .01f, (short)-900) == null;
    }

    private static void checkBasement(int x, int y, int z, CaveEcology.Habitat old, CaveEcology.Habitat expected) {
        int col = x / 56, row = z / 60;
        short metres = (short)(300 + Math.floorMod(17*row+29*col, 2600));
        int ground = 62 + metres / 30;
        float t = Math.floorMod(col+row, 7) == 0 ? -7 : 16;
        float moisture = Math.floorMod(3*col+row, 5) * .5f;
        float slope = Math.floorMod(col-row, 4) * .17f;
        var legacy = new CaveEcology(30, true);
        var dry = new CaveEcology(30, true, true);
        assert legacy.select(SEED, x,y,z,1,-64,ground,t,moisture,slope,metres) == old;
        assert dry.select(SEED, x,y,z,1,-64,ground,t,moisture,slope,metres) == expected;
        float depth = RealisticTerrain.waterTableDepthMeters(SEED, x, z, metres, slope, t,
                moisture * (500 + Math.max(0,t) * 20));
        var site = GeologyModel.realistic(SEED, -64, 1).column(x,z,ground,t,depth,
                new RockColumn(SEED,x,z,1,30,-64,true)::host);
        assert site.cavity(y) == (expected == DEEP_DARK ? 1 : 2);
        if (expected == DEEP_DARK) assert y >= site.waterY() + 4;
    }

    private static void check(CaveEcology ecology, int floor, int scale) {
        var model = GeologyModel.realistic(SEED, floor, scale);
        var habitats = new EnumMap<CaveEcology.Habitat, Integer>(CaveEcology.Habitat.class);
        Map<Integer,Integer> contacts = new java.util.TreeMap<>();
        for (int row = -65; row <= 65; row++) for (int col = -80; col <= 80; col++) {
            int x = col * 56 * scale, z = row * 60 * scale;
            short metres = (short)(300 + Math.floorMod(17*row+29*col, 2600));
            int ground = 62 + (int)Math.floor(metres/(30f/scale));
            float t = Math.floorMod(col+row, 7) == 0 ? -7 : 16;
            float moisture = Math.floorMod(3*col+row, 5) * .5f;
            float slope = Math.floorMod(col-row, 4) * .17f;
            var beds = new RockColumn(SEED,x,z,scale,30f/scale,floor);
            float depth = RealisticTerrain.waterTableDepthMeters(SEED, x/scale, z/scale, metres, slope, t,
                    moisture * (500 + Math.max(0,t) * 20));
            var column = model.column(x,z,ground,t,depth,beds::host);
            for (int y = ground; y > floor; y -= 8 * scale) {
                var kind = ecology.select(SEED, x,y,z,scale,floor,ground,t,moisture,slope,metres);
                if (ground-y <= MIN_ROOF) { assert kind == null; continue; }
                habitats.merge(kind,1,Integer::sum);
                if (kind == AQUIFER) assert y <= column.waterY();
                if (kind == LUSH) assert t > 5 && moisture > .85 && y > column.waterY();
                if (kind == DEEP_DARK) assert column.rock(y) == ROCK_DEEPSLATE;
            }
            // Invoke the production deposit and the biome resolver at the same wall,
            // not nearest quart. The latter can straddle a real lithologic boundary.
            for (var m : column.caveMarkers()) {
                var kind = ecology.select(SEED,x,m.y(),z,scale,floor,ground,t,moisture,slope,metres);
                switch (m.material()) {
                    case GeologyModel.ICE -> { assert kind == CaveEcology.Habitat.ICE; }
                    case GeologyModel.SULFUR -> { assert kind == CaveEcology.Habitat.SULFUR; }
                    case SALT, GYPSUM -> { assert kind == EVAPORITE; }
                    case GLOW -> { assert kind == AQUIFER || kind == FUNGAL; }
                    default -> throw new AssertionError(m);
                }
                contacts.merge(m.material(),1,Integer::sum);
            }
        }
        System.out.println("floor="+floor+" habitats="+habitats+" contacts="+contacts);
        assert habitats.size() == CaveEcology.Habitat.values().length;
        assert contacts.size() == 5;
    }
}
