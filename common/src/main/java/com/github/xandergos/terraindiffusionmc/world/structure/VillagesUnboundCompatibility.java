package com.github.xandergos.terraindiffusionmc.world.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.Map;
import java.util.function.Predicate;

/** Villages Unbound 1.0.2. Only the selected, unmodified data-pack templates are eligible. */
public final class VillagesUnboundCompatibility {
    private static final String VILLAGE = "villages_unbound:village/";
    private static final String JUNGLE = VILLAGE + "jungle/houses";
    private static final String MUSHROOM = VILLAGE + "mushroom_fields/houses";
    private static final String OLD = "beyond_the_village:";
    private static final String BABY = "terrain-diffusion-mc:villages_unbound/baby";
    private static final JsonElement MISSING_HOUSE = JsonParser.parseString("""
            {"weight":4,"element":{"element_type":"minecraft:legacy_single_pool_element",
            "projection":"rigid","processors":"minecraft:empty",
            "location":"villages_unbound:village/jungle/houses/house_14"}}
            """);

    // Before vanilla data fixing. 1.21.1 NBT tags use value hashes (Map for compounds,
    // List for lists, Arrays for primitive arrays), independent of JVM or compound key order.
    private static final Map<String, Integer> ORIGINALS = Map.ofEntries(
            Map.entry(VILLAGE + "cold_ocean/streets/road_12", 0xfe5aeb3b),
            Map.entry(VILLAGE + "cold_ocean/town_centers/center_1", 0x607d51a6),
            Map.entry(VILLAGE + "jungle/streets/road_1", 0xe5ef8ef6),
            Map.entry(VILLAGE + "jungle/streets/road_2", 0x97829bdb),
            Map.entry(VILLAGE + "jungle/streets/road_3", 0xda362748),
            Map.entry(VILLAGE + "jungle/streets/road_4", 0xd1384945),
            Map.entry(VILLAGE + "jungle/streets/road_5", 0x7fe2077e),
            Map.entry(JUNGLE + "/house_4", 0x96c549af),
            Map.entry(JUNGLE + "/house_6", 0x0c4acedc),
            Map.entry(JUNGLE + "/house_8", 0x576bcf01),
            Map.entry(JUNGLE + "/house_9", 0x73cf94b2),
            Map.entry(JUNGLE + "/house_18", 0x7c03dec8),
            Map.entry(MUSHROOM + "/house_16", 0xbbdda2d8),
            Map.entry(MUSHROOM + "/house_17", 0x7d35ed60),
            Map.entry(MUSHROOM + "/house_29", 0x140fa49e),
            Map.entry(VILLAGE + "mushroom_fields/town_centers/center_1", 0x7ec44b22));

    private VillagesUnboundCompatibility() { }

    public static boolean matchesPool(String id) {
        return JUNGLE.equals(id);
    }

    public static JsonElement adapt(String registryId, String id, JsonElement original, Predicate<String> hasTemplate) {
        if (!"minecraft:worldgen/template_pool".equals(registryId) || !matchesPool(id) || !original.isJsonObject()
                || hasTemplate.test(JUNGLE + "/house_14")) return original;
        var elements = original.getAsJsonObject().get("elements");
        if (elements == null || !elements.isJsonArray() || elements.getAsJsonArray().size() != 23
                || !MISSING_HOUSE.equals(elements.getAsJsonArray().get(13))) return original;
        var copy = original.getAsJsonObject().deepCopy();
        copy.getAsJsonArray("elements").remove(13);
        return copy;
    }

    public static boolean matchesTemplate(String id) {
        return ORIGINALS.containsKey(id);
    }

    public static CompoundTag adaptTemplate(String id, CompoundTag original, Predicate<String> hasPool) {
        Integer expected = ORIGINALS.get(id);
        if (expected == null || original.hashCode() != expected) return original;
        return switch (id) {
            // The spruce door, the shared path between the two huts and the tree edge (as in house_30).
            case MUSHROOM + "/house_16" -> addEntrance(original, 0, 5, "west_up");
            case MUSHROOM + "/house_17" -> addEntrance(original, 12, 6, "east_up");
            case MUSHROOM + "/house_29" -> addEntrance(original, 0, 3, "west_up");
            default -> repairLinks(original, hasPool);
        };
    }

    private static CompoundTag repairLinks(CompoundTag original, Predicate<String> hasPool) {
        var blocks = original.getList("blocks", Tag.TAG_COMPOUND);
        CompoundTag copy = null;
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.getCompound(i);
            if (!block.contains("nbt", Tag.TAG_COMPOUND)) continue;
            var nbt = block.getCompound("nbt");
            if (!"minecraft:jigsaw".equals(nbt.getString("id"))) continue;
            String pool = nbt.getString("pool");
            String replacement = switch (pool) {
                case "minecraft:village/jungle/villagers" -> "minecraft:village/plains/villagers";
                case "minecraft:village/swamp/villager_baby" -> BABY;
                default -> rename(pool);
            };
            if (pool.equals(replacement) || hasPool.test(pool) || !hasPool.test(replacement)) continue;
            if (copy == null) copy = original.copy();
            var fixed = copy.getList("blocks", Tag.TAG_COMPOUND).getCompound(i).getCompound("nbt");
            fixed.putString("pool", replacement);
            fixed.putString("name", rename(nbt.getString("name")));
            fixed.putString("target", rename(nbt.getString("target")));
        }
        return copy == null ? original : copy;
    }

    private static String rename(String id) {
        return id.startsWith(OLD) ? "villages_unbound:" + id.substring(OLD.length()) : id;
    }

    private static CompoundTag addEntrance(CompoundTag original, int x, int z, String orientation) {
        var copy = original.copy();
        ListTag palette = copy.getList("palette", Tag.TAG_COMPOUND);
        for (var entry : copy.getList("blocks", Tag.TAG_COMPOUND)) {
            var block = (CompoundTag) entry;
            var pos = block.getList("pos", Tag.TAG_INT);
            if (pos.getInt(0) != x || pos.getInt(1) != 1 || pos.getInt(2) != z) continue;
            if (!"minecraft:air".equals(palette.getCompound(block.getInt("state")).getString("Name"))) return original;
            var properties = new CompoundTag();
            properties.putString("orientation", orientation);
            var state = new CompoundTag();
            state.putString("Name", "minecraft:jigsaw");
            state.put("Properties", properties);
            block.putInt("state", palette.size());
            palette.add(state);
            var nbt = new CompoundTag();
            nbt.putString("id", "minecraft:jigsaw");
            nbt.putString("joint", "rollable");
            nbt.putString("name", "villages_unbound:houses");
            nbt.putString("pool", MUSHROOM);
            nbt.putString("target", "minecraft:empty");
            nbt.putString("final_state", "minecraft:air");
            block.put("nbt", nbt);
            return copy;
        }
        return original;
    }
}
