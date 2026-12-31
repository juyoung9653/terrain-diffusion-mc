import com.github.xandergos.terraindiffusionmc.world.structure.StructureResourceRepairs;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

/** The original mod jars are input only. Do not copy their templates into the test tree. */
public class StructureResourceRepairsTest {
    static final String REGISTRY = "minecraft:worldgen/template_pool";
    static final Map<String, String> templates = new HashMap<>(), pools = new HashMap<>();

    static void index(String jar) throws IOException {
        try (var zip = new ZipFile(jar)) {
            for (var entry : java.util.Collections.list(zip.entries())) {
                String[] parts = entry.getName().split("/", 3);
                if (parts.length != 3 || !parts[0].equals("data")) continue;
                String path = parts[2];
                if (path.startsWith("worldgen/template_pool/") && path.endsWith(".json"))
                    pools.put(parts[1] + ":" + path.substring("worldgen/template_pool/".length(), path.length() - 5), jar);
                if (path.startsWith("structure/") && path.endsWith(".nbt"))
                    templates.put(parts[1] + ":" + path.substring("structure/".length(), path.length() - 4), jar);
            }
        }
    }

    static CompoundTag read(String id) throws IOException {
        String file = "data/" + id.replace(":", "/structure/") + ".nbt";
        try (var zip = new ZipFile(templates.get(id)); var input = zip.getInputStream(zip.getEntry(file))) {
            return NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap());
        }
    }

    static JsonElement readPool(String id) throws IOException {
        String file = "data/" + id.replace(":", "/worldgen/template_pool/") + ".json";
        try (var zip = new ZipFile(pools.get(id)); var input = zip.getInputStream(zip.getEntry(file))) {
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    static void testPools() throws IOException {
        int repaired = 0, removed = 0, edited = 0;
        for (String id : pools.keySet()) {
            if (!StructureResourceRepairs.matchesPool(id)) continue;
            var original = readPool(id);
            var snapshot = original.deepCopy();
            assert StructureResourceRepairs.adapt(REGISTRY, id, original, key -> true) == original;
            assert StructureResourceRepairs.adapt(REGISTRY, id, original, key -> false) == original;
            assert StructureResourceRepairs.adapt("other:registry", id, original, templates::containsKey) == original;
            var fixed = StructureResourceRepairs.adapt(REGISTRY, id, original, templates::containsKey);
            assert original.equals(snapshot) && fixed != original : id;
            assert StructureResourceRepairs.adapt(REGISTRY, id, fixed, templates::containsKey) == fixed;
            edited++;
            var entries = fixed.getAsJsonObject().getAsJsonArray("elements");
            int index = 0;
            for (var before : original.getAsJsonObject().getAsJsonArray("elements")) {
                String old = location(before);
                if (!templates.containsKey(old) && (old.endsWith("/toolsmith1")
                        || old.endsWith("/graveyard3") || old.endsWith("/tent_savanna_plateau_6"))) {
                    removed++;
                    continue;
                }
                var after = entries.get(index++);
                String location = location(after);
                assert templates.containsKey(location) : location;
                if (templates.containsKey(old)) {
                    assert before.equals(after) : old;
                } else {
                    var expected = before.getAsJsonObject().deepCopy();
                    expected.getAsJsonObject("element").addProperty("location", location);
                    assert expected.equals(after) : old;
                    String connector = switch (id) {
                        case "kaisyn:village/swamp_boat/streets" -> "minecraft:street";
                        case "kaisyn:village/exclusives/nilotic/houses" -> "minecraft:building_floor";
                        case "kaisyn:outpost/camps/savanna_plateau/side/tower_pieces" -> "minecraft:bottom";
                        case "terralith:village/desert/houses", "terralith:village/desert/houses_extra" -> "minecraft:entrance";
                        case "betterdungeons:zombie_dungeon/terminators/big_stairs_terminators" ->
                                "betterdungeons:zombie_dungeon/big_stairs";
                        case "hopo:mobs/guardian" -> "minecraft:mob_ocean";
                        default -> throw new AssertionError(id);
                    };
                    assert hasConnector(read(location), connector) : location;
                    repaired++;
                }
            }
            assert index == entries.size() && index > 0;
        }
        assert edited == 10 && repaired == 16 && removed == 5 : edited + "/" + repaired + "/" + removed;
        var one = readPool("terralith:village/desert/houses").getAsJsonObject();
        one.getAsJsonArray("elements").asList().removeIf(e -> !location(e).endsWith("/toolsmith1"));
        assert StructureResourceRepairs.adapt(REGISTRY, "terralith:village/desert/houses", one, templates::containsKey) == one;
        assert StructureResourceRepairs.additionalPools(key -> false).isEmpty();
        var synthetic = StructureResourceRepairs.additionalPools(templates::containsKey);
        assert synthetic.size() == 1 && !pools.containsKey("epic:base1");
        var base = synthetic.get("epic:base1").getAsJsonObject();
        String target = location(base.getAsJsonArray("elements").get(0));
        assert target.equals("epic:epic_witch_hut/base/base1") && templates.containsKey(target);
        assert hasConnector(read(target), "epic:base1");
        System.out.println("10 pools, 16 restored locations, 5 absent options excluded, 1 hut base pool");
    }

    static String location(JsonElement entry) {
        return entry.getAsJsonObject().getAsJsonObject("element").get("location").getAsString();
    }

    static boolean hasConnector(CompoundTag template, String name) {
        return template.getList("blocks", Tag.TAG_COMPOUND).stream()
                .map(t -> ((CompoundTag) t).getCompound("nbt"))
                .anyMatch(n -> n.getString("id").equals("minecraft:jigsaw") && n.getString("name").equals(name));
    }

    static void testTemplates() throws IOException {
        int edited = 0, changed = 0;
        for (String id : templates.keySet()) {
            if (!StructureResourceRepairs.matchesTemplate(id)) continue;
            var original = read(id);
            var snapshot = original.copy();
            assert StructureResourceRepairs.adaptTemplate(id, original, key -> true) == original;
            assert StructureResourceRepairs.adaptTemplate(id, original, key -> false) == original;
            assert StructureResourceRepairs.adaptTemplate("other:template", original, pools::containsKey) == original;
            var fixed = StructureResourceRepairs.adaptTemplate(id, original, pools::containsKey);
            assert original.equals(snapshot) && fixed != original : id;
            assert StructureResourceRepairs.adaptTemplate(id, fixed, pools::containsKey) == fixed;
            edited++;
            var before = snapshot.getList("blocks", Tag.TAG_COMPOUND);
            var after = fixed.getList("blocks", Tag.TAG_COMPOUND);
            for (int i = 0; i < before.size(); i++) {
                var old = before.getCompound(i).getCompound("nbt");
                if (!"minecraft:jigsaw".equals(old.getString("id")) || pools.containsKey(old.getString("pool"))) continue;
                var jig = after.getCompound(i).getCompound("nbt");
                String pool = jig.getString("pool");
                assert pools.containsKey(pool) : pool;
                old.putString("pool", pool);
                if (id.contains("crossroad_02")) {
                    for (String key : new String[]{"name", "target"})
                        old.putString(key, old.getString(key).replace("epic:", "minecraft:"));
                } else if (id.contains("medium_ice_room12")) {
                    old.putString("name", "epic:medium_ice_rooms");
                    old.putString("target", "epic:medium_ice_rooms");
                }
                boolean connects = false;
                for (var e : readPool(pool).getAsJsonObject().getAsJsonArray("elements")) {
                    if (!e.getAsJsonObject().getAsJsonObject("element").has("location")) continue;
                    var child = read(location(e));
                    connects |= hasConnector(child, jig.getString("target"));
                    if (pool.endsWith("/villagers"))
                        assert !child.getList("entities", Tag.TAG_COMPOUND).isEmpty() : pool;
                    else if (connects) break;
                }
                assert connects : pool;
                changed++;
            }
            assert snapshot.equals(fixed) : id;
        }
        assert edited == 8 && changed == 12 : edited + "/" + changed;
        System.out.println("8 templates, 12 connectors, unrelated blocks and pack overrides preserved");
    }

    public static void main(String[] args) throws IOException {
        for (String jar : args) index(jar);
        testPools();
        testTemplates();
    }
}
