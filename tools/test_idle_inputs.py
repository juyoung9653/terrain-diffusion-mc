"""Synthetic fixture coverage for model-only cleanup. No game or live save."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import idle_inputs as idle
import probe_storage as ps
import runtime_inputs as rt


class IdleInputsTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root = Path(d.name).resolve()
        self.data = b"the same model"
        self.key = hashlib.sha256(self.data).hexdigest()
        self.obj = self.root / "build/probe-inputs/models" / (self.key + ".onnx")
        self.obj.parent.mkdir(parents=True)
        self.obj.write_bytes(self.data)

    def server(self, failed=False):
        run = self.root / "build/streams-probe/candidate"
        f = run / "terrain-diffusion-models/base_model.onnx"
        f.parent.mkdir(parents=True)
        f.write_bytes(self.data)
        m = run / "input-manifest.json"
        ps._atomic(m, {"modelAssets": {f.name: {"sha256": self.key, "bytes": len(self.data)}}})
        if failed:
            ps._atomic(run / ps.PROBE_RECEIPT, {
                "kind": "probe-validation", "success": False, "finished": "done", "processExit": 0,
                "inputManifestSha256": ps.sha256(m), "probeStatus": "restart_state_changed"})
        return run, f

    def test_prepared_explicit_only_and_restore(self):
        run, f = self.server()
        with self.assertRaises(ValueError):
            idle.archive(self.root, run, failed_only=True)
        self.assertTrue(f.is_file())
        before = f.stat().st_mtime_ns
        self.assertEqual(idle.archive(self.root, run)["net_bytes"], len(self.data))
        self.assertFalse(f.exists())
        self.assertEqual(idle.archive(self.root, run)["status"], "protected")
        rt.restore_client(self.root, run)
        self.assertEqual(f.read_bytes(), self.data)
        self.assertEqual(f.stat().st_mtime_ns, before)
        self.assertNotEqual(f.stat().st_ino, self.obj.stat().st_ino)

    def test_failed_with_existing_management_keeps_all_evidence(self):
        run, f = self.server(failed=True)
        ps._atomic(run / ps.MANAGED, {"old": True})
        before = (run / ps.PROBE_RECEIPT).read_bytes()
        self.assertEqual(idle.archive(self.root, run, failed_only=True)["status"], "archived")
        self.assertFalse(f.exists())
        self.assertEqual(before, (run / ps.PROBE_RECEIPT).read_bytes())
        self.assertEqual(ps._read(run / ps.MANAGED), {"old": True})

    def test_pin_missing_or_corrupt_store_and_running(self):
        run, f = self.server()
        pin = run / ps.PIN
        ps._atomic(pin, {"kind": "probe-input-pin"})
        self.assertEqual(idle.archive(self.root, run)["status"], "protected")
        pin.unlink()
        self.obj.write_bytes(b"wrong")
        with self.assertRaises(ValueError):
            idle.archive(self.root, run)
        self.obj.unlink()
        self.assertEqual(idle.archive(self.root, run)["status"], "no-duplicates")
        (run / "logs").mkdir()
        with self.assertRaises(ValueError):
            idle.archive(self.root, run)
        self.assertTrue(f.is_file())
        self.assertFalse((run / ps.GUARD).exists())

    def test_capture_snapshot_and_unique_file(self):
        for path, marker, manifest in (
            ("build/inference-bench/cap", "capture-preparation.json",
             {"kind": "decoder_input_capture_preparation", "models": {"base_model.onnx": self.key}}),
            ("build/research-foo/pipeline-snapshot", "preparation.json", {"src": "s", "release": "r"}),
        ):
            run = self.root / path
            (run / "models").mkdir(parents=True)
            ps._atomic(run / marker, manifest)
            f = run / "models/base_model.onnx"
            f.write_bytes(self.data)
            unique = run / "models/coarse_model.onnx"
            unique.write_bytes(b"unique")
            idle.archive(self.root, run)
            self.assertFalse(f.exists())
            self.assertEqual(unique.read_bytes(), b"unique")
            rt.restore_client(self.root, run)
            self.assertEqual(f.read_bytes(), self.data)

    def test_changed_manifest_cannot_retire(self):
        run, f = self.server(failed=True)
        ps._atomic(run / "input-manifest.json", {})
        with self.assertRaises(ValueError):
            idle.archive(self.root, run)
        self.assertTrue(f.exists())

    def test_research_requires_matching_measurement(self):
        run = self.root / "build/research-demo/site/replay"
        (run / "models").mkdir(parents=True)
        (run / "models/base_model.onnx").write_bytes(self.data)
        ps._atomic(run / "provenance.json", {"archiveModelFiles": {"base_model.onnx": self.key}})
        samples = run / "samples.csv"
        samples.write_bytes(b"original")
        ps._atomic(run / "measurement.json", {"success": True, "samplesSha256": ps.sha256(samples),
                                             "provenanceSha256": ps.sha256(run / "provenance.json")})
        samples.write_bytes(b"changed")
        with self.assertRaises(ValueError):
            idle.archive(self.root, run)
        samples.write_bytes(b"original")
        self.assertEqual(idle.archive(self.root, run)["status"], "archived")
        rt.restore_client(self.root, run)
        self.assertEqual((run / "models/base_model.onnx").read_bytes(), self.data)


if __name__ == "__main__":
    unittest.main()
