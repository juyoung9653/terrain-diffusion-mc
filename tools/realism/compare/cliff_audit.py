"""Inspect saved cliff faces along the fixed camera transects. No images are read.

In a 33-wide strip including the 20% line extension, take occupied-surface
drops >= 2 blocks above sea level. Test each position once, even on corners.
A side is exposed only with literal adjacent air above the neighbour surface.
A planned bed is a reference, not a claim that ore, talus, soil, snow, river
banks or structures should match. A control uses its own Y against profile 3's
counterfactual hosts. This is neither a visibility raycast nor a pass criterion.
"""
import argparse
from collections import Counter
from functools import lru_cache
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[2]))
from tools.realism.compare import profiles as p
from tools.biome_iteration.measure import AIR

HOSTS = {"minecraft:" + n for n in ("andesite", "stone", "granite", "tuff")}
SNOW = {"minecraft:" + n for n in ("snow", "snow_block", "powder_snow", "packed_ice", "blue_ice", "ice")}
NEIGHBOURS = ((1, 0), (-1, 0), (0, 1), (0, -1))


def expected_beds(seed, positions):
    src = p.ROOT / "common/src/main/java/com/github/xandergos/terraindiffusionmc"
    files = [src / "pipeline/RealisticTerrain.java", src / "pipeline/RegionalStrata.java",
             src / "world/geology/GeologyModel.java",
             src / "world/geology/RockColumn.java", HERE / "BedProbe.java"]
    hashes = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in files}
    homes = [Path(os.environ.get("JAVA_HOME", "")),
             Path(os.environ.get("APPDATA", "")) / "PrismLauncher/java/java-runtime-delta"]
    javac = next((j for home in homes if (j := shutil.which(str(home / "bin/javac")))), shutil.which("javac"))
    if not javac:
        raise RuntimeError("JDK 21 required")
    with tempfile.TemporaryDirectory(dir=HERE, prefix="td-cliff-") as temp:
        subprocess.run([javac, "--release", "21", "-encoding", "UTF-8", "-d", temp, *files], check=True)
        data = "".join(f"{x} {y} {z}\n" for x, y, z in positions)
        result = subprocess.run([Path(javac).with_name("java"), "-cp", temp, "BedProbe", str(seed)],
                                input=data, text=True, stdout=subprocess.PIPE, check=True)
    return dict(zip(positions, result.stdout.splitlines(), strict=True)), hashes


def strip(sight):
    _, points = p.line(sight)
    dx = int(abs(points[0][0] - points[-1][0]) < abs(points[0][1] - points[-1][1]))
    return {(x + n * dx, z + n * (1 - dx)) for x, z, _ in points for n in range(-16, 17)}


def sample(world, centres, height):
    """Retain voids and blocked faces in the potential slot count."""
    exposed, skipped = {}, Counter()
    for x, z in sorted(centres):
        top = height(x, z)
        sides = {(dx, dz): height(x + dx, z + dz) for dx, dz in NEIGHBOURS}
        sides = {d: y for d, y in sides.items() if top - y >= 2}
        for y in range(max(64, min(sides.values(), default=top) + 1), top + 1):
            state = world.state(x, y, z)
            adjacent = {d: world.state(x + d[0], y, z + d[1]) for d, h in sides.items() if y > h}
            air = {d for d, s in adjacent.items() if s and s[0] in AIR}
            if state is None or not air and None in adjacent.values():
                skipped["unknown"] += 1
            elif state[0] in AIR:
                skipped["void"] += 1
            elif not air:
                skipped["blocked"] += 1
            else:
                exposed[x, y, z] = (state[0], top - y, air)
    return exposed, skipped


def fraction(n, d):
    return dict(count=n, total=d, fraction=round(n / d, 5) if d else None)


def summarize(faces, skipped, expected, on_break=None):
    counts = Counter()
    materials = Counter()
    confusion = Counter()
    edges = {k: Counter() for k in ("vertical", "lateral", "chunkBorder")}
    examples = []
    for pos, (actual, depth, air) in faces.items():
        x, y, z = pos
        target = expected[pos]
        materials[actual] += 1
        confusion[target + " -> " + actual] += 1
        counts["exact"] += actual == target
        counts["host"] += actual in HOSTS
        counts["snowIce"] += actual in SNOW
        counts["ore"] += actual.endswith("_ore")
        counts["nonStone"] += target != "minecraft:stone"
        counts["nonStoneHit"] += actual == target != "minecraft:stone"
        counts["underTop"] += depth > 0
        counts["underTopHit"] += depth > 0 and actual == target
        counts["beneathCap"] += depth >= 4
        counts["beneathCapHit"] += depth >= 4 and actual == target
        if actual in HOSTS and actual != target and len(examples) < 8:
            examples.append(dict(xyz=pos, depth=depth, expected=target, saved=actual))
        # Count once, along a common outward normal. A corner may have two normals.
        for q in ((x, y + 1, z), (x + 1, y, z), (x, y, z + 1)):
            if q not in faces or not air.intersection(faces[q][2]):
                continue
            categories = ["vertical" if q[1] != y else "lateral"]
            if x // 16 != q[0] // 16 or z // 16 != q[2] // 16:
                categories.append("chunkBorder")
            peer = faces[q][0]
            kind = "same" if target == expected[q] else "contact"
            broken = kind == "same" and actual in HOSTS and peer in HOSTS and actual != peer
            if broken and on_break is not None:
                # A border is also a lateral pair. Emit only one record for both counts.
                on_break(pos, q, categories)
            for category in categories:
                edge = edges[category]
                edge[kind] += 1
                edge[kind + "Exact"] += actual == target and peer == expected[q]
                edge["hostPairs"] += actual in HOSTS and peer in HOSTS
                edge["brokenHost"] += broken
    return dict(potential=len(faces) + sum(skipped.values()), skipped=dict(skipped),
                exposedColumns=len({(x, z) for x, _, z in faces}), exposedBlocks=len(faces),
                allExposed=fraction(counts["exact"], len(faces)),
                hostOnly=fraction(counts["exact"], counts["host"]),
                nonStonePrediction=fraction(counts["nonStoneHit"], counts["nonStone"]),
                belowSurface=fraction(counts["underTopHit"], counts["underTop"]),
                depthAtLeast4=fraction(counts["beneathCapHit"], counts["beneathCap"]),
                snowIce=counts["snowIce"], ore=counts["ore"], materials=dict(materials),
                predictedToSaved=dict(confusion), conflictingHosts=examples,
                pairs={k: dict(sameUnitBothMatch=fraction(c["sameExact"], c["same"]),
                               contactBothMatch=fraction(c["contactExact"], c["contact"]),
                               hostPairs=c["hostPairs"], unexpectedHostBreaks=c["brokenHost"])
                       for k, c in edges.items()})


def audit(after, before, seed, sights):
    paths = {"after": (after, 3)}
    if before:
        paths["before"] = before, 1
    worlds = {key: p.SavedWorld(p.world_path(path, profile, seed)) for key, (path, profile) in paths.items()}
    @lru_cache(None)
    def height(world, x, z):
        return p.surface(world, x, z)[0]

    raw, positions, sites = {}, set(), {}
    for sight in sights:
        key = sight["id"]
        points = strip(sight)
        centres = {(x, z) for x, z in points if all(height(w, x + dx, z + dz) is not None
                   for w in worlds.values() for dx, dz in (*NEIGHBOURS, (0, 0)))}
        sites[key] = dict(plannedColumns=len(points), comparableColumns=len(centres))
        for side, world in worlds.items():
            raw[key, side] = sample(world, centres, lambda x, z: height(world, x, z))
            positions.update(raw[key, side][0])
    if not all(world.stable() for world in worlds.values()):
        raise ValueError("A region changed while reading. Use finished worlds only.")
    expected, hashes = expected_beds(seed, sorted(positions))
    for (key, side), rows in raw.items():
        sites[key][side] = summarize(*rows, expected)
    return dict(seed=str(seed), scale=1, metresPerBlock=30, method=__doc__, sights=sights,
                sources=hashes, regionHashes={k: w.hashes for k, w in worlds.items()}, sites=sites)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--before", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--ranges", type=Path, default=p.RANGES)
    args = parser.parse_args()
    report = audit(args.after, args.before, p.read(args.ranges / "candidate/plan.json")["seed"],
                   p.read(args.ranges / "sights.json"))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2, allow_nan=False)
    for name, site in report["sites"].items():
        for side in ("before", "after"):
            if side in site:
                s = site[side]
                print(name, side, "columns", site["comparableColumns"], "exposed", s["allExposed"],
                      "non-stone", s["nonStonePrediction"], "border", s["pairs"]["chunkBorder"])


if __name__ == "__main__":
    main()
