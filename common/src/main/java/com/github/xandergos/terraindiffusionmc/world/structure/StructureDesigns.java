package com.github.xandergos.terraindiffusionmc.world.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

/** A ticket belongs to a design, not to every biome, material or entrance using it. */
public final class StructureDesigns {
    private StructureDesigns() {}

    public static String design(String family, String id) {
        String mod = id.substring(0,id.indexOf(':'));
        return switch (family) {
            case "mineshafts" -> switch (mod) {
                case "mmr" -> id.endsWith("_underground") ? "mmr:tunnels" : "mmr:entrance";
                case "zens_better_mineshafts" -> id;
                default -> mod+":mine";
            };
            case "shipwrecks" -> mod+":wreck";
            case "ocean_ruins" -> id.equals("hopo:underwater/underwater_city") ? id : mod+":ruins";
            case "ruined_portals" -> switch (mod) {
                case "minecraft" -> "minecraft:portal";
                case "zens_better_ruined_portals" -> id.contains("_buried") || id.endsWith("_nether")
                        ? mod+":buried" : mod+":surface";
                default -> id;
            };
            case "pillager_outposts" -> {
                if (!mod.equals("towns_and_towers") || !id.contains("outpost_")) yield id;
                String style = id.substring(id.indexOf("outpost_")+8);
                yield mod+":"+switch (style) {
                    case "ocean" -> "ship";
                    case "beach","savanna_plateau","snowy_beach","sparse_jungle","wooded_badlands" -> "camp";
                    case "badlands","desert","grove","jungle","old_growth_taiga","mediterranean","classic",
                            "iberian","rustic" -> "fort";
                    default -> "tower";
                };
            }
            default -> id;
        };
    }

    public static int weight(String family, String design) {
        return switch (family) {
            case "ancient_cities","ocean_monuments","woodland_mansions","strongholds","end_cities",
                    "trial_chambers","nether_complexes" -> 1;
            case "mineshafts" -> design.equals("minecraft:mine") || design.equals("hopo:mine") ? 2 : 1;
            case "desert_pyramids","jungle_temples" -> switch (design) {
                case "minecraft:jungle_pyramid","epic:epic_temple_ruin" -> 4;
                case "minecraft:desert_pyramid","epic:epic_temple","betterarcheology:temple_jungle" -> 2;
                default -> 1;
            };
            case "swamp_huts","igloos" -> switch (design) {
                case "minecraft:swamp_hut","minecraft:igloo","epic:small_igloo","terralith:igloo" -> 4;
                case "betterwitchhuts:witch_hut" -> 7;
                case "epic:large_igloo","epic:witch_hut" -> 1;
                default -> 2;
            };
            case "pillager_outposts" -> switch (design) {
                case "towns_and_towers:fort","towns_and_towers:ship","zens_better_pillager_outposts:pillager_outpost" -> 1;
                default -> 2;
            };
            case "shipwrecks" -> design.equals("minecraft:wreck") ? 4 : 2;
            case "ocean_ruins" -> design.equals("hopo:underwater/underwater_city") ? 1 : 4;
            case "ruined_portals" -> switch (design) {
                // The selected pool apportions these seven tickets across small, medium and grand.
                case "zens_better_ruined_portals:surface" -> 7;
                case "minecraft:portal","zens_better_ruined_portals:buried" -> 4;
                default -> 2;
            };
            case "nether_fossils" -> 4;
            default -> 1;
        };
    }

    // One registry entry can choose several distinct designs via a second draw.
    static int startWeight(String id) {
        return switch (id) {
            case "betterwitchhuts:witch_hut_sm" -> 4;
            case "betterwitchhuts:witch_hut_lg" -> 2;
            case "betterwitchhuts:witch_hut_double" -> 1;
            default -> {
                if (!id.startsWith("zens_better_ruined_portals:")) yield 0;
                yield switch (id.substring(id.lastIndexOf('/')+1)) {
                    case "small_1","small_2","small_3" -> 4;
                    case "medium_1","medium_2","grand" -> 3;
                    default -> 0;
                };
            }
        };
    }

    /** Family Order 1.0 matches an exact member list. Keep both the installed and expanded lists. */
    public static JsonElement byDesign(JsonElement source) {
        var result = new JsonArray();
        for (var item : source.getAsJsonArray()) {
            var row = item.getAsJsonObject();
            String name = row.get("family").getAsString();
            if (name.endsWith("villages")) { result.add(row); continue; }
            var copy = row.deepCopy();
            var members = copy.getAsJsonObject("members");
            for (String id : members.keySet()) {
                if (!id.equals("minecraft:bastion_remnant")) members.addProperty(id, ticket(name,id));
            }
            result.add(copy);
            var expanded = copy.deepCopy();
            var all = expanded.getAsJsonObject("members");
            for (String id : ZenStructureResources.members(name)) all.addProperty(id,ticket(name,id));
            if (all.size()!=members.size()) result.add(expanded);
        }
        return result;
    }

    private static String ticket(String family,String id) {
        String design = design(family,id);
        return weight(family,design)+"/"+design;
    }
}
