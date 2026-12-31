import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Predicate;
import java.util.zip.ZipFile;

import static com.github.xandergos.terraindiffusionmc.world.structure.VillagesUnboundCompatibility.*;

/** Read actual installed resources, with no copy of the third-party templates in the repository. */
public final class VillagesUnboundCompatibilityTest {
    private static final String REGISTRY = "minecraft:worldgen/template_pool";
    private static final String JUNGLE = "villages_unbound:village/jungle/houses";
    private static final String BABY = "terrain-diffusion-mc:villages_unbound/baby";

    private static String poolFile(String id) {
        return "data/" + id.replace(":", "/worldgen/template_pool/") + ".json";
    }

    private static String templateFile(String id) {
        return "data/" + id.replace(":", "/structure/") + ".nbt";
    }

    private static CompoundTag read(ZipFile jar, String file) throws IOException {
        try (var input = jar.getInputStream(jar.getEntry(file))) {
            return NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap());
        }
    }

    private static void checkJunglePool(ZipFile mod) throws IOException {
        JsonElement original;
        try (var input = mod.getInputStream(mod.getEntry(poolFile(JUNGLE)))) {
            original = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assert matchesPool(JUNGLE);
        assert !matchesPool(JUNGLE + "_custom");
        assert adapt(REGISTRY, JUNGLE, original, id -> id.equals(JUNGLE + "/house_14")) == original;
        assert adapt("minecraft:worldgen/structure", JUNGLE, original, id -> false) == original;
        var custom = original.deepCopy().getAsJsonObject();
        custom.getAsJsonArray("elements").get(13).getAsJsonObject().addProperty("weight", 5);
        assert adapt(REGISTRY, JUNGLE, custom, id -> false) == custom;
        var fixed = adapt(REGISTRY, JUNGLE, original, id -> mod.getEntry(templateFile(id)) != null);
        var entries = fixed.getAsJsonObject().getAsJsonArray("elements");
        assert entries.size() == 22;
        assert original.getAsJsonObject().getAsJsonArray("elements").size() == 23;
        assert adapt(REGISTRY, JUNGLE, fixed, id -> false) == fixed;
        for (var entry : entries) {
            String location = entry.getAsJsonObject().getAsJsonObject("element").get("location").getAsString();
            assert mod.getEntry(templateFile(location)) != null : location;
        }
    }

    private static void checkBaby(ZipFile vanilla, Path data) throws IOException {
        var pool = JsonParser.parseString(Files.readString(data.resolve(poolFile(BABY)))).getAsJsonObject();
        var entries = pool.getAsJsonArray("elements");
        assert entries.size() == 1;
        var element = entries.get(0).getAsJsonObject().getAsJsonObject("element");
        var template = read(vanilla, templateFile(element.get("location").getAsString()));
        var baby = template.getList("entities", Tag.TAG_COMPOUND).getCompound(0).getCompound("nbt");
        assert baby.getString("id").equals("minecraft:villager") && baby.getInt("Age") < 0;
        var plug = template.getList("blocks", Tag.TAG_COMPOUND).stream().map(CompoundTag.class::cast)
                .filter(block -> block.contains("nbt")).findFirst().orElseThrow();
        assert plug.getCompound("nbt").getString("name").equals("minecraft:bottom");
        assert orientation(template, plug).startsWith("down_");
    }

    private static String orientation(CompoundTag template, CompoundTag block) {
        return template.getList("palette", Tag.TAG_COMPOUND).getCompound(block.getInt("state"))
                .getCompound("Properties").getString("orientation");
    }

    public static void main(String[] args) throws IOException {
        try (var mod = new ZipFile(args[0]); var vanilla = new ZipFile(args[1])) {
            Path data = Path.of(args[2]);
            Predicate<String> exists = id -> mod.getEntry(poolFile(id)) != null || vanilla.getEntry(poolFile(id)) != null
                    || Files.isRegularFile(data.resolve(poolFile(id)));
            checkJunglePool(mod);
            checkBaby(vanilla, data);
            int templates = 0, changed = 0, legacy = 0, villagers = 0, babies = 0, entrances = 0;
            String prefix = "data/villages_unbound/structure/";
            for (var file : mod.stream().map(e -> e.getName())
                    .filter(f -> f.startsWith(prefix) && f.endsWith(".nbt")).toList()) {
                templates++;
                var id = "villages_unbound:" + file.substring(prefix.length(), file.length() - 4);
                var original = read(mod, file);
                int hash = original.hashCode();
                var fixed = adaptTemplate(id, original, exists);
                assert hash == original.hashCode() : id;
                assert matchesTemplate(id) == (fixed != original) : id;
                if (fixed != original) {
                    changed++;
                    assert adaptTemplate(id, fixed, exists) == fixed;
                    original.putString("custom", "replacement");
                    assert adaptTemplate(id, original, exists) == original;
                    original.remove("custom");
                    if (!id.contains("mushroom_fields/houses/")) {
                        assert adaptTemplate(id, original, pool -> true) == original;
                        assert adaptTemplate(id, original, pool -> false) == original;
                    }
                }
                var blocks = fixed.getList("blocks", Tag.TAG_COMPOUND);
                var before = original.getList("blocks", Tag.TAG_COMPOUND);
                for (int i = 0; i < blocks.size(); i++) {
                    var block = blocks.getCompound(i);
                    if (!block.contains("nbt")) continue;
                    var nbt = block.getCompound("nbt");
                    if (!"minecraft:jigsaw".equals(nbt.getString("id"))) continue;
                    var prior = before.getCompound(i).getCompound("nbt");
                    var pool = nbt.getString("pool");
                    assert exists.test(pool) || "minecraft:empty".equals(pool) : id + " " + pool;
                    if (prior.getString("pool").startsWith("beyond_the_village:")) {
                        legacy++;
                        for (var key : new String[]{"pool", "name", "target"})
                            assert nbt.getString(key).equals(prior.getString(key)
                                    .replace("beyond_the_village:", "villages_unbound:")) : id;
                    } else if (prior.getString("pool").equals("minecraft:village/jungle/villagers")) {
                        assert pool.equals("minecraft:village/plains/villagers");
                        villagers++;
                    } else if (prior.getString("pool").equals("minecraft:village/swamp/villager_baby")) {
                        assert pool.equals(BABY);
                        babies++;
                    } else if (prior.isEmpty()) {
                        var pos = block.getList("pos", Tag.TAG_INT);
                        String entry = pos + " " + orientation(fixed, block);
                        assert entry.equals(switch (id.substring(id.lastIndexOf('/') + 1)) {
                            case "house_16" -> "[0,1,5] west_up";
                            case "house_17" -> "[12,1,6] east_up";
                            case "house_29" -> "[0,1,3] west_up";
                            default -> throw new AssertionError(id);
                        }) : entry;
                        assert nbt.getString("name").equals("villages_unbound:houses");
                        assert nbt.getString("final_state").equals("minecraft:air");
                        entrances++;
                    } else assert prior.equals(nbt) : id;
                }
            }
            assert templates == 124 && changed == 16 && legacy == 49 && villagers == 8 && babies == 1 && entrances == 3;
            System.out.println("Villages Unbound 1.0.2 PASS: 124 templates, 16 repaired, 49 legacy links, "
                    + "8 villagers, 1 baby, 3 entrances, 22 available jungle houses, overrides preserved");
        }
    }
}
