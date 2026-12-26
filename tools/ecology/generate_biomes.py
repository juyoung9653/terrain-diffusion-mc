"""Generate opt-in ecological biomes from Minecraft 1.21.1 resources."""
import argparse
import copy
import json
from graphlib import TopologicalSorter
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
SPECS = {
    "temperate_forest": ("forest", "forest", .7),
    "temperate_woodland": ("forest", "forest", .7),
    "temperate_grassland": ("forest", "plains", .7),
    "boreal_forest": ("taiga", "taiga", .2),
    "boreal_woodland": ("taiga", "taiga", .2),
    "cold_grassland": ("taiga", "plains", .2),
    "dry_woodland": ("savanna", "savanna", 1.2),
    "dry_grassland": ("savanna", "savanna", 1.2),
    "tropical_forest": ("jungle", "jungle", .95),
    "tropical_woodland": ("jungle", "jungle", .95),
    "desert": ("desert", "desert", 2.),
    "snowy_boreal_forest": ("snowy_taiga", "snowy_taiga", -.5),
    "temperate_rainforest": ("forest", "forest", .7),
    "montane_forest": ("taiga", "taiga", .2),
    "steppe": ("plains", "plains", .7),
    "snowy_boreal_woodland": ("snowy_taiga", "snowy_taiga", -.5),
    "snowy_tundra": ("snowy_plains", "snowy_plains", -.5),
    "alpine_tundra": ("snowy_plains", "snowy_slopes", -.5),
    "glacial_highlands": ("snowy_plains", "frozen_peaks", -.7),
    # Wetland identities remain separate from their continuous placement fields.
    # These source biomes contribute only safe native ecological resources; TD's
    # own features decide the final soil, canopy, and water-margin placement.
    "reed_marsh": ("swamp", "swamp", .8),
    "freshwater_swamp": ("swamp", "swamp", .8),
    "mangrove_swamp": ("mangrove_swamp", "mangrove_swamp", .9),
    "riparian_forest": ("forest", "forest", .7),
}

# A source biome's structure tags express that source's native distribution, not
# the distribution of a TD ecological derivative.  Structure eligibility is
# owned by TD's world-local compatibility policy, so do not widen it merely by
# cloning wetland resources.
WETLAND_BIOMES = frozenset(("reed_marsh", "freshwater_swamp", "mangrove_swamp",
                            "riparian_forest"))
WETLAND_IDS = frozenset(f"terrain-diffusion-mc:ecology/{name}" for name in WETLAND_BIOMES)

# Grass and tintable leaves. Keep conifer needles, the sky and open water on
# their own game palettes. Biome blending interpolates these muted local tints.
VEGETATION_COLORS = {
    "temperate_forest":       (0x83A957, 0x6B9847),
    "temperate_woodland":     (0x90AD59, 0x779C47),
    # Keep the narrow grassland between dry and temperate woodland on their
    # colour gradient, even in distant terrain that only uses biome constants.
    "temperate_grassland":    (0x98AD55, 0x7C9842),
    "boreal_forest":          (0x759866, 0x598459),
    "boreal_woodland":        (0x839F6D, 0x668E5B),
    "cold_grassland":         (0x92A77B, 0x719364),
    "dry_woodland":           (0xA6AC50, 0x81933E),
    "dry_grassland":          (0xBDB458, 0x919747),
    "tropical_forest":        (0x71AA46, 0x509432),
    "tropical_woodland":      (0x90B14A, 0x6C9F39),
    "desert":                 (0xBEB66D, 0x969C50),
    "snowy_boreal_forest":    (0x799571, 0x608467),
    "temperate_rainforest":   (0x669C5B, 0x48864B),
    "montane_forest":         (0x7CA265, 0x638F55),
    "steppe":                 (0xAAA45F, 0x8D964E),
    "snowy_boreal_woodland":  (0x889F78, 0x6A8E65),
    "snowy_tundra":           (0x99A17C, 0x788D68),
    "alpine_tundra":          (0x8E9C73, 0x728961),
    "glacial_highlands":      (0x92A18C, 0x7B907C),
    "reed_marsh":             (0x94A74B, 0x779640),
    "freshwater_swamp":       (0x7B944A, 0x587F3D),
    "mangrove_swamp":         (0x759443, 0x518239),
    "riparian_forest":        (0x74AA54, 0x549440),
}

VEGETAL_FEATURES = [
    "minecraft:glow_lichen",
    "terrain-diffusion-mc:eco_trees",
    "terrain-diffusion-mc:eco_groundcover",
    "terrain-diffusion-mc:eco_wetland_groundcover",
]

CANOPY_FLOOR_FEATURES = {
    "patch_grass_badlands", "patch_grass_forest", "patch_grass_jungle",
    "patch_grass_plain", "patch_grass_savanna", "patch_grass_taiga_2",
    "patch_large_fern", "patch_tall_grass", "patch_tall_grass_2",
}

# Vanilla placed features to restore when Greeneries replaces eco_groundcover.
# A source biome supplies terrain and tags, not a complete plant community.
# Keep each tuple in decoration order, including where two habitats share a patch.
# patch_grass_badlands is the single-attempt short grass variant, not a dry species.
FOREST_MUSHROOMS = ("brown_mushroom_normal", "red_mushroom_normal")
HUMID_MUSHROOMS = ("brown_mushroom_taiga", "red_mushroom_taiga")
NATIVE_GROUNDCOVER = {
    "temperate_forest": ("forest_flowers", "flower_default", "patch_grass_forest", *FOREST_MUSHROOMS),
    "temperate_woodland": ("forest_flowers", "flower_default", "patch_grass_forest",
                           *FOREST_MUSHROOMS, "patch_pumpkin"),
    "temperate_grassland": ("patch_tall_grass_2", "flower_plains", "patch_grass_plain", "patch_pumpkin"),
    "boreal_forest": ("patch_large_fern", "flower_default", "patch_grass_taiga_2",
                      *HUMID_MUSHROOMS, "patch_berry_common"),
    "boreal_woodland": ("patch_large_fern", "flower_default", "patch_grass_taiga_2",
                        *FOREST_MUSHROOMS, "patch_berry_common"),
    "cold_grassland": ("flower_default", "patch_grass_badlands"),
    "dry_woodland": ("patch_tall_grass", "flower_warm", "patch_grass_savanna", "patch_dead_bush_2"),
    "dry_grassland": ("patch_tall_grass", "flower_default", "patch_grass_savanna", "patch_dead_bush_2"),
    "tropical_forest": ("bamboo_light", "flower_warm", "patch_grass_jungle",
                        *FOREST_MUSHROOMS, "patch_sugar_cane", "vines", "patch_melon"),
    "tropical_woodland": ("patch_tall_grass", "flower_warm", "patch_grass_savanna", "patch_melon_sparse"),
    "desert": ("patch_dead_bush_2", "patch_cactus_desert"),
    "snowy_boreal_forest": ("patch_grass_taiga_2", *HUMID_MUSHROOMS, "patch_berry_rare"),
    "temperate_rainforest": ("patch_large_fern", "forest_flowers", "patch_grass_forest", *HUMID_MUSHROOMS),
    "montane_forest": ("patch_large_fern", "flower_default", "patch_grass_taiga_2",
                       *HUMID_MUSHROOMS, "patch_berry_common"),
    "steppe": ("flower_default", "patch_grass_plain"),
    "snowy_boreal_woodland": ("patch_grass_taiga_2", *FOREST_MUSHROOMS, "patch_berry_rare"),
    "snowy_tundra": ("patch_grass_badlands",),
    "alpine_tundra": ("patch_grass_badlands",),
    "glacial_highlands": (),
    # TD's separate wetland pass owns reeds and lily pads at actual water margins.
    "reed_marsh": ("patch_grass_normal",),
    "freshwater_swamp": ("flower_swamp", "patch_grass_normal", *FOREST_MUSHROOMS),
    "mangrove_swamp": ("patch_grass_normal",),
    "riparian_forest": ("patch_large_fern", "patch_grass_forest", *FOREST_MUSHROOMS),
}

# Keep previously shipped registry keys available to old saves and datapacks,
# without adding these placements to any new biome's generation settings.
LEGACY_NATIVE_PLACEMENTS = ("patch_sugar_cane_desert",)


def write_groundcover_resources(output):
    resources = {
        "configured_feature/eco_groundcover.json": {
            "type": "terrain-diffusion-mc:eco_groundcover",
            "config": {},
        },
        "placed_feature/eco_groundcover.json": {
            "feature": "terrain-diffusion-mc:eco_groundcover",
            "placement": [],
        },
        "configured_feature/eco_wetland_groundcover.json": {
            "type": "terrain-diffusion-mc:eco_wetland_groundcover",
            "config": {},
        },
        "placed_feature/eco_wetland_groundcover.json": {
            "feature": "terrain-diffusion-mc:eco_wetland_groundcover",
            "placement": [],
        },
    }
    for relative, body in resources.items():
        path = output / "data/terrain-diffusion-mc/worldgen" / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(body, indent=2) + "\n", encoding="utf-8")


def generate(vanilla, output, neoforge_output=None):
    with ZipFile(vanilla) as jar:
        resources = {n: json.loads(jar.read(n)) for n in jar.namelist()
                     if n.startswith("data/minecraft/") and n.endswith(".json")
                     and ("/worldgen/" in n or "/tags/worldgen/biome/" in n)}
    cache = {}

    def tree_reference(value, visiting=frozenset()):
        if isinstance(value, dict):
            return value.get("type") == "minecraft:tree" or any(tree_reference(v, visiting) for v in value.values())
        if isinstance(value, list):
            return any(tree_reference(v, visiting) for v in value)
        if not isinstance(value, str) or not value.startswith("minecraft:"):
            return False
        if value in cache:
            return cache[value]
        if value in visiting:
            return False
        result = False
        for kind in ("configured_feature", "placed_feature"):
            path = f"data/minecraft/worldgen/{kind}/{value.split(':', 1)[1]}.json"
            if path in resources:
                result |= tree_reference(resources[path], visiting | {value})
        cache[value] = result
        return result

    if neoforge_output is not None:
        write_native_groundcover(neoforge_output, resources, tree_reference)
    report = {}
    names = {}
    for name, (source, tag_source, temperature) in SPECS.items():
        biome = copy.deepcopy(resources[f"data/minecraft/worldgen/biome/{source}.json"])
        removed = []
        for index, features in enumerate(biome["features"]):
            removed += [f for f in features if tree_reference(f)]
            biome["features"][index] = [f for f in features if not tree_reference(f)]
        biome["features"][2].append("terrain-diffusion-mc:eco_surface")
        biome["features"][9] = list(VEGETAL_FEATURES)
        biome["temperature"] = temperature
        biome["downfall"] = .65
        biome["has_precipitation"] = name != "desert"
        grass, leaves = VEGETATION_COLORS[name]
        biome["effects"].update(grass_color=grass, foliage_color=leaves,
                                water_color=4159204, water_fog_color=329011,
                                sky_color=7907327, fog_color=12638463)
        biome["effects"].pop("grass_color_modifier", None)
        path = output / f"data/terrain-diffusion-mc/worldgen/biome/ecology/{name}.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(biome, indent=2) + "\n", encoding="utf-8")
        report[name] = {"source": source, "removedTreePlacements": removed}
        names[f"terrain-diffusion-mc:ecology/{name}"] = "minecraft:" + tag_source

    # Inherit direct vanilla tag memberships; nested tags then inherit these automatically.
    for path, body in resources.items():
        if "/tags/worldgen/biome/" not in path:
            continue
        direct = {v if isinstance(v, str) else v.get("id") for v in body.get("values", [])}
        structure_tag = "/tags/worldgen/biome/has_structure/" in path
        stronghold_bias = path.endswith("/stronghold_biased_to.json")
        additions = [name for name, base in names.items()
                     if base in direct and not (name in WETLAND_IDS
                                                and (structure_tag or stronghold_bias))]
        target = output / path
        old = json.loads(target.read_text(encoding="utf-8")) if target.exists() else {"replace": False, "values": []}
        values = old["values"]
        if structure_tag or stronghold_bias:
            # Remove resources emitted by an earlier generator version as well.
            old["values"] = [value for value in values
                             if (value if isinstance(value, str) else value.get("id")) not in WETLAND_IDS]
        changed = old["values"] != values
        if not additions and not changed:
            continue
        existing = {v if isinstance(v, str) else v.get("id") for v in old["values"]}
        old["values"].extend(value for value in additions if value not in existing)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(old, indent=2) + "\n", encoding="utf-8")
    write_groundcover_resources(output)
    if neoforge_output is not None:
        write_village_compat_pack(output, neoforge_output)
        write_native_biome_tags(neoforge_output)
        write_json(neoforge_output / "data/terrain-diffusion-mc/tags/worldgen/biome/ecology.json",
                   {"replace": False, "values": list(names)})
    return report


def write_village_compat_pack(common_output, neoforge_output):
    """Preserve TD village eligibility when later packs replace vanilla biome tags."""
    pack = neoforge_output / "compat/td_village_biomes"
    write_json(pack / "pack.mcmeta", {"pack": {
        "pack_format": 48,
        "description": "Restore Terrain Diffusion village biomes after Towns and Towers",
    }})
    for kind in ("plains", "desert", "savanna", "snowy", "taiga"):
        tag = common_output / f"data/minecraft/tags/worldgen/biome/has_structure/village_{kind}.json"
        if not tag.exists():
            continue
        biomes = [value for value in json.loads(tag.read_text(encoding="utf-8"))["values"]
                  if isinstance(value, str) and value.startswith("terrain-diffusion-mc:")]
        write_json(pack / f"data/minecraft/tags/worldgen/biome/has_structure/village_{kind}.json", {
            "replace": False,
            "values": biomes,
        })


def write_native_groundcover(output, resources, tree_reference):
    """Use original providers and placements when Greeneries supplies its overrides.

    Distinct placed-feature holders avoid ordering cycles with vanilla biomes:
    NeoForge appends modifiers after the biome's existing features. Configured
    features stay native registry references, including datapack overrides.
    """
    if NATIVE_GROUNDCOVER.keys() != SPECS.keys():
        raise ValueError("Every TD biome needs an explicit Greeneries plant list")
    order = TopologicalSorter()
    for path in LEGACY_NATIVE_PLACEMENTS:
        order.add(path)
    for name, paths in NATIVE_GROUNDCOVER.items():
        if len(set(paths)) != len(paths):
            raise ValueError(f"Duplicate plant patch in {name}")
        for i, path in enumerate(paths):
            order.add(path, *paths[:i])
    # Resolve the complete graph before overwriting any resources.
    copies = {}
    for path in order.static_order():
        if tree_reference("minecraft:" + path):
            raise ValueError(f"Tree in groundcover: {path}")
        placed = copy.deepcopy(resources[f"data/minecraft/worldgen/placed_feature/{path}.json"])
        if path in CANOPY_FLOOR_FEATURES:
            for placement in placed["placement"]:
                if placement["type"] == "minecraft:heightmap":
                    placement["heightmap"] = "MOTION_BLOCKING_NO_LEAVES"
        copies[path] = placed
    for path, placed in copies.items():
        write_json(output / f"data/terrain-diffusion-mc/worldgen/placed_feature/greeneries_native/{path}.json", placed)
    conditions = [{"type": "neoforge:mod_loaded", "modid": "greeneries"}]
    modifier = output / "data/terrain-diffusion-mc/neoforge/biome_modifier"
    for name, paths in NATIVE_GROUNDCOVER.items():
        # An explicit empty list also overwrites a previous generation's lush palette.
        write_json(modifier / f"greeneries_native/{name}.json", {
            "neoforge:conditions": conditions,
            "type": "terrain-diffusion-mc:greeneries_native_vegetation",
            "biomes": "terrain-diffusion-mc:ecology/" + name,
            "features": ["terrain-diffusion-mc:greeneries_native/" + path for path in paths],
        })
    write_json(modifier / "greeneries_native/remove_climate_groundcover.json", {
        "neoforge:conditions": conditions,
        "type": "neoforge:remove_features",
        "biomes": "#terrain-diffusion-mc:ecology",
        "features": "terrain-diffusion-mc:eco_groundcover",
        "steps": "vegetal_decoration",
    })


def write_native_biome_tags(output):
    # Greeneries' own tags decide common/rare species; TD does not assign species.
    tags = {"is_cold/overworld": [], "is_hot/overworld": [],
            "is_temperate/overworld": [], "is_plains": []}
    for name, (source, tag_source, _) in SPECS.items():
        climate = "cold" if source in ("taiga", "snowy_taiga", "snowy_plains") else (
            "hot" if source in ("savanna", "jungle", "desert", "mangrove_swamp") else "temperate")
        biome = "terrain-diffusion-mc:ecology/" + name
        tags[f"is_{climate}/overworld"].append(biome)
        if tag_source == "plains":
            tags["is_plains"].append(biome)
    for tag, values in tags.items():
        write_json(output / f"data/c/tags/worldgen/biome/{tag}.json", {"replace": False, "values": values})


def write_json(path, body):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(body, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--vanilla", required=True, type=Path)
    parser.add_argument("--output", type=Path, default=ROOT / "common/src/main/resources")
    parser.add_argument("--neoforge-output", type=Path,
                        help="also write Greeneries compatibility resources to this resource root")
    args = parser.parse_args()
    print(json.dumps(generate(args.vanilla, args.output, args.neoforge_output), indent=2))


if __name__ == "__main__":
    main()
