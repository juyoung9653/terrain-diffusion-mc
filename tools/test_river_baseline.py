"""Exercise conditional physical river validation at the local release boundaries."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_evidence as evidence
import build_neoforge as build
from memory_probe import disk_libraries
from river_baseline import matches
from streams_probe import test_release_checks as fixtures


class RiverBaselineTest(unittest.TestCase):
    write_jar = fixtures.ReleaseChecksTest.write_jar
    write_evidence = fixtures.ReleaseChecksTest.write_evidence
    release = fixtures.ReleaseChecksTest.release

    def setUp(self):
        fixtures.ReleaseChecksTest.setUp(self)
        java = "src/main/java/com/github/xandergos/terraindiffusionmc"
        self.plants = self.root / "neoforge" / java / "mixin/NativePlantColumnFeatureMixin.java"
        self.river = self.root / "common" / java / "world/river/DrainagePlanner.java"
        self.noise = self.root / "common" / java / "pipeline/ElevationDetail.java"
        for path in (self.plants, self.river, self.noise):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("// Original production input\n", encoding="utf-8")
        self.write_evidence(covered=True)
        self.release()
        self.audit_proof = self.proof
        self.audit_result = self.result
        self.audit_jar = self.jar
        self.streams = evidence.sha256(self.audit_jar)

    def prepare_plant_candidate(self, *, streams_content=None):
        self.plants.write_text("// Changed above-water grass placement\n", encoding="utf-8")
        self.run = self.root / "plant-fixture"
        (self.run / "mods").mkdir(parents=True)
        self.jar = self.run / "mods/StreamsReflowing.jar"
        if streams_content is None:
            self.jar.write_bytes(self.audit_jar.read_bytes())
        else:
            self.write_jar(self.jar, content=streams_content)
        self.manifest = self.run / "input-manifest.json"
        self.manifest.write_text(json.dumps({"streamsVersion": "2.17.3", "mods": [
            {"file": self.jar.name, "sha256": evidence.sha256(self.jar)},
        ]}), encoding="utf-8")
        self.result = self.run / "result.jsonl"
        self.proof = self.run / evidence.PROBE_RECEIPT
        self.write_evidence(covered=False)

    def test_plant_only_change_reuses_matching_rivers_at_build_and_install(self):
        self.assertTrue(matches(self.root, self.streams))
        self.prepare_plant_candidate()
        with patch.object(build.subprocess, "run") as child:
            self.assertEqual(build.run(self.root, java_home=self.java, check_only=True,
                                       validations=[self.proof]), 0)
            child.assert_not_called()
        self.release()
        release = evidence.verify_release(self.mod, self.root)
        self.assertEqual([entry["path"] for entry in release["validations"]], [str(self.proof)])

        destination = self.root / "instance/mods"
        destination.mkdir(parents=True)
        (destination / "StreamsReflowing.jar").write_bytes(self.audit_jar.read_bytes())
        library = self.root / "library.jar"
        receipt = self.root / "onnx.properties"
        library.write_bytes(b"library")
        receipt.write_bytes(b"receipt")
        with patch.object(disk_libraries, "ROOT", self.root), \
                patch.object(disk_libraries, "verify_release",
                             side_effect=lambda mod: evidence.verify_release(mod, self.root)), \
                patch.object(disk_libraries, "verify", return_value={
                    "librarySha256": evidence.sha256(library), "modSha256": evidence.sha256(self.mod),
                }) as pairing:
            disk_libraries.install(receipt, library, self.mod, destination)
        pairing.assert_called_once()
        self.assertEqual((destination / self.mod.name).read_bytes(), self.mod.read_bytes())
        self.assertEqual((destination / library.name).read_bytes(), library.read_bytes())
        self.assertEqual((destination / (self.mod.name + ".onnx-receipt.properties")).read_bytes(),
                         receipt.read_bytes())

    def test_river_or_noise_edits_and_deletions_require_a_fresh_audit(self):
        self.prepare_plant_candidate()
        for path in (self.river, self.noise):
            original = path.read_bytes()
            for new_content in (b"// Changed physical generation input\n", None):
                with self.subTest(path=path.name, deleted=new_content is None):
                    if new_content is None:
                        path.unlink()
                    else:
                        path.write_bytes(new_content)
                    try:
                        self.write_evidence(covered=False)
                        self.assertFalse(matches(self.root, self.streams))
                        with self.assertRaisesRegex(ValueError, "requires --river-regression-audit"):
                            self.release()
                    finally:
                        path.write_bytes(original)

    def test_new_river_or_noise_source_requires_a_fresh_audit(self):
        self.prepare_plant_candidate()
        for path in (self.river.with_name("NewRiverPlan.java"), self.noise.with_name("NewNoise.java")):
            with self.subTest(path=path.name):
                path.write_text("// New physical generation input\n", encoding="utf-8")
                try:
                    self.write_evidence(covered=False)
                    self.assertFalse(matches(self.root, self.streams))
                    with self.assertRaisesRegex(ValueError, "requires --river-regression-audit"):
                        self.release()
                finally:
                    path.unlink()

    def test_refined_file_selection_requires_the_original_audited_source(self):
        with patch("river_baseline._inputs_digest", return_value="refined"):
            self.prepare_plant_candidate()
            self.assertFalse(matches(self.root, self.streams))
            self.plants.write_text("// Original production input\n", encoding="utf-8")
            self.assertTrue(matches(self.root, self.streams))
            self.plants.write_text("// Change the grass again\n", encoding="utf-8")
            self.assertTrue(matches(self.root, self.streams))

    def test_changed_fixture_streams_bytes_require_a_fresh_audit(self):
        self.prepare_plant_candidate(streams_content=b"different jar with the same version")
        with self.assertRaisesRegex(ValueError, "requires --river-regression-audit"):
            self.release()

    def test_changed_destination_streams_bytes_stop_install_before_copy(self):
        self.prepare_plant_candidate()
        self.release()
        destination = self.root / "instance/mods"
        destination.mkdir(parents=True)
        self.write_jar(destination / "StreamsReflowing.jar", content=b"different installed bytes")
        with patch.object(disk_libraries, "ROOT", self.root), \
                patch.object(disk_libraries, "verify_release",
                             side_effect=lambda mod: evidence.verify_release(mod, self.root)), \
                patch.object(disk_libraries, "atomic_copy") as copy, \
                patch.object(disk_libraries, "verify") as pairing:
            with self.assertRaisesRegex(ValueError, "selected Streams JAR"):
                disk_libraries.install(self.root / "onnx.properties", self.root / "library.jar",
                                       self.mod, destination)
        copy.assert_not_called()
        pairing.assert_not_called()

    def test_changed_baseline_proof_or_receipt_invalidates_reuse(self):
        self.prepare_plant_candidate()
        for path in (self.audit_proof, self.audit_result):
            with self.subTest(path=path.name):
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                try:
                    self.assertFalse(matches(self.root, self.streams))
                    with self.assertRaisesRegex(ValueError, "requires --river-regression-audit"):
                        self.release()
                finally:
                    path.write_bytes(original)

    def test_baseline_still_requires_current_general_validation(self):
        self.prepare_plant_candidate()
        fingerprint = evidence.source_fingerprint(self.root)
        evidence.write_release(self.root, self.mod, fingerprint, [], [])
        with self.assertRaisesRegex(ValueError, "installation requires a build with --validation evidence"):
            evidence.verify_release(self.mod, self.root)
        with self.assertRaisesRegex(ValueError, "validation source differs"):
            evidence.check_validations([self.audit_proof], fingerprint, self.root)

    def test_explicit_failed_physical_audit_cannot_fall_back_to_baseline(self):
        self.prepare_plant_candidate()
        self.write_evidence(covered=True)
        rows = [json.loads(line) for line in self.result.read_text(encoding="utf-8").splitlines()]
        audit = next(row for row in rows if row["event"] == "river_regression_audit")
        audit["shallowBed"].update(actualBedY=89, actualMatchesPlan=False, passed=False)
        self.result.write_text("\n".join(map(json.dumps, rows)), encoding="utf-8")
        proof = json.loads(self.proof.read_text(encoding="utf-8"))
        proof["receiptSha256"] = evidence.sha256(self.result)
        self.proof.write_text(json.dumps(proof), encoding="utf-8")

        with self.assertRaises(ValueError):
            self.release()
        self.assertTrue(matches(self.root, self.streams))
        self.write_evidence(covered=False)
        self.release()

    def test_fresh_successful_audit_updates_baseline_for_changed_noise(self):
        self.prepare_plant_candidate()
        self.noise.write_text("// Changed elevation noise\n", encoding="utf-8")
        self.write_evidence(covered=True)
        self.assertFalse(matches(self.root, self.streams))
        self.release()
        self.assertTrue(matches(self.root, self.streams))
        self.audit_result.write_bytes(b"Old retained result no longer needed")
        self.assertTrue(matches(self.root, self.streams))


if __name__ == "__main__":
    unittest.main()
