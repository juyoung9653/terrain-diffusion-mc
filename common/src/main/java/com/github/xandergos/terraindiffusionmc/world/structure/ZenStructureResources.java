package com.github.xandergos.terraindiffusionmc.world.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Split only the installed Zen overlays, before registry decoding. Never write mod or world files. */
public final class ZenStructureResources {
    private ZenStructureResources() {}
    private static final String PREFIX = "zens_better_";
    private static final String STRUCTURE = "worldgen/structure/";
    private static final String POOL = "worldgen/template_pool/";
    private static final List<String> STYLES = List.of("desert","plains","savanna","snowy","taiga");
    private static final List<String> VILLAGE_POOLS = List.of("town_centers","houses","streets","decor",
            "zombie/houses","zombie/streets","zombie/decor");
    private static final List<String> TRIAL_POOLS = List.of("trial_chambers/chambers/end","trial_chambers/hallway");
    private record Family(String name, List<String> paths) {
        Family(String name, String... paths) { this(name, List.of(paths)); }
        String namespace() { return PREFIX + name; }
        String key(String path) { return namespace()+":"+path; }
        boolean usesPools() { return name.equals("villages") || name.equals("trial_chambers"); }
        List<String> pools(String path) {
            if (name.equals("trial_chambers")) return TRIAL_POOLS;
            String style = path.substring("village_".length());
            return VILLAGE_POOLS.stream().map(p -> "village/"+style+"/"+p).toList();
        }
    }
    private static final List<Family> FAMILIES = List.of(
            new Family("ancient_cities","ancient_city"), new Family("end_cities","end_city"),
            new Family("mineshafts","mineshaft","mineshaft_mesa"), new Family("nether_fossils","nether_fossil"),
            new Family("ocean_monuments","monument"), new Family("pillager_outposts","pillager_outpost"),
            new Family("ruined_portals","ruined_portal","ruined_portal_desert","ruined_portal_jungle",
                    "ruined_portal_mountain","ruined_portal_ocean","ruined_portal_swamp","ruined_portal_nether"),
            new Family("trial_chambers","trial_chambers"),
            new Family("villages",STYLES.stream().map(s -> "village_"+s).toList()),
            new Family("woodland_mansions","mansion"));

    private record Split(Resource base, Resource zen) {}
    private static final List<String> EXTRA_PORTALS = List.of("ruined_portal_buried","ruined_portal_buried_mountain","ruined_portal_frozen");
    public static List<String> members(String name) {
        for (Family family : FAMILIES) if (family.name().equals(name)) {
            var paths = new ArrayList<>(family.paths());
            if (name.equals("ruined_portals")) paths.addAll(EXTRA_PORTALS);
            return paths.stream().map(family::key).toList();
        }
        return List.of();
    }
    private static Split split(ResourceManager manager, ResourceLocation file, String namespace) {
        Resource base = null, zen = null;
        for (Resource resource : manager.getResourceStack(file)) {
            if (resource.sourcePackId().equals("mod/"+namespace)) zen = resource;
            else base = resource;
        }
        return base == null || zen == null ? null : new Split(base,zen);
    }

    private static ResourceLocation file(String folder, String path) {
        return ResourceLocation.withDefaultNamespace(folder+path+".json");
    }
    private static JsonObject read(Resource resource) {
        try (var reader = resource.openAsReader()) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private static Resource json(Resource source, JsonObject data) {
        byte[] bytes = data.toString().getBytes(StandardCharsets.UTF_8);
        return new Resource(source.source(), () -> new ByteArrayInputStream(bytes), source::metadata);
    }

    // Aliases belong to a single jigsaw start. The same vanilla connector names can therefore
    // select different pools without rewriting NBT or changing a neighbour's assembly.
    private static Resource withPools(Family family, String path, Resource original) {
        JsonObject data = read(original);
        if (!"minecraft:jigsaw".equals(data.get("type").getAsString())) return null;
        JsonArray aliases = data.has("pool_aliases") ? data.getAsJsonArray("pool_aliases") : new JsonArray();
        for (String pool : family.pools(path)) {
            String target = family.key("td_split/"+pool);
            if (data.get("start_pool").getAsString().equals("minecraft:"+pool)) {
                data.addProperty("start_pool",target);
            } else {
                var alias = new JsonObject();
                alias.addProperty("type","minecraft:direct");
                alias.addProperty("alias","minecraft:"+pool);
                alias.addProperty("target",target);
                aliases.add(alias);
            }
        }
        data.add("pool_aliases",aliases);
        return json(original,data);
    }

    private static boolean poolsPresent(ResourceManager manager, Family family, String path) {
        return family.pools(path).stream().allMatch(pool -> split(manager,file(POOL,pool),family.namespace())!=null);
    }

    private static void weightPool(Map<ResourceLocation,Resource> result, String name) {
        var key = ResourceLocation.parse(name);
        Resource source = result.get(key);
        if (source==null || !source.sourcePackId().equals("mod/"+key.getNamespace())) return;
        var pool = read(source);
        for (var entry : pool.getAsJsonArray("elements")) {
            var element = entry.getAsJsonObject();
            var location = element.getAsJsonObject("element").get("location");
            if (location==null) return;
            int weight = StructureDesigns.startWeight(location.getAsString());
            if (weight==0) return;
            element.addProperty("weight",weight);
        }
        result.put(key,json(source,pool));
    }

    public static void separatePools(ResourceManager manager, Map<ResourceLocation,Resource> result) {
        weightPool(result,"betterwitchhuts:worldgen/template_pool/starts.json");
        // Three small forms, two medium forms and one grand form. Total weights 12:6:3.
        if (manager.getNamespaces().contains("zens_better_ruined_portals")) {
            for (String style : List.of("standard","desert","jungle","swamp","mountain","ocean","frozen")) {
                weightPool(result,"zens_better_ruined_portals:worldgen/template_pool/start/"+style+".json");
            }
        }
        for (Family family : FAMILIES) if (family.usesPools() && manager.getNamespaces().contains(family.namespace())) {
            for (String path : family.paths()) if (poolsPresent(manager,family,path)) {
                for (String pool : family.pools(path)) {
                    var key = file(POOL,pool);
                    var pair = split(manager,key,family.namespace());
                    result.put(key,pair.base());
                    result.putIfAbsent(ResourceLocation.fromNamespaceAndPath(family.namespace(),
                            POOL+"td_split/"+pool+".json"),pair.zen());
                }
            }
        }
    }

    public static Map<ResourceLocation,Resource> separate(ResourceManager manager, Map<ResourceLocation,Resource> resources,
                                                         boolean sets) {
        var result = new LinkedHashMap<>(resources);
        for (Family family : FAMILIES) {
            if (!manager.getNamespaces().contains(family.namespace())) continue;
            var ids = new LinkedHashMap<String,String>();
            for (String path : family.paths()) {
                var file = file(STRUCTURE,path);
                var original = manager.getResource(file).orElse(null);
                if (original == null) continue;
                var alias = ResourceLocation.fromNamespaceAndPath(family.namespace(),file.getPath());
                Resource variant;
                if (family.usesPools()) {
                    if (!poolsPresent(manager,family,path)) continue;
                    variant = withPools(family,path,original);
                } else if (path.equals("nether_fossil")) {
                    if (split(manager,ResourceLocation.withDefaultNamespace("structure/nether_fossils/fossil_1.nbt"),
                            family.namespace())==null) continue;
                    variant = original;
                } else {
                    var pair = split(manager,file,family.namespace());
                    if (pair==null) continue;
                    variant = pair.zen();
                    if (!sets) result.put(file,pair.base());
                }
                if (variant==null) continue;
                if (!sets) result.putIfAbsent(alias,variant);
                ids.put(family.key(path),"minecraft:"+path);
            }
            if (!sets || ids.isEmpty()) continue;
            if (family.name().equals("ruined_portals")) {
                for (String extra : EXTRA_PORTALS)
                    if (manager.getResource(ResourceLocation.fromNamespaceAndPath(family.namespace(),STRUCTURE+extra+".json")).isPresent())
                        ids.put(family.key(extra),"minecraft:ruined_portal");
            }
            var key = file("worldgen/structure_set/",family.name());
            var source = resources.get(key);
            if (source == null) continue;
            JsonObject data = read(source);
            var members = data.getAsJsonArray("structures");
            Set<String> present = new HashSet<>();
            for (var element : members) present.add(element.getAsJsonObject().get("structure").getAsString());
            ids.forEach((id,base) -> {
                if (!present.contains(base) || !present.add(id)) return;
                var member = new JsonObject();
                member.addProperty("structure",id);
                member.addProperty("weight",1);
                members.add(member);
            });
            if (!family.name().equals("villages")) for (var element : members) {
                var member = element.getAsJsonObject();
                var design = StructureDesigns.design(family.name(),member.get("structure").getAsString());
                member.addProperty("weight",StructureDesigns.weight(family.name(),design));
            }
            result.put(key,json(source,data));
            LogUtils.getLogger().info("TD Zen {} from {}: {} of {} designs registered",family.name(),
                    source.sourcePackId(),ids.keySet().stream().filter(present::contains).count(),ids.size());
        }
        return result;
    }

    public static Optional<Resource> template(ResourceManager manager, ResourceLocation id) {
        String path = id.getPath();
        String namespace = path.startsWith("ruined_portal/") ? PREFIX+"ruined_portals"
                : path.startsWith("nether_fossils/") ? PREFIX+"nether_fossils" : null;
        if (namespace==null || !manager.getNamespaces().contains(namespace)
                || !(id.getNamespace().equals("minecraft") || id.getNamespace().equals(namespace))) return Optional.empty();
        var pair = split(manager,ResourceLocation.withDefaultNamespace("structure/"+path+".nbt"),namespace);
        return pair==null ? Optional.empty() : Optional.of(id.getNamespace().equals(namespace) ? pair.zen() : pair.base());
    }
}
