"""Extract the paired, saved FULL-chunk surfaces for the interactive preview.

Run: python -X utf8 -B tools/realism/preview/blocks.py
All dense arrays are x + 144*z from (x0,z0). Block Y is the bottom of the voxel.
Logs and leaves are flat triples (column index, absolute block Y, global palette index).
"""
from __future__ import annotations

import argparse
from functools import cached_property
import gzip
import json
from pathlib import Path
import struct
import sys
import tempfile
import time
import zlib

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))
from tools.biome_iteration.measure import SavedWorld
from tools.ecology.compare_saved_vegetation import AIR, Chunk, nbt_fields, packed_values
from tools.realism.evidence.independent import compare_inputs
from tools.realism.evidence.lake_extent import closed, digest, require
from tools.realism.evidence.scan import tops, window

EVIDENCE = ROOT / "build/realism/independent"
SITES = {"winter": "terralith:wintry_forest", "basin": "terralith:cloud_forest", "peaks": "", "coast": ""}
SIZE = 144
TREE_HEIGHT = 45
INVISIBLE = AIR | {"minecraft:light", "minecraft:barrier", "minecraft:structure_void"}


class SavedSection:
    """Same block/biome interface as Chunk; unpack only the sections reached by tops()."""

    def __init__(self, raw, fields, prefix):
        self.raw = raw
        self.blocks, self.snow, self.half = [], [], []
        states = prefix + ("block_states", "palette")
        while (key := states + (str(len(self.blocks)), "Name")) in fields:
            name = fields[key][3]
            props = key[:-1] + ("Properties",)
            layers = 0
            if name in ("minecraft:snow", "snowrealmagic:snowy_plant"):
                layers = int(fields[props + ("layers",)][3])
                require(1 <= layers <= 8, "Bad saved snow layers")
            self.blocks.append(name)
            self.snow.append(layers)
            self.half.append(int(name.endswith("_slab") and fields.get(props + ("type",), (None,))[-1] == "bottom"))
        self.biomes = []
        while (key := prefix + ("biomes", "palette", str(len(self.biomes)))) in fields:
            self.biomes.append(fields[key][3])
        self.block_data = fields.get(prefix + ("block_states", "data"))
        self.biome_data = fields.get(prefix + ("biomes", "data"))

    @cached_property
    def block_values(self):
        return packed_values(self.raw, self.block_data, len(self.blocks), 4096, 4)

    @cached_property
    def biome_values(self):
        return packed_values(self.raw, self.biome_data, len(self.biomes), 64, 1)


def read_chunk(reader, cx, cz):
    data = reader._region(cx >> 5, cz >> 5)
    require(len(data) >= 8192, f"Missing region for {cx},{cz}")
    entry = struct.unpack_from(">I", data, 4 * ((cx & 31) + (cz & 31) * 32))[0]
    start, capacity = (entry >> 8) << 12, (entry & 255) << 12
    require(start >= 8192 and capacity and start + capacity <= len(data), f"Bad allocation at {cx},{cz}")
    size, codec = struct.unpack_from(">IB", data, start)
    require(1 < size <= capacity - 4 and codec in (1, 2, 3), f"Invalid chunk at {cx},{cz}")
    payload = data[start + 5:start + 4 + size]
    raw = gzip.decompress(payload) if codec == 1 else zlib.decompress(payload) if codec == 2 else payload
    fields = nbt_fields(raw)
    require(fields[("Status",)][3] == "minecraft:full" and
            (fields[("xPos",)][3], fields[("zPos",)][3]) == (cx, cz), f"Expected FULL at {cx},{cz}")
    sections = {}
    for key, value in fields.items():
        if len(key) == 3 and key[0] == "sections" and key[-1] == "Y":
            section = SavedSection(raw, fields, key[:2])
            if section.blocks:
                require(section.biomes and value[3] not in sections, f"Incomplete section at {cx},{cz}")
                sections[value[3]] = section
    return Chunk(sections)


def extract(reader, site, palette, previous):
    result = {name: [0] * SIZE**2 for name in
              ("ground", "material", "top", "visible", "snow", "groundSnow", "half", "canopy", "trunk")}
    leaves, logs = [], []
    result.update(leaves=leaves, logs=logs)
    for cx, cz in sorted(window(site, 4)):
        chunk = read_chunk(reader, cx, cz)
        surface = tops(chunk)
        require(len(surface) == 256, f"Unclassified terrain at {cx},{cz}")
        offset = (cx * 16 - site["x0"]) + SIZE * (cz * 16 - site["z0"])
        indices = [offset + (col & 15) + SIZE * (col >> 4) for col in range(256)]
        for col, (y, name) in surface.items():
            i = indices[col]
            result["ground"][i] = result["top"][i] = y
            result["material"][i] = result["visible"][i] = palette.setdefault(name, len(palette))
            ground = chunk.sections[y >> 4]
            result["half"][i] = ground.half[ground.block_values[(y & 15) * 256 + col]]
            if previous and site["forest"]:
                site["mask"][i] = int(chunk.biome(col & 15, y, col >> 4) == site["forest"])
        bottom = min(y for y, _ in surface.values())
        for sy, section in sorted(chunk.sections.items()):
            base = sy * 16
            if base + 15 <= bottom or all(n in INVISIBLE for n in section.blocks):
                continue
            ids = [None if name in INVISIBLE else palette.setdefault(name, len(palette))
                   for name in section.blocks]
            kinds = [1 if name.endswith("_leaves") else 2 if name.endswith(("_log", "_wood")) else 0
                     for name in section.blocks]
            values = section.block_values
            for col, i in enumerate(indices):
                y0 = result["ground"][i]
                for dy in range(max(0, y0 + 1 - base), 16):
                    b = values[dy * 256 + col]
                    if ids[b] is None:
                        continue
                    y = base + dy
                    result["top"][i], result["visible"][i] = y, ids[b]
                    result["snow"][i] = section.snow[b]
                    if y == y0 + 1:
                        result["groundSnow"][i] = section.snow[b]
                    if kinds[b] and y <= y0 + TREE_HEIGHT:
                        target, flags = (leaves, "canopy") if kinds[b] == 1 else (logs, "trunk")
                        target.extend((i, y, ids[b]))
                        result[flags][i] = 1
    return result


def check_canopy(site, baseline):
    mask = site["mask"]
    for key in ("old", "new"):
        view = site[key]
        actual = {"total": sum(mask), "leaves": sum(mask[i] for i in view["leaves"][::3])}
        for flag in ("canopy", "trunk"):
            actual[flag] = sum(a & b for a, b in zip(mask, view[flag]))
        expected = {k: baseline[site["forest"]][key + "_" + k] for k in actual}
        require(actual == expected, f'{site["forest"]} {key}: observed {actual}, expected {expected}')
        view["forestCounts"] = actual


def generate(old, new, reference):
    runs = {"old": old.resolve(), "new": new.resolve()}
    saves = {k: closed(run) for k, run in runs.items()}
    readers = {k: SavedWorld(world) for k, (world, _) in saves.items()}
    _, _, plan = compare_inputs(runs["old"], runs["new"])
    positions = {row["id"]: row for row in plan["explicitSites"]}
    baseline = reference.read_bytes()
    checks = json.loads(baseline)
    sites, palette = {}, {}
    for key, forest in SITES.items():
        row = positions[key]
        x, z = row["x"], row["z"]
        site = dict(x=x, z=z, x0=(x // 16 - 4) * 16, z0=(z // 16 - 4) * 16,
                    forest=forest, mask=[0] * SIZE**2)
        for tag, reader in readers.items():
            site[tag] = extract(reader, site, palette, tag == "old")
        if forest:
            check_canopy(site, checks[key])
        sites[key] = site
        print(key, site["x0"], site["z0"], sum(site["mask"]),
              [site[tag].get("forestCounts", {}).get("canopy") for tag in readers], flush=True)
    inputs = {}
    for tag, reader in readers.items():
        evidence = saves[tag][1]
        require(reader.stable() and closed(runs[tag])[1] == evidence, f"Input changed during extraction: {tag}")
        inputs[tag] = dict(run=runs[tag].name, levelSha256=evidence["levelSha256"],
                           receiptSha256=evidence["captureSha256"]["receipt.json"], regions=reader.hashes)
    require(reference.read_bytes() == baseline, "Canopy reference changed during extraction")
    return dict(schema=1, size=SIZE, treeHeight=TREE_HEIGHT, seed=str(plan["seed"]), palette=list(palette),
                sites=sites, inputs=inputs, canopySha256=digest(baseline))


def main():
    started = time.perf_counter()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--old", type=Path, default=ROOT / "build/chunk-profile/r11c-p3")
    parser.add_argument("--new", type=Path, default=ROOT / "build/chunk-profile/ind-v2-p3")
    parser.add_argument("--canopy", type=Path, default=EVIDENCE / "canopy.json")
    parser.add_argument("--output", type=Path, default=EVIDENCE / "blocks.json")
    args = parser.parse_args()
    output = args.output.resolve()
    require(output.suffix == ".json" and output != args.canopy.resolve()
            and not any(output.is_relative_to(p.resolve()) for p in (args.old, args.new)), "Invalid output path")
    data = generate(args.old, args.new, args.canopy)
    payload = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as tmp:
        tmp.write(payload)
    try:
        Path(tmp.name).replace(output)
    finally:
        Path(tmp.name).unlink(missing_ok=True)
    print(f"{len(payload):,} bytes in {time.perf_counter()-started:.3f}s: {output}")


if __name__ == "__main__":
    main()
