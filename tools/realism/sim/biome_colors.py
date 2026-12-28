"""Read the mod's biome tints in the order emitted by EcologyClassifier."""
import json
from pathlib import Path
import re


BIOMES = (Path(__file__).resolve().parents[3] /
          "common/src/main/resources/data/terrain-diffusion-mc/worldgen/biome/ecology")


def colors(biome_names: list[str]) -> list[dict]:
    """Reserve zero for unknown terrain. Only filenames from the resource directory are opened."""
    resources = {p.stem: p for p in BIOMES.glob("*.json")
                 if re.fullmatch(r"[a-z][a-z0-9_]*", p.stem) and not p.is_symlink() and p.is_file()}
    result = [{}]
    for name in biome_names:
        tint = {}
        result.append(tint)
        if not isinstance(name, str) or name not in resources:
            continue
        effects = json.loads(resources[name].read_bytes()).get("effects")
        if not isinstance(effects, dict):
            continue
        for key in ("grass", "foliage", "water"):
            value = effects.get(key + "_color")
            if type(value) is int and 0 <= value <= 0xffffff:
                tint[key] = list(value.to_bytes(3, "big"))
    return result
