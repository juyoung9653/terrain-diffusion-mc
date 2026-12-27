"""Local visual review of the independent forest iteration.

An experiment needs no JAR. Only an explicit player decision bound to the
candidate build may pass the visual check. Neither file is a probe receipt.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import math
import struct
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "tools"), str(ROOT)]
from biome_review import contract, presets
from build_evidence import RELEASE_SUFFIX, assert_release_jar, input_fingerprint, production_files

BASE = Path("build/realism/independent")
PACKAGE = Path("common/src/main/java/com/github/xandergos/terraindiffusionmc")
ALLOWED = {(PACKAGE / "world/ecology" / (name + ".java")).as_posix()
           for name in ("CanopyPolicy", "EcoTreesFeature", "ForestLayers")}
TOOLS = tuple(Path(name) for name in (
    "tools/biome_review/simulation.py", "tools/realism/review.py", "tools/realism/preview",
    "tools/realism/fixtures/independent/sights.json", "tools/realism/nature/HabitatClimate.java",
    "tools/realism/evidence/independent.py", "tools/realism/evidence/scan.py",
    "tools/realism/evidence/lake_extent.py", "tools/ecology/compare_saved_vegetation.py",
    "tools/ecology/map_saved.py", "tools/biome_iteration/measure.py", "tools/realism/compare/profiles.py",
    "tools/river_planner/prepare-playtest.py"))
SITES = {"winter", "basin", "coast", "peaks"}
N = 144 * 144


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fingerprint(files):
    return hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()


def check_baseline(root, baseline, report, report_sha):
    old = baseline["files"]
    current = report["current"]
    require(baseline["kind"] == "vegetation-iteration-only-v1" and old and report["schema"] == 1
            and baseline["reportSha256"] == report_sha
            and fingerprint(old) == baseline["sourceFingerprint"] == current["sourceFingerprint"]
            and baseline["artifactSha256"] == current["artifactSha256"] and presets.is_digest(current["artifactSha256"]),
            "Saved comparison does not match the vegetation baseline")
    files = {p.relative_to(root).as_posix(): contract.digest(p) for p in production_files(root)}
    changed = sorted(k for k in files if old.get(k) != files[k])
    require(files.keys() == old.keys() and changed and set(changed) <= ALLOWED,
            "Only the independent tree rules can use this simulation review")
    require(contract.changed_biome_resource_ids(root) <= presets.CAVE_IDS,
            "Other changed biome resources need their own evidence")
    census, caves, terrain, saved = (report[k] for k in ("census", "caves", "terrain", "saved"))
    require(current["profile"] == saved["biome_profile"] == 3 and current["scale"] == 1
            and saved["natural_biomes"] is True and saved["terralith"] is False
            and census["outsidePalette"] == {} and census["fullChunks"] > 0 and terrain["matchedTiles"] > 0
            and terrain["changedHeight"] == terrain["changedRunoffTiles"] == 0,
            "Incomplete saved independent terrain or mismatched height inputs")
    require(len(caves) == len(presets.CAVE_IDS) and {row["biome"] for row in caves} == presets.CAVE_IDS
            and all(census["counts"].get(c["biome"], 0) > 0
                    and all(type(c[k]) is int for k in ("x", "y", "z", "surfaceY"))
                    and c["surfaceY"] - c["y"] >= 16
                    and c["block"] in {"minecraft:air", "minecraft:cave_air", "minecraft:water"} for c in caves),
            "The six changed cave biome IDs need open saved samples")
    return fingerprint(files), changed


def check_blocks(root, blocks, report, canopy, canopy_sha):
    require(blocks["schema"] == 1 and blocks["size"] == 144 and blocks["treeHeight"] == 45
            and blocks["canopySha256"] == canopy_sha and set(blocks["sites"]) == SITES,
            "Saved block coverage changed")
    needed = {f"r.{(s['x0'] + dx) // 512}.{(s['z0'] + dz) // 512}.mca"
              for s in blocks["sites"].values() for dx in (0, 143) for dz in (0, 143)}
    for key, version in (("old", "previous"), ("new", "current")):
        ref, source = blocks["inputs"][key], report[version]
        require(ref["run"] == source["run"] and blocks["seed"] == source["seed"]
                and ref["levelSha256"] == source["levelSha256"]
                and ref["receiptSha256"] == source["captureSha256"]["receipt.json"],
                "Saved sample does not match the comparison run")
        folder = root / "build/chunk-profile" / ref["run"]
        world = folder / "saves/chunk-profile"
        contract.checked_file(dict(path=str(folder / "receipt.json"), sha256=ref["receiptSha256"]), root)
        contract.checked_file(dict(path=str(world / "level.dat"), sha256=ref["levelSha256"]), root)
        require(ref["regions"].keys() == needed, "Missing saved regions")
        for name, sha in ref["regions"].items():
            if key == "new":
                require(report["census"]["regionDigests"][name] == sha, "Saved census changed")
            contract.checked_file(dict(path=str(world / "region" / name), sha256=sha), root)
    for name, site in blocks["sites"].items():
        require(len(site["mask"]) == N and set(site["mask"]) <= {0, 1}
                and all(len(site[tag][k]) == N for tag in ("old", "new")
                        for k in ("ground", "material", "top", "visible", "canopy", "trunk", "half", "snow", "groundSnow")),
                "Incomplete saved columns")
        if name in ("winter", "basin"):
            forest = site["forest"]
            actual = report["forests"][name]["formerForest"][forest]
            require(sum(actual.values()) == sum(site["mask"]) == canopy[name][forest]["old_total"] > 0,
                    "Missing former forest mask")
            for key in ("old", "new"):
                for field in ("canopy", "trunk"):
                    count = sum(m * n for m, n in zip(site["mask"], site[key][field]))
                    require(count == canopy[name][forest][key + "_" + field]
                            == site[key]["forestCounts"][field], "Saved forest observations changed")


def check_forest(forest, blocks, blocks_sha):
    from tools.realism.preview import forest as model
    require(forest["kind"] == "independent-forest-simulation" and forest["schema"] == 1
            and forest["seed"] == blocks["seed"] and forest["size"] == 144 and forest["ground"] == "new"
            and set(forest["sites"]) == {"winter", "basin"} and forest["blocksSha256"] == blocks_sha,
            "The forest simulation does not use these saved blocks")
    stream = io.BytesIO()
    inputs = model.prepare(stream, blocks)
    inputs["inputSha256"] = model.digest(stream.getvalue())
    inputs["rulesSha256"] = model.digest(b"".join(p.read_bytes() for p in model.rules_files()))
    require(inputs == forest["inputs"], "Tree rules or simulation inputs changed")
    counts = {}
    for key, pair in forest["sites"].items():
        site = blocks["sites"][key]
        stats = {}
        for phase in ("before", "after"):
            view = pair[phase]
            stats[phase] = view["stats"]
            for kind, field in (("leaves", "maskCanopy"), ("logs", "maskTrunk")):
                data = view[kind]
                require(data and len(data) % 3 == 0 and all(0 <= i < N for i in data[::3]),
                        "Incomplete simulated block triples")
                indices = {i for i, y in zip(data[::3], data[1::3])
                           if kind == "logs" or y > site["new"]["ground"][i]}
                require(sum(site["mask"][i] for i in indices) == view["stats"][field],
                        "Simulated tree columns differ from counts")
        a, b = stats["before"], stats["after"]
        if key == "basin":
            require(pair["before"] == pair["after"], "Warm basin control changed")
        else:
            require(b["expected"] > a["expected"] and b["maskCanopy"] > a["maskCanopy"]
                    and b["ridgeExpected"] == a["ridgeExpected"] and b["ridgeColumns"] == a["ridgeColumns"] > 0,
                    "Missing winter response or changed exposed ridge")
        counts[key] = dict(columns=sum(site["mask"]), saved=site["new"]["forestCounts"]["canopy"],
                           before=a["maskCanopy"], after=b["maskCanopy"])
    return counts


def ground_y(metres):
    """HeightConverter's exclusive boundary minus one, limited to this 30 m profile."""
    value = max(-32768, min(32767, math.floor(metres)))
    if value >= 0:
        return 62 + value // 30
    return 61 + int(math.sqrt(10) - math.sqrt(10 - value))


def check_relief(data, blocks):
    from tools.realism.preview import relief as model
    require(data["kind"] == "native-relief-replay" and data["profile"] == 3 and data["scale"] == 1
            and data["seed"] == blocks["seed"] and data["metresPerBlock"] == 30 and set(data["sites"]) == SITES
            and data["settings"] == dict(zip(model.SETTINGS, model.DEFAULT))
            and data["kernelSha256"] == data["baselineKernelSha256"] == contract.digest(model.KERNEL)
            and data["heightConverterSha256"] == contract.digest(model.WORLD / "HeightConverter.java"),
            "Terrain replay settings or sources changed")
    windows, surveys = [], {}
    for folder in (model.SURVEY, model.FILL):
        plan, run, halo, meta = model.capture(folder)
        require(halo == data["halo"] and run["sources"][model.KERNEL.name] == data["kernelSha256"],
                "Different terrain capture halo or kernel")
        surveys[model.relative(folder)] = meta
        windows.extend((folder, run["results"], w) for w in plan["terrain"])
    require(data["surveys"] == surveys, "Terrain survey files changed")
    cells = {}
    for key, site in data["sites"].items():
        # Re-read the original padded inputs and compare simulated metres with the archived
        # result. A tree-only candidate cannot account for any difference in this stage.
        saved = blocks["sites"][key]
        expected, job = model.prepare(saved, windows, data["halo"])
        arrays = {"rawY", "metres", "groundY", "baselineY"}
        require(job and expected["covered"] == N and all(expected[k] == site[k] for k in expected.keys() - arrays)
                and (saved["x0"], saved["z0"]) == (site["x0"], site["z0"])
                and all(len(site[k]) == N for k in arrays)
                and all(type(y) is int for k in ("rawY", "groundY") for y in site[k])
                and site["groundY"] == site["baselineY"] and site["comparison"]["changedBlocks"] == 0
                and site["comparison"]["changedMetresCells"] == 0
                and list(struct.unpack(f">{N}f", job[-4*N:])) == site["metres"],
                f"Missing or different simulated terrain at {key}")
        halo = data["halo"]
        side = model.WIDTH + 2 * halo
        raw = model.crop(job[16:16 + 4 * side * side], side, 1, halo, halo, model.WIDTH, model.WIDTH)
        require(list(map(ground_y, struct.unpack(f">{N}f", raw))) == site["rawY"]
                and list(map(ground_y, site["metres"])) == site["groundY"],
                f"Displayed block heights do not match the terrain inputs at {key}")
        cells[key] = N
    return cells


def prepare(review_path, *, html, blocks, forest, relief, root=ROOT):
    """Return the verifiable, unapproved manifest for an already rendered HTML file."""
    from tools.realism.review import render_html
    root = Path(root).resolve()
    folder = root / BASE
    require(Path(review_path).resolve().is_relative_to(root), "Keep the review in this checkout")
    paths = dict(html=Path(html), blocks=Path(blocks), forest=Path(forest), relief=Path(relief),
                 independent=folder / "independent.json", baseline=folder / "vegetation-base.json",
                 canopy=folder / "canopy.json")
    require(all(p.resolve().is_relative_to(root) and p.is_file() for p in paths.values()),
            "Missing simulation evidence in this checkout")
    refs = {key: contract.file_ref(p) for key, p in paths.items()}
    evidence = {key: contract.load(p) for key, p in paths.items() if key != "html"}
    source, changed = check_baseline(root, evidence["baseline"], evidence["independent"], refs["independent"]["sha256"])
    saved, trees, terrain = (evidence[k] for k in ("blocks", "forest", "relief"))
    check_blocks(root, saved, evidence["independent"], evidence["canopy"], refs["canopy"]["sha256"])
    counts = check_forest(trees, saved, refs["blocks"]["sha256"])
    cells = check_relief(terrain, saved)
    require(paths["html"].read_text(encoding="utf-8") == render_html(saved, trees, terrain),
            "The gallery does not render these exact simulation inputs")
    for ref in refs.values():
        contract.checked_file(ref, root)
    return dict(schema=1, kind="simulation-review", sourceFingerprint=source, changedFiles=changed,
                toolsFingerprint=input_fingerprint(root, TOOLS), files=refs, seed=saved["seed"],
                requiredBiomes=sorted(presets.CAVE_IDS), coverageGaps=[], forestComparison=counts, terrainColumns=cells)


def verify(path, root=ROOT):
    """Recheck the whole visual record, without creating an approval or invoking a build."""
    manifest = contract.load(path)
    require(manifest.get("kind") == "simulation-review" and manifest.get("schema") == 1
            and manifest.get("coverageGaps") == [], "A complete simulation review is required")
    try:
        refs = manifest["files"]
        files = {name: contract.checked_file(refs[name], root) for name in ("html", "blocks", "forest", "relief")}
        expected = prepare(path, root=root, **files)
    except (KeyError, TypeError, IndexError, AttributeError, OSError, struct.error) as exc:
        raise ValueError("Incomplete simulation evidence") from exc
    require(manifest == expected, "Simulation inputs, renderer, coverage or candidate changed")
    return manifest


def validate_player_review(path, row, root, artifact, historical):
    require(not historical, "A simulation cannot stand in for a historical native review")
    require(row.get("schema") == 1 and row.get("kind") == "player-simulation-review"
            and row.get("verdict") == "pass" and row.get("decision") == "approve"
            and isinstance(row.get("playerReply"), str) and row["playerReply"].strip(),
            "Explicit player approval of the simulation is required")
    manifest = verify(contract.checked_file(row.get("simulation"), root), root)
    jar = contract.checked_file(row.get("jar"), root)
    target = row.get("artifactSha256")
    require(jar.suffix == ".jar" and row["jar"]["sha256"] == target and (artifact is None or target == artifact)
            and manifest["sourceFingerprint"] == row.get("sourceFingerprint") and not presets.registered(root, target),
            "Simulation approval does not match this candidate JAR")
    # A release build rewrites its sidecar to add validation evidence. Compare its stable
    # build identity; the visual record must not depend on a hash of itself.
    sidecar_path = jar.with_name(jar.name + RELEASE_SUFFIX).resolve()
    require(sidecar_path.is_relative_to(root.resolve()) and sidecar_path.is_file(), "Missing JAR build sidecar")
    sidecar = contract.load(sidecar_path)
    require(sidecar.get("schema") == 1 and sidecar.get("kind") == "validated-neoforge-build"
            and sidecar.get("sourceFingerprint") == manifest["sourceFingerprint"]
            and sidecar.get("modSha256") == target, "Different JAR or source in the build sidecar")
    assert_release_jar(jar)
    return dict(contract.file_ref(path), artifactSha256=target, sourceFingerprint=manifest["sourceFingerprint"],
                verdict="pass")


def approve(review, jar, reply, root=ROOT):
    review = Path(review).resolve()
    row = dict(schema=1, kind="player-simulation-review", decision="approve", verdict="pass", playerReply=reply,
               simulation=contract.file_ref(review), jar=contract.file_ref(jar),
               sourceFingerprint=contract.load(review).get("sourceFingerprint"))
    row["artifactSha256"] = row["jar"]["sha256"]
    validate_player_review(review, row, root, row["artifactSha256"], False)
    path = review.with_name("player-simulation-review.json")
    with path.open("x", encoding="utf-8") as stream:
        json.dump(row, stream, ensure_ascii=False, indent=2)
    return path


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="action", required=True)
    commands.add_parser("check").add_argument("review", type=Path)
    accept = commands.add_parser("approve", help="Record the player's explicit approval after the decision")
    accept.add_argument("review", type=Path)
    accept.add_argument("--jar", type=Path, required=True)
    accept.add_argument("--reply", required=True)
    args = cli.parse_args()
    if args.action == "check":
        print("Simulation evidence verified", verify(args.review)["sourceFingerprint"])
    else:
        print(approve(args.review, args.jar, args.reply))


if __name__ == "__main__":
    main()
