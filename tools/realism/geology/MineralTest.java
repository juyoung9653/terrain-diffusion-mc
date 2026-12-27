package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.Map;
import java.util.TreeMap;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** CLI test with real upper beds. No Minecraft registries or mod classes are loaded. */
public final class MineralTest {
    public static void main(String[] args) {
        Map<String, String> empty = Map.of();
        for (var family : OreAffinity.values()) {
            assert family.variant("minecraft:granite", empty::get) == null;
            assert family.variant("create:limestone", empty::get) == null;
            assert family.variant("minecraft:stone", key -> key) == null;
            assert family.variant("minecraft:deepslate", key -> key) == null;
        }
        var registered = Map.of(
                "excavated_variants:excavated_variants__minecraft_iron_ore__excavated_variants__minecraft_granite", "iron",
                "excavated_variants:excavated_variants__create_zinc_ore__excavated_variants__create_limestone", "zinc",
                "excavated_variants:excavated_variants__minecraft_copper_ore__excavated_variants__minecraft_dripstone", "copper");
        assert OreAffinity.IRON.variant("minecraft:granite", registered::get).equals("iron");
        assert OreAffinity.COPPER.variant("minecraft:granite", registered::get) == null;
        assert OreAffinity.COPPER.variant("minecraft:dripstone_block", registered::get).equals("copper");
        assert OreAffinity.ZINC.variant("create:limestone", registered::get).equals("zinc");
        assert acceptsHost(ORE_EMERALD, LIMESTONE) && !acceptsHost(ORE_EMERALD, ROCK_TUFF);
        assert !isOre(ORE_ZINC) && !isOre(ORE_EMERALD);
        assert new GeologyModel(42, -400, 1, 2).column(30, 40, 127).caveMarkers().isEmpty();
        check(-64, 1);
        check(-736, 2);
    }

    private static void check(int floor, int scale) {
        long seed = 91357;
        var model = GeologyModel.realistic(seed, floor, scale);
        int ground = 63 + 52 * scale;
        var faces = new TreeMap<Integer, Integer>();
        var thick = new TreeMap<Integer, Integer>();
        int attempts = 0;
        for (int i = -1800; i < 1800; i += 32) for (int j = -1800; j < 1800; j += 32) {
            int x = i * scale, z = j * scale;
            var beds = new RockColumn(seed, x, z, scale, 30f / scale, floor);
            for (int climate = 0; climate < 3; climate++) {
                int temperature = climate == 2 ? -12 : 16;
                int waterDepth = climate == 0 ? 8 : 48;
                var column = model.column(x, z, ground, temperature, waterDepth, beds::host);
                attempts++;
                for (var marker : column.caveMarkers()) {
                    int y = marker.y(), air = marker.airY(), id = marker.material();
                    assert column.material(y) == id && column.cavity(y) == 0;
                    assert column.cavity(air) == (marker.flooded() ? 2 : 1) && Math.abs(y - air) == 1;
                    assert y > floor + 8 && y < ground - MIN_ROOF;
                    assert id == GLOW || !marker.flooded();
                    if (id == ICE) assert temperature < 0;
                    if (id == GLOW) assert waterDepth < 18;
                    if (id == SALT || id == GYPSUM) assert waterDepth > 20;
                    if (id == SALT || id == GYPSUM || id == SULFUR) {
                        int behind = y + (y - air);
                        if (column.material(behind) == id) {
                            assert column.cavity(behind) == 0 && behind > column.waterY();
                            thick.merge(id, 1, Integer::sum);
                        }
                    }
                    faces.merge(id, 1, Integer::sum);
                }
            }
        }
        System.out.printf("floor=%d scale=%d columns=%d predictedContacts=%s multiBlock=%s%n",
                floor, scale, attempts, faces, thick);
        assert faces.size() == 5 && thick.size() == 3;
    }
}
