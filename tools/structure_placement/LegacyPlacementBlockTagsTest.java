import com.github.xandergos.terraindiffusionmc.world.structure.LegacyPlacementBlockTags;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.TagLoader;

/** Tests the installed pack and normal tag decoding without starting Minecraft. */
public final class LegacyPlacementBlockTagsTest {
    private static final String BLOCK_TAGS = "tags/block";
    private static final String LEGACY = "tags/blocks";
    private static final String REALM = "realmrpg_skeletons";
    private static final ResourceLocation CHAMBER = realm("underground_chamber_can_generate_on");
    private static final ResourceLocation DEEP_CHAMBER = realm("deep_underground_chamber_can_generate_on");
    private static final ResourceLocation EXCLUSION = realm("skeletons_cannot_generate_on");
    private static final ResourceLocation SNOW = realm("snow_skeletons_can_replace");
    private static final ResourceLocation WEB = realm("webbed_skeletons_can_replace");

    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path override = Path.of(args[1]);
        write(override, REALM, BLOCK_TAGS, CHAMBER.getPath(), "{\"values\":[\"minecraft:granite\"]}");
        write(override, REALM, BLOCK_TAGS, SNOW.getPath(), "{\"values\":[\"minecraft:powder_snow\"]}");
        write(override, REALM, LEGACY, "custom_can_generate_on", "{\"values\":[\"minecraft:cobblestone\"]}");
        write(override, REALM, LEGACY, "surface_skeletons_can_generate_on",
                "{\"replace\":true,\"values\":[\"minecraft:granite\"]}");
        write(override, "unrelated", LEGACY, "custom_can_generate_on", "{\"values\":[\"minecraft:bedrock\"]}");
        write(override, REALM, "tags/items", "custom_can_generate_on", "{\"values\":[\"minecraft:bedrock\"]}");

        try (var original = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(openJar(jar)))) {
            var baseline = load(original);
            require(List.of(CHAMBER, DEEP_CHAMBER, EXCLUSION, SNOW, WEB).stream().noneMatch(baseline::containsKey),
                    "the installed pack should reproduce all five missing block tags");
        }
        try (var recovered = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(openJar(jar))) {
            @Override
            public Map<ResourceLocation, List<Resource>> listResourceStacks(String directory,
                    Predicate<ResourceLocation> filter) {
                return LegacyPlacementBlockTags.addMissing(directory, super.listResourceStacks(directory, filter), this);
            }
        }) {
            var tags = load(recovered);
            require(Set.copyOf(tags.get(CHAMBER)).containsAll(Set.of("stone", "stone_ore_replaceables")),
                    "the shallow chamber should accept stone and its original block tag");
            require(Set.copyOf(tags.get(DEEP_CHAMBER)).containsAll(Set.of("deepslate", "deepslate_ore_replaceables")),
                    "the deep chamber should accept deepslate and its original block tag");
            require(Set.copyOf(tags.get(EXCLUSION)).equals(Set.of("bedrock")), "bedrock exclusion was lost");
            require(Set.copyOf(tags.get(SNOW)).equals(Set.of("snow")), "the snow layer should be replaceable");
            require(Set.copyOf(tags.get(WEB)).containsAll(Set.of("air", "cave_air", "cobweb")),
                    "the webbed variant should retain its original replaceable blocks");
        }
        try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(openJar(jar),
                new PathPackResources(location("override"), override)))) {
            var current = resources.listResourceStacks(BLOCK_TAGS, file -> file.getPath().endsWith(".json"));
            var tags = LegacyPlacementBlockTags.addMissing(BLOCK_TAGS, current, resources);
            for (ResourceLocation id : List.of(CHAMBER, SNOW)) {
                require(tags.get(file(BLOCK_TAGS, id)) == current.get(file(BLOCK_TAGS, id)),
                        "current tag files must take precedence over legacy files: " + id);
            }
            require(tags.containsKey(file(BLOCK_TAGS, realm("custom_can_generate_on"))),
                    "the adapter should discover new placement tags without an ID list");
            require(tags.containsKey(file(BLOCK_TAGS, EXCLUSION)), "the shared exclusion tag should be recovered");
            require(!tags.containsKey(file(BLOCK_TAGS, realm("skeletons")))
                            && !tags.containsKey(file(BLOCK_TAGS, ResourceLocation.fromNamespaceAndPath(
                                    "unrelated", "custom_can_generate_on"))),
                    "other tag purposes and namespaces must stay outside the adapter");
            var surface = realm("surface_skeletons_can_generate_on");
            require(tags.get(file(BLOCK_TAGS, surface)).stream().map(Resource::sourcePackId).toList()
                            .equals(List.of("original", "override")),
                    "the native order of legacy pack resources should be preserved");
            require(LegacyPlacementBlockTags.addMissing("tags/item", current, resources) == current,
                    "non-block registries must not be redirected");
        }
        System.out.println("LegacyPlacementBlockTagsTest passed.");
    }

    private static Map<ResourceLocation, Collection<String>> load(MultiPackResourceManager resources) {
        var loader = new TagLoader<String>(id -> Optional.of(id.getPath()), BLOCK_TAGS);
        var entries = loader.load(resources);
        for (String name : List.of("stone_ore_replaceables", "deepslate_ore_replaceables")) {
            var tag = ResourceLocation.withDefaultNamespace(name);
            entries.put(tag, List.of(new TagLoader.EntryWithSource(net.minecraft.tags.TagEntry.element(tag), "vanilla")));
        }
        return loader.build(entries);
    }

    private static PackResources openJar(Path jar) {
        return new FilePackResources.FileResourcesSupplier(jar).openPrimary(location("original"));
    }

    private static PackLocationInfo location(String id) {
        return new PackLocationInfo(id, Component.literal(id), PackSource.DEFAULT, Optional.empty());
    }

    private static ResourceLocation realm(String name) {
        return ResourceLocation.fromNamespaceAndPath(REALM, name);
    }

    private static ResourceLocation file(String directory, ResourceLocation id) {
        return id.withPath(directory + "/" + id.getPath() + ".json");
    }

    private static void write(Path pack, String namespace, String directory, String name, String contents) throws Exception {
        Path file = pack.resolve("data").resolve(namespace).resolve(directory).resolve(name + ".json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
