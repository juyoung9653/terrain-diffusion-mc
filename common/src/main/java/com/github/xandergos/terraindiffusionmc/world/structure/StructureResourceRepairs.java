package com.github.xandergos.terraindiffusionmc.world.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/** Exact broken references in the 1.21.1 packs. A supplied original always takes precedence. */
public final class StructureResourceRepairs {
    private static final String SWAMP = "kaisyn:village/swamp_boat/streets";
    private static final String NILOTIC = "kaisyn:village/exclusives/nilotic/houses";
    private static final String CAMP = "kaisyn:outpost/camps/savanna_plateau/side/";
    private static final String TOWER = CAMP + "tower_pieces";
    private static final String TENT = CAMP + "tent_savanna_plateau";
    private static final String DESERT = "terralith:village/desert/houses";
    private static final String CHAPEL = "structory:harvest/chapel/";
    private static final String LIGHTHOUSE = "kaisyn:village/beach_lighthouse/";
    private static final String BISHOP = "kaisyn:village/exclusives/mediterranean/";
    private static final String CHIEF = "kaisyn:village/sparse_jungle_polynesian/";
    private static final String TAIGA = "minecraft:village/taiga/streets/crossroad_02";
    private static final String SAND = "epic:epic_dungeon/sand_dungeon/large_sand_dungeon";
    private static final String ICE = "epic:epic_dungeon/ice_dungeon/medium_ice_rooms/medium_ice_room12";
    private record BottomConnector(String pool, String destination) { }
    // The three special T&T villager files contain only air and a jigsaw, with no entities.
    // Use the local pool already selected by the other villager connectors in that village.
    private static final Map<String, BottomConnector> BOTTOM = Map.of(
            LIGHTHOUSE + "town_centers/beach_meeting_point_1", new BottomConnector(
                    LIGHTHOUSE + "villager_lighthouse_master", "minecraft:village/plains/villagers"),
            BISHOP + "town_centers/med_meeting_point_1", new BottomConnector(
                    BISHOP + "villager_bishop", "minecraft:village/savanna/villagers"),
            CHIEF + "town_centers/sparse_jungle_meeting_point_1", new BottomConnector(
                    CHIEF + "villager_village_chief", "kaisyn:village/jungle_tribal/villagers"),
            "kaisyn:village/meadow_swiss/houses/meadow_shepherd_1", new BottomConnector(
                    "kaisyn:village/meadow_swiss/villagers", "minecraft:village/plains/villagers"),
            "structory:harvest/camp/well_bottom", new BottomConnector(
                    "structory:harvest/well_bottom", "structory:harvest/well_bottoms"));

    private StructureResourceRepairs() { }

    /** Replace a file only by its counterpart. Never borrow a similar but incompatible piece. */
    private static final Map<String, Map<String, String>> REPLACEMENTS = replacements();

    private static Map<String, Map<String, String>> replacements() {
        Map<String, String> tops = new LinkedHashMap<>();
        // The camp's own fallback is the village tower_tops pool, with these same seven caps.
        for (int i = 1; i <= 7; i++) {
            String suffix = "/savanna_plateau_tower_top_" + i;
            tops.put(TOWER + suffix, "kaisyn:village/savanna_plateau_ramshackled/tower_pieces" + suffix);
        }
        var desert = Map.of(DESERT + "/farmer", DESERT + "/farm1");
        return Map.of(
                SWAMP, Map.of(SWAMP + "/crossroad_03", SWAMP + "/corssroad_03",
                        SWAMP + "/crossroad_05", SWAMP + "/corssroad_05"),
                NILOTIC, Map.of(NILOTIC + "/nilotic_big_house_1", NILOTIC + "/nilotic_large_house_1",
                        NILOTIC + "/nilotic_letherworker_and_shepherd_1", NILOTIC + "/nilotic_leatherworker_and_shepherd_1",
                        NILOTIC + "/nilotic_masons_1", NILOTIC + "/nilotic_mason_1"),
                TOWER, Map.copyOf(tops),
                DESERT, desert, DESERT + "_extra", desert,
                "hopo:mobs/guardian", Map.of("hopo:mineshaft/mobs/guardian", "hopo:underwater_city/mobs/guardian"),
                "betterdungeons:zombie_dungeon/terminators/big_stairs_terminators",
                        Map.of("betterdungeons:zombie_dungeon/big_stairs_crumbled_0",
                                "betterdungeons:zombie_dungeon/big_stairs/big_stairs_crumbled_0"));
    }

    // No matching template exists. Keep the other members and their relative weights.
    // In particular, ruins/graveyard3 uses chapel_start while the path targets chapel_end.
    private static final Map<String, String> MISSING = Map.of(
            TENT, TENT + "_6",
            DESERT, DESERT + "/toolsmith1", DESERT + "_extra", DESERT + "/toolsmith1",
            "structory:chapel/secondary", CHAPEL + "graveyard3", CHAPEL + "secondary", CHAPEL + "graveyard3");

    public static boolean matchesPool(String id) {
        return REPLACEMENTS.containsKey(id) || MISSING.containsKey(id);
    }

    public static JsonElement adapt(String registryId, String elementId, JsonElement original,
                                    Predicate<String> hasTemplate) {
        if (!"minecraft:worldgen/template_pool".equals(registryId) || !matchesPool(elementId)
                || !original.isJsonObject() || !(original.getAsJsonObject().get("elements") instanceof JsonArray entries))
            return original;
        Map<String, String> replacements = REPLACEMENTS.getOrDefault(elementId, Map.of());
        String missing = MISSING.get(elementId);
        JsonObject result = original.getAsJsonObject().deepCopy();
        JsonArray copy = result.getAsJsonArray("elements");
        boolean changed = false;
        boolean hasSurvivor = false;
        for (int i = copy.size() - 1; i >= 0; i--) {
            if (!(copy.get(i) instanceof JsonObject entry) || !(entry.get("element") instanceof JsonObject piece)
                    || !piece.has("element_type") || !piece.get("element_type").isJsonPrimitive()
                    || !piece.has("location") || !piece.get("location").isJsonPrimitive()) continue;
            String type = piece.get("element_type").getAsString();
            if (!"minecraft:single_pool_element".equals(type) && !"minecraft:legacy_single_pool_element".equals(type)
                    && !"yungsapi:yung_single_element".equals(type)) continue;
            String location = piece.get("location").getAsString();
            String replacement = replacements.get(location);
            if (replacement == null && !location.equals(missing)) {
                if (missing != null && !hasSurvivor) hasSurvivor = hasTemplate.test(location);
                continue;
            }
            if (hasTemplate.test(location)) continue;
            if (replacement == null) {
                copy.remove(i);
            } else {
                if (!hasTemplate.test(replacement)) continue;
                piece.addProperty("location", replacement);
                hasSurvivor = true;
            }
            changed = true;
        }
        if (!changed || (missing != null && !hasSurvivor)) return original;
        return result;
    }

    /** The hut's matching base is present, but the one-piece pool used by all three huts is absent. */
    public static Map<String, JsonElement> additionalPools(Predicate<String> hasTemplate) {
        String location = "epic:epic_witch_hut/base/base1";
        if (!hasTemplate.test(location)) return Map.of();
        JsonObject piece = new JsonObject();
        piece.addProperty("element_type", "minecraft:single_pool_element");
        piece.addProperty("projection", "rigid");
        piece.addProperty("processors", "minecraft:empty");
        piece.addProperty("location", location);
        JsonObject entry = new JsonObject();
        entry.addProperty("weight", 1);
        entry.add("element", piece);
        JsonArray entries = new JsonArray();
        entries.add(entry);
        JsonObject pool = new JsonObject();
        pool.addProperty("fallback", "minecraft:empty");
        pool.add("elements", entries);
        return Map.of("epic:base1", pool);
    }

    public static boolean matchesTemplate(String id) {
        return TAIGA.equals(id) || SAND.equals(id) || ICE.equals(id) || BOTTOM.containsKey(id);
    }

    public static CompoundTag adaptTemplate(String id, CompoundTag original, Predicate<String> hasPool) {
        if (!matchesTemplate(id)) return original;
        ListTag blocks = original.getList("blocks", Tag.TAG_COMPOUND);
        CompoundTag result = original;
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = blocks.getCompound(i);
            if (!block.contains("nbt", Tag.TAG_COMPOUND)) continue;
            CompoundTag jig = block.getCompound("nbt");
            if (!"minecraft:jigsaw".equals(jig.getString("id"))) continue;
            String pool = jig.getString("pool");
            String name = jig.getString("name");
            String target = jig.getString("target");
            String destination = switch (id) {
                case TAIGA -> {
                    if (pool.equals("epic:village/taiga/streets") && name.equals("epic:streets")
                            && target.equals(name)) yield "minecraft:village/taiga/streets";
                    if (pool.equals("epic:village/taiga/houses") && name.equals("minecraft:empty")
                            && target.equals("epic:building_entrance")) yield "minecraft:village/taiga/houses";
                    yield null;
                }
                case SAND -> pool.equals("epic:large_sand_roomsa") && name.equals("epic:large_sand_rooms")
                        && target.equals(name) ? name : null;
                case ICE -> pool.equals("epic:small_ice_rooms") && name.equals(pool) && target.equals(pool)
                        ? "epic:medium_ice_rooms" : null;
                default -> {
                    var connector = BOTTOM.get(id);
                    yield pool.equals(connector.pool()) && name.equals("minecraft:bottom") && target.equals(name)
                            ? connector.destination() : null;
                }
            };
            if (destination == null || hasPool.test(pool) || !hasPool.test(destination)) continue;
            if (result == original) result = original.copy();
            CompoundTag fixed = result.getList("blocks", Tag.TAG_COMPOUND).getCompound(i).getCompound("nbt");
            fixed.putString("pool", destination);
            if (id.equals(TAIGA)) {
                fixed.putString("name", name.replace("epic:", "minecraft:"));
                fixed.putString("target", target.replace("epic:", "minecraft:"));
            } else if (id.equals(ICE)) {
                fixed.putString("name", destination);
                fixed.putString("target", destination);
            }
        }
        return result;
    }
}
