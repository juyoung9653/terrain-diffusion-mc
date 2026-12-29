"""Regression tests for release review across native generator presets."""
from copy import deepcopy
import gzip
from pathlib import Path
import struct
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import build_evidence
from biome_review import contract, presets


def nbt_string(value):
    data = value.encode()
    return struct.pack(">H", len(data)) + data


def tag(kind, name, data):
    return bytes([kind]) + nbt_string(name) + data


def compound(name, *children):
    return tag(10, name, b"".join(children) + b"\0")


def level_data(natural):
    source = [tag(8, "type", nbt_string("terrain-diffusion-mc:terrain_diffusion"))]
    if natural:
        source.extend(tag(1, flag, b"\1") for flag in presets.FLAGS)
    generator = compound("generator", compound("biome_source", *source))
    settings = compound("WorldGenSettings", tag(4, "seed", struct.pack(">q", 51)),
                        compound("dimensions", compound("minecraft:overworld", generator)))
    return gzip.compress(compound("", compound("Data", settings)), mtime=0)


class PresetReviews(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.jar, self.source = "a" * 64, "b" * 64
        self.changed = {"example:grove"}
        self.declaration = {"schema": 1, "kind": "biome-preset-review-declaration", "artifactSha256": self.jar,
                            "sourceFingerprint": self.source, "presets": [
                                {"id": ident, "reviewTask": "review-" + ident, "seed": 51, "scale": 1,
                                 "preset": {key: natural for key in presets.FLAGS},
                                 "requiredBiomes": ["example:" + ident]}
                                for ident, natural in (("alpine", True), ("grove", False))]}
        self.record = presets.register(self.declaration, self.root, self.source, self.changed)

    def native(self, index):
        part = self.declaration["presets"][index]
        fixture = self.root / part["id"]
        initial = fixture / "saves/chunk-profile/level.dat"
        initial.parent.mkdir(parents=True)
        raw = level_data(part["preset"]["natural_biomes"])
        initial.write_bytes(raw)
        manifest = {"fresh_level_dat_sha256": presets.sha(raw), "seed": 51, "scale": 1}
        plan = {"artifactSha256": self.jar, "sourceFingerprint": self.source,
                "presetReview": {"id": part["id"], "declarationSha256": contract.digest(self.record)},
                **{k: part[k] for k in ("reviewTask", "seed", "scale", "requiredBiomes")}}
        return plan, manifest, fixture

    def test_registered_plan_verifies_real_nbt_and_preserves_initial_snapshot(self):
        for index in (0, 1):
            plan, manifest, fixture = self.native(index)
            presets.verify_plan(plan, manifest, fixture, self.root, self.changed, stage=True)
            (fixture / "saves/chunk-profile/level.dat").write_bytes(b"world saved later")
            presets.verify_plan(plan, manifest, fixture, self.root, self.changed)
            (fixture / presets.SNAPSHOT).write_bytes(b"wrong world")
            with self.assertRaisesRegex(ValueError, "initial fixture"):
                presets.verify_plan(plan, manifest, fixture, self.root, self.changed)

    def test_wrong_world_missing_marker_and_undercoverage(self):
        alpine, manifest, fixture = self.native(0)
        grove, _, _ = self.native(1)
        with self.assertRaisesRegex(ValueError, "Actual native preset"):
            presets.verify_plan(grove, manifest, fixture, self.root, self.changed, stage=True)
        del alpine["presetReview"]
        with self.assertRaisesRegex(ValueError, "requires its declared"):
            presets.verify_plan(alpine, manifest, fixture, self.root, self.changed)
        alpine["artifactSha256"] = "f" * 64
        with self.assertRaisesRegex(ValueError, "omits changed"):
            presets.verify_plan(alpine, manifest, fixture, self.root, self.changed)

    def test_declaration_is_frozen_and_requires_distinct_complete_worlds(self):
        self.assertEqual(self.record, presets.register(self.declaration, self.root, self.source, self.changed))
        other = deepcopy(self.declaration)
        other["presets"][0]["seed"] = 99
        with self.assertRaisesRegex(ValueError, "already exists"):
            presets.register(other, self.root, self.source, self.changed)
        other["presets"][1]["preset"] = other["presets"][0]["preset"]
        with self.assertRaisesRegex(ValueError, "distinct"):
            presets.members(other, self.changed)
        with self.assertRaisesRegex(ValueError, "omits changed"):
            presets.members(self.declaration, {"example:missing"})

    def write(self, path, row):
        path.write_bytes(presets.encoded(row))
        return contract.file_ref(path)

    def test_registered_presets_do_not_force_a_visual_review(self):
        self.assertIsNone(build_evidence.check_biome_review(self.root, None, releasing=True, artifact=self.jar))

    def test_set_rechecks_all_leaf_reviews_and_rejects_partial_swapped_stale_or_failed(self):
        reviews = {}
        for i in (0, 1):
            plan, manifest, fixture = self.native(i)
            refs = {"plan": self.write(fixture / "plan.json", plan),
                    "fixture": self.write(fixture / "manifest.json", manifest)}
            bundle = self.write(fixture / "bundle.json", refs)
            reviews[fixture.name] = self.write(fixture / "review.json", {"kind": "independent-biome-review",
                "artifactSha256": self.jar, "bundlePath": bundle["path"], "bundleSha256": bundle["sha256"]})
        row = {"schema": 1, "kind": presets.SET_KIND, "artifactSha256": self.jar,
               "sourceFingerprint": self.source, "declaration": contract.file_ref(self.record), "reviews": reviews}
        aggregate = self.root / "aggregate.json"
        with patch.object(contract, "changed_biome_resource_ids", return_value=self.changed), \
                patch.object(contract, "_validate_review", return_value={
                    "sourceFingerprint": self.source, "artifactSha256": self.jar}) as direct:
            self.write(aggregate, row)
            build_evidence.check_biome_review(self.root, aggregate, releasing=True, artifact=self.jar)
            self.assertEqual(2, direct.call_count)
            contract.validate_reviewed_baseline(aggregate, self.root, self.jar)
            with self.assertRaisesRegex(ValueError, "complete registered"):
                build_evidence.check_biome_review(self.root, Path(reviews["grove"]["path"]),
                                                 releasing=True, artifact=self.jar)
            for changed, reason in (({"grove": reviews["grove"]}, "Every declared"),
                                    ({"grove": reviews["alpine"], "alpine": reviews["grove"]}, "different world"),
                                    (dict(reviews, grove=dict(reviews["grove"], sha256="0" * 64)), "changed")):
                self.write(aggregate, dict(row, reviews=changed))
                with self.assertRaisesRegex(ValueError, reason):
                    contract.validate_review(aggregate, self.root, self.jar)
            self.write(aggregate, row)
            with self.assertRaisesRegex(ValueError, "identity"):
                contract.validate_review(aggregate, self.root, "c" * 64)
            direct.side_effect = ValueError("independent reviewer failed")
            with self.assertRaisesRegex(ValueError, "independent reviewer failed"):
                contract.validate_review(aggregate, self.root, self.jar)
