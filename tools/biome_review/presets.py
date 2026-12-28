"""Bind complementary native worlds and their independent reviews to one release."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from biome_review import budget

SET_KIND = "independent-biome-preset-review-set"
FLAGS = ("natural_biomes", "terralith")
BIOME_SOURCE = ("Data", "WorldGenSettings", "dimensions", "minecraft:overworld", "generator", "biome_source")
SNAPSHOT = "biome-review-preset-level.dat"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def is_digest(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def registry_path(root, artifact):
    if not is_digest(artifact):
        raise ValueError("Preset declaration needs an exact artifact SHA-256")
    return root / "build/biome-review-history/preset-sets" / (artifact + ".json")


def registered(root, artifact):
    return is_digest(artifact) and registry_path(root, artifact).is_file()


def members(declaration, changed):
    if (not isinstance(declaration, dict) or declaration.get("schema") != 1
            or declaration.get("kind") != "biome-preset-review-declaration"
            or not is_digest(declaration.get("artifactSha256"))
            or not is_digest(declaration.get("sourceFingerprint"))):
        raise ValueError("Invalid biome preset declaration identity")
    parts = declaration.get("presets")
    if not isinstance(parts, list) or len(parts) < 2:
        raise ValueError("At least two distinct native presets are required")
    by_id, tasks, flags, coverage = {}, set(), set(), set()
    for part in parts:
        if not isinstance(part, dict):
            raise ValueError("Invalid preset member")
        ident = budget.task_id({"reviewTask": part.get("id")})
        task = budget.task_id({"reviewTask": part.get("reviewTask")})
        preset, biomes = part.get("preset"), part.get("requiredBiomes")
        if (not isinstance(preset, dict) or set(preset) != set(FLAGS)
                or any(type(preset[k]) is not bool for k in FLAGS)
                or type(part.get("seed")) is not int or type(part.get("scale")) is not int
                or not 1 <= part["scale"] <= 6
                or not isinstance(biomes, list) or not biomes
                or any(not isinstance(b, str) or not re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9_./-]+", b) for b in biomes)
                or len(set(biomes)) != len(biomes)):
            raise ValueError("Malformed native preset, world identity or required biomes")
        identity = tuple(preset[k] for k in FLAGS)
        if ident in by_id or task in tasks or identity in flags:
            raise ValueError("Preset IDs, review tasks and physical presets must be distinct")
        by_id[ident] = part
        tasks.add(task)
        flags.add(identity)
        coverage.update(biomes)
    if changed - coverage:
        raise ValueError("Preset declaration omits changed biome resources: " + ", ".join(sorted(changed - coverage)))
    return by_id


def publish(path, data):
    """Publish a complete record once, including across concurrent registrations."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as draft:
        scratch = Path(draft.name)
        try:
            draft.write(data)
            draft.flush()
            os.fsync(draft.fileno())
        except BaseException:
            draft.close()
            scratch.unlink(missing_ok=True)
            raise
    try:
        try:
            os.link(scratch, path)
        except FileExistsError:
            if path.is_symlink() or path.read_bytes() != data:
                raise ValueError(f"An incompatible preset record already exists: {path}")
    finally:
        scratch.unlink(missing_ok=True)


def encoded(value):
    return (json.dumps(value, sort_keys=True, indent=2) + "\n").encode("utf-8")


def register(declaration, root, source, changed):
    members(declaration, changed)
    if declaration["sourceFingerprint"] != source:
        raise ValueError("Preset declaration differs from current sources")
    path = registry_path(root, declaration["artifactSha256"])
    publish(path, encoded(declaration))
    return path


CAVE_IDS = {"terrain-diffusion-mc:cave/" + key
            for key in ("ice", "evaporite", "sulfur", "stone_gallery", "fungal", "aquifer")}


def underground_ids(plan):
    """An aerial photo cannot establish a biome 60 blocks below ground."""
    if "undergroundSites" not in plan:
        return set()
    sites = plan["undergroundSites"]
    if (plan.get("previewProfile") not in (3, 4, 5, 6) or plan.get("playerPhotos") is not True
            or not isinstance(sites, list) or len(sites) != len(CAVE_IDS)
            or any(not isinstance(row, dict) or set(row) != {"biome", "x", "y", "z"}
                   or not isinstance(row["biome"], str)
                   or any(type(row[k]) is not int for k in "xyz")
                   or max(abs(row["x"]), abs(row["z"])) > 29_990_000
                   or not -2032 <= row["y"] <= 2031 for row in sites)
            or {row["biome"] for row in sites} != CAVE_IDS):
        raise ValueError("Specify one fixed underground site per independent TD cave")
    return CAVE_IDS


def verify_underground(plan, capture):
    if not underground_ids(plan):
        if "independentBiomes" in capture:
            raise ValueError("Unexpected independent biome evidence")
        return
    audit = capture.get("independentBiomes")
    if not isinstance(audit, dict):
        raise ValueError("Missing underground evidence")
    palette = audit.get("palette")
    if (not audit.get("source") or not isinstance(palette, list) or palette != audit.get("declared")
            or not all(isinstance(k, str) for k in palette) or len(set(palette)) != len(palette)
            or len(palette) != 44 or not CAVE_IDS.issubset(palette)
            or sum(k.startswith("minecraft:") for k in palette) != 15
            or sum(k.startswith("terrain-diffusion-mc:ecology/") for k in palette) != 23):
        raise ValueError("Independent and active biome palettes differ or include a foreign biome")
    rows = audit.get("undergroundSites")
    if not isinstance(rows, list) or len(rows) != len(CAVE_IDS):
        raise ValueError("Incomplete underground observations")
    for site, row in zip(plan["undergroundSites"], rows):
        if (not isinstance(row, dict) or row.get("biome") != site["biome"]
                or any(type(row.get(k)) is not int for k in ("x", "y", "z", "surfaceY"))
                or any(abs(site[k] - row[k]) > limit for k, limit in zip("xyz", (10, 16, 10)))
                or row["surfaceY"] - row["y"] < 16
                or row.get("block") not in ("minecraft:air", "minecraft:cave_air", "minecraft:water")):
            raise ValueError(f"Missing generated underground space for {site['biome']}")


def verify_plan(plan, manifest, fixture, root, changed, *, stage=False):
    """Keep single-world coverage unless this exact plan belongs to a declared set."""
    artifact = plan.get("artifactSha256")
    marker = plan.get("presetReview")
    if marker is None and not registered(root, artifact):
        caves = underground_ids(plan)
        if manifest and bool(caves) != bool(manifest.get("td_surface_rivers", {}).get("independent_biomes")):
            raise ValueError("Independent clone requires matching underground checks")
        omitted = changed - set(plan["requiredBiomes"]) - caves
        if omitted:
            raise ValueError("Required biome coverage omits changed biome resources: " + ", ".join(sorted(omitted)))
        return
    if not isinstance(marker, dict) or set(marker) != {"id", "declarationSha256"} or not is_digest(artifact):
        raise ValueError("A registered candidate requires its declared preset review member")
    record = registry_path(root, artifact)
    if not record.is_file() or sha(record.read_bytes()) != marker["declarationSha256"]:
        raise ValueError("Preset review declaration is missing or changed")
    declaration = read(record)
    part = members(declaration, changed).get(marker["id"])
    if (part is None or declaration["artifactSha256"] != artifact
            or declaration["sourceFingerprint"] != plan.get("sourceFingerprint")
            or any(part[k] != plan.get(k) for k in ("reviewTask", "seed", "scale"))
            or any(part[k] != manifest.get(k) for k in ("seed", "scale"))
            or set(part["requiredBiomes"]) != set(plan["requiredBiomes"])):
        raise ValueError("Review plan differs from its frozen preset member")
    snapshot = fixture / SNAPSHOT
    origin = fixture / "saves/chunk-profile/level.dat" if stage and not snapshot.exists() else snapshot
    raw = origin.read_bytes()
    if sha(raw) != manifest.get("fresh_level_dat_sha256"):
        raise ValueError("Native preset metadata differs from the initial fixture")
    fields = runpy.run_path(str(ROOT / "tools/river_planner/prepare-playtest.py"))["nbt_fields"](gzip.decompress(raw))
    if (fields.get(BIOME_SOURCE + ("type",), (None,) * 4)[3] != "terrain-diffusion-mc:terrain_diffusion"
            or fields.get(("Data", "WorldGenSettings", "seed"), (None,) * 4)[3] != plan["seed"]):
        raise ValueError("Expected the declared seed and a Terrain Diffusion overworld biome source")
    for key in FLAGS:
        kind, _, _, value = fields.get(BIOME_SOURCE + (key,), (1, 0, 0, 0))
        if kind != 1 or value not in (0, 1) or bool(value) != part["preset"][key]:
            raise ValueError(f"Actual native preset differs at {key}")
    if stage:
        publish(snapshot, raw)


def verify_set(row, root, artifact, changed, verify_leaf):
    from biome_review.contract import checked_file, digest
    if row.get("schema") != 1 or row.get("kind") != SET_KIND or row.get("artifactSha256") != artifact:
        raise ValueError("Invalid independent preset review set identity")
    declaration_path = checked_file(row.get("declaration"), root)
    if declaration_path != registry_path(root, artifact).resolve():
        raise ValueError("Expected the registered declaration for this artifact")
    declaration = read(declaration_path)
    if declaration["artifactSha256"] != artifact or row.get("sourceFingerprint") != declaration["sourceFingerprint"]:
        raise ValueError("Preset review set differs from its frozen source or artifact")
    declared = members(declaration, changed)
    reviews = row.get("reviews")
    if not isinstance(reviews, dict) or set(reviews) != set(declared):
        raise ValueError("Every declared preset needs its own passing independent review")
    declaration_sha = digest(declaration_path)
    fixtures = set()
    for ident, item in reviews.items():
        path = checked_file(item, root)
        leaf = read(path)
        if leaf.get("kind") not in {"independent-biome-review", "player-biome-review"}:
            raise ValueError("Expected a direct review of each preset")
        verified = verify_leaf(path)
        if verified["sourceFingerprint"] != declaration["sourceFingerprint"] or verified["artifactSha256"] != artifact:
            raise ValueError("Preset member reviews have different sources or artifacts")
        bundle_path = checked_file({"path": leaf["bundlePath"], "sha256": leaf["bundleSha256"]}, root)
        bundle = read(bundle_path)
        plan = read(checked_file(bundle["plan"], root))
        fixture = checked_file(bundle["fixture"], root)
        if plan.get("presetReview") != {"id": ident, "declarationSha256": declaration_sha} or fixture in fixtures:
            raise ValueError("Preset review was reused or assigned to a different world")
        fixtures.add(fixture)


def main():
    from biome_review.contract import changed_biome_resource_ids, file_ref, source_fingerprint, validate_review, _validate_review
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("register").add_argument("declaration", type=Path)
    assemble = sub.add_parser("assemble")
    assemble.add_argument("declaration", type=Path)
    assemble.add_argument("--member", action="append", required=True, metavar="ID=REVIEW")
    assemble.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    declaration = read(args.declaration)
    changed = changed_biome_resource_ids(ROOT)
    if args.action == "register":
        path = register(declaration, ROOT, source_fingerprint(ROOT), changed)
    else:
        artifact = declaration["artifactSha256"]
        pairs = [item.split("=", 1) for item in args.member]
        if any(len(p) != 2 for p in pairs) or len({p[0] for p in pairs}) != len(pairs):
            parser.error("supply one ID=REVIEW per distinct preset")
        row = {"schema": 1, "kind": SET_KIND, "artifactSha256": artifact,
               "sourceFingerprint": declaration["sourceFingerprint"], "declaration": file_ref(args.declaration),
               "reviews": {ident: file_ref(path) for ident, path in pairs}}
        verify_set(row, ROOT, artifact, changed, lambda p: _validate_review(p, ROOT, artifact, historical=False))
        path = args.output.resolve()
        if not path.is_relative_to(ROOT):
            parser.error("set output must be inside the workspace")
        publish(path, encoded(row))
        validate_review(path, ROOT, artifact)
    print(json.dumps(file_ref(path)))


if __name__ == "__main__":
    main()
