"""Select production inputs that can affect river generation or its block checks.

New inputs count by default. Omit reviewed above-water plants and presentation.
Mixed writers (wetland trees, bank support, common surfaces) stay whole.
"""
from __future__ import annotations

from functools import cache
import gzip
import hashlib
import json
from pathlib import Path
import re
import runpy
import zlib

from build_evidence import production_files, sha256


_PACKAGE = "com/github/xandergos/terraindiffusionmc/"
_TD = "terrain-diffusion-mc"
_LAND_MIXINS = {
    "GreeneriesPlacedFeatureMixin", "GreeneriesSimpleBlockFeatureMixin", "NativePlantColumnFeatureMixin",
    "LushVegetationFeatureMixin", "LushMushroomScatterFeatureMixin",
}
_DISPLAY_AND_SEARCH = {
    "world/ExplorerWorldBiomes", "StructurePlacementClientMod",
    "client/StructurePlacementSettingsScreen", "client/VillageDistributionSettingsScreen",
    "mixin/client/CreateWorldScreenWorldTabMixin", "mixin/client/MinecraftShutdownMixin",
    "world/FastLocateCommand", "world/FastLocateSearch", "world/AsyncStructureLocate",
    "world/NaturalLocateSurvey", "mixin/ChunkGeneratorLocateMixin", "mixin/ChunkPacketFailureCaptureMixin",
    "compat/preview/WorldPreviewScheduler", "compat/preview/WorldPreviewMixinPlugin",
    "mixin/WorldPreviewWorkManagerMixin", "mixin/WorldPreviewWorkBatchMixin",
    "compat/memory/VoxyMemoryMixinPlugin", "compat/memory/VoxyMemoryBudget",
    "mixin/memory/VoxyWorldEngineMemoryMixin", "mixin/memory/VoxyWorldSectionMemoryMixin",
}
# The wetland groundcover pass reads water depth but places reeds and lily pads
# only in dry air. Submerged plants and the tree root footprint stay in scope.
_LAND_CLASSES = {
    "world/ecology/EcoGroundcoverFeature", "world/ecology/PlantHabitat",
    "world/ecology/NativePlantHabitat", "world/ecology/Understory",
    "world/ecology/EcoWetlandGroundcoverFeature", "world/ecology/ShorePlantPolicy",
    "world/ecology/GreeneriesSoilPolicy", "compat/greeneries/ShorePlantPlacementGuard",
    "compat/greeneries/GreeneriesNativePatchScope",
    "compat/greeneries/GreeneriesNativeVegetationModifier",
    "compat/greeneries/GreeneriesPlacementGuard",
    "compat/lush/LushCompatibility", "compat/lush/LushEcologyVegetationModifier",
    "compat/lush/LushVegetationMixinPlugin", "compat/lush/LushVegetationPlacementScope",
    *("mixin/" + name for name in _LAND_MIXINS),
}
# Reconsider even a reviewed class if it introduces explicit fluid, bed or
# underwater block states. Soil checks such as support.is(Blocks.SAND) are reads.
_WATER_STATE = re.compile(
    rb"Blocks\.(?:WATER|SEAGRASS|TALL_SEAGRASS|KELP|KELP_PLANT|SEA_PICKLE)\b"
    rb"|Blocks\.(?:SAND|GRAVEL|CLAY|MUD|DIRT|STONE|AIR)\.defaultBlockState\("
    rb"|Fluids\.WATER\.(?:getSource|getFlowing|defaultFluidState)\b|WATERLOGGED\b")

# Reviewed registry IDs, independent of the current biome generator. In particular,
# a new water feature in a Greeneries modifier must not inherit an exemption.
_PATCHES = """
    bamboo_light brown_mushroom_normal brown_mushroom_taiga flower_default flower_plains
    flower_swamp flower_warm forest_flowers patch_berry_common patch_berry_rare
    patch_cactus_desert patch_dead_bush_2 patch_grass_badlands patch_grass_forest
    patch_grass_jungle patch_grass_normal patch_grass_plain patch_grass_savanna
    patch_grass_taiga_2 patch_large_fern patch_melon patch_melon_sparse patch_pumpkin
    patch_sugar_cane patch_sugar_cane_desert patch_tall_grass patch_tall_grass_2
    red_mushroom_normal red_mushroom_taiga vines
""".split()
_LAND_FEATURES = {
    *("minecraft:" + name for name in _PATCHES),
    *(_TD + ":greeneries_native/" + name for name in _PATCHES),
    *("#" + _TD + ":ecology_habitats/" + name for name in
      ("grapes", "taiga_grapes", "wild_flax", "wild_tomatoes")),
    _TD + ":eco_groundcover", _TD + ":eco_wetland_groundcover", _TD + ":lush_ecology_vegetation",
    "#" + _TD + ":lush_ecology_vegetation", "lush:lush_vegetation",
    "vinery:red_grape_bush_chance", "vinery:white_grape_bush_chance",
    "vinery:taiga_red_grape_bush_chance", "vinery:taiga_white_grape_bush_chance",
    "supplementaries:wild_flax", "farmersdelight:patch_wild_tomatoes",
}
_LAND_CONFIGURED = {
    *("minecraft:" + name for name in """
        bamboo_no_podzol flower_default flower_plain flower_swamp forest_flowers
        patch_berry_bush patch_brown_mushroom patch_cactus patch_dead_bush patch_grass
        patch_grass_jungle patch_large_fern patch_melon patch_pumpkin patch_red_mushroom
        patch_sugar_cane patch_taiga_grass patch_tall_grass vines
    """.split()),
    *("greeneries:patch_" + name for name in ("blue_grass", "common_bent_grass",
      "common_bent_grass_small", "red_fescue", "red_fescue_small", "royal_fern")),
    _TD + ":eco_groundcover", _TD + ":eco_wetland_groundcover", "lush:lush_vegetation",
}


def _land_feature(value):
    return isinstance(value, str) and value in _LAND_FEATURES


def _river_json(name, data):
    """Project mixed biome and registration files, preserving order and stage indices."""
    if name.endswith(".mixins.json") and data.get("package") == _PACKAGE.rstrip("/").replace("/", ".") + ".mixin":
        if isinstance(data.get("mixins"), list):
            data["mixins"] = [m for m in data["mixins"] if not isinstance(m, str) or m not in _LAND_MIXINS]
    elif name.startswith("worldgen/biome/"):
        data.pop("effects", None)  # visual and sound effects, including water tint
        data.pop("spawners", None)
        data.pop("spawn_costs", None)
        stages = data.get("features")
        if isinstance(stages, list):
            data["features"] = [[f for f in stage if not _land_feature(f)]
                                if isinstance(stage, list) else stage for stage in stages]
    elif name.startswith("neoforge/biome_modifier/") and data.get("type") in (
            "neoforge:remove_features", "neoforge:add_features",
            _TD + ":greeneries_native_vegetation", _TD + ":lush_ecology_vegetation"):
        features = data.get("features")
        if _land_feature(features) or isinstance(features, list) and all(map(_land_feature, features)):
            return None
    elif name.startswith("tags/worldgen/placed_feature/"):
        values = data.get("values")
        if isinstance(values, list) and values and all(
                _land_feature(v.get("id") if isinstance(v, dict) else v) for v in values):
            return None
    elif name.startswith("worldgen/placed_feature/"):
        feature = data.get("feature")
        if isinstance(feature, str) and feature in _LAND_CONFIGURED:
            return None
    elif name.startswith("worldgen/configured_feature/") and data.get("type") in (
            _TD + ":eco_groundcover", _TD + ":eco_wetland_groundcover"):
        return None
    return data


@cache
def _nbt_reader():
    return runpy.run_path(str(Path(__file__).parent / "river_planner/prepare-playtest.py"))["nbt_fields"]


_DECOR_BLOCKS = {"minecraft:" + block for block in """
    air jigsaw structure_void terracotta cut_sandstone torch wall_torch lantern snow
    oak_fence spruce_fence acacia_fence stripped_oak_wood spruce_trapdoor spruce_planks
    cobblestone cobblestone_stairs cobblestone_wall campfire hay_block
""".split()}


def _village_decoration(path: Path) -> bool:
    # A dry house may still change foundations or approach roads. Only check
    # entity markers and standalone decorations, never houses, streets or wells.
    if path.parent.name not in ("villagers", "animals") and not re.fullmatch(
            r"iron_golem|camel_spawn|[a-z]+_(?:lamp(?:_post)?|decoration)_[0-9]+", path.stem):
        return False
    try:
        fields = _nbt_reader()(gzip.decompress(path.read_bytes()))
    except (ValueError, OSError, EOFError, zlib.error):
        return False
    if ("palette", "0", "Name") not in fields or ("palettes",) in fields:
        return False
    for key, (_, _, _, value) in fields.items():
        if not key:
            continue
        if key[-1] in ("Name", "final_state"):
            if (not isinstance(value, str) or value.partition("[")[0] not in _DECOR_BLOCKS
                    or "waterlogged=true" in value):
                return False
        if key[-1] == "waterlogged" and value != "false" or key[-1] == "pool" and value != "minecraft:empty":
            return False
    return True


def _digest(path: Path, relative: str) -> str | None:
    if path.suffix == ".md" or path.name.lower().endswith("license.txt"):
        return None
    java = relative.partition("/java/" + _PACKAGE)[2]
    if java.endswith(".java") and java[:-5] in _LAND_CLASSES:
        raw = path.read_bytes()
        return hashlib.sha256(raw).hexdigest() if _WATER_STATE.search(raw) else None
    # WorldScaleSettingsScreen constructs the actual world dimensions.
    if (java.removesuffix(".java") in _DISPLAY_AND_SEARCH
            or java.startswith(("explorer/", "client/render/", "client/renderer/"))):
        return None
    resource = relative.partition("/resources/")[2]
    if (resource.startswith("assets/") and path.suffix != ".onnx"
            or resource == "data/c/worldgen/biome_colors.json"
            or resource.startswith("compat/td_naturalist_habitats/data/naturalist/tags/worldgen/biome/")):
        return None
    data_path = resource.removeprefix(f"data/{_TD}/")
    if data_path.startswith("structure/basic_village/") and path.suffix == ".nbt" and _village_decoration(path):
        return None
    if path.name == "pack.mcmeta":
        try:
            metadata = json.loads(path.read_bytes())
            if isinstance(metadata, dict) and isinstance(metadata.get("pack"), dict):
                metadata["pack"].pop("description", None)
                return hashlib.sha256(json.dumps(metadata, sort_keys=True).encode()).hexdigest()
        except ValueError:
            pass
    if data_path in ("tags/block/greeneries_barren_soils.json", "tags/block/greeneries_grass_soils.json",
                     "tags/block/greeneries_ordinary_soils.json"):
        return None
    if path.suffix == ".json" and (resource.endswith(".mixins.json") or resource.startswith(
            (f"data/{_TD}/", "data/greeneries/worldgen/placed_feature/"))):
        raw = path.read_bytes()
        try:
            data = json.loads(raw)
        except (ValueError, UnicodeError):
            return hashlib.sha256(raw).hexdigest()
        if isinstance(data, dict):
            projected = _river_json(data_path.removeprefix("data/greeneries/"), data)
            if projected is None:
                return None
            raw = json.dumps(projected, sort_keys=True, separators=(",", ":")).encode()
        return hashlib.sha256(raw).hexdigest()
    return sha256(path)


def river_inputs(root: Path) -> dict[str, str]:
    """Use the same NeoForge production trees as build_evidence.source_fingerprint."""
    result = {}
    for path in production_files(root):
        key = path.relative_to(root).as_posix()
        digest = _digest(path, key)
        if digest is not None:
            result[key] = digest
    return result
