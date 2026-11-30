"""File-lifecycle regressions for automatic bulk input retention."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from runtime_inputs import (GUARD, PIN, archived_model_sources, client_layout, copy_fps_template,
                            finish_template, finished_client, object_path, require_live_inputs, restore_client, retire)
from probe_storage import maintain, restore


def write_json(path, data):
    path.write_text(json.dumps(data), encoding="utf-8")


class RuntimeInputsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.bin = {
            "terrain-diffusion-models/base_model.onnx": b"base model",
            "terrain-diffusion-models/onnx-cache/base-unknown-0123456789abcdef.onnx": b"optimized model",
            "mods/vendor.jar": b"vendor jar",
        }

    def fixture(self, name, family="chunk-profile"):
        run = self.root / "build" / family / name
        for relative, data in {**self.bin, "mods/probe.jar":b"diagnostic", "saves/world/level.dat":b"world",
                               "shaderpacks/render.zip":b"shader", "config/settings":b"config"}.items():
            path = run / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        hashes = {k:hashlib.sha256(v).hexdigest() for k,v in self.bin.items()}
        hashes["mods/probe.jar"] = hashlib.sha256(b"diagnostic").hexdigest()
        if family == "chunk-profile":
            write_json(run / "input-manifest.json", {"files":hashes, "terrain_diffusion_artifact":{"source_filename":"probe.jar"}})
        elif family.startswith("photon-waving"):
            write_json(run / "prepare-receipt.json", {"probe_jar":"probe.jar", "files_sha256":{k.replace("/", chr(92)):h for k,h in hashes.items()}})
        else:
            write_json(run / "manifest.json", {"complete":True})
            write_json(run / "input-receipt.json", {"files_sha256":hashes})
        return run

    def finish(self, run, *, keep=False):
        _, _, launch = client_layout(self.root, run)
        with finished_client(self.root, run, launch, keep=keep):
            write_json(run / launch, {"exit_code":0})
        return json.loads((run/GUARD).read_text()) if (run/GUARD).exists() else None

    def test_two_runs_share_objects_and_restart_retires_again(self):
        a, b = self.fixture("a"), self.fixture("b")
        first, second = self.finish(a), self.finish(b)
        self.assertEqual(first["new_object_bytes"], sum(map(len, self.bin.values())))
        self.assertEqual(second["new_object_bytes"], 0)
        self.assertFalse((a/"mods/vendor.jar").exists())
        self.assertEqual((a/"mods/probe.jar").read_bytes(), b"diagnostic")
        with self.assertRaisesRegex(ValueError, "restore"):
            require_live_inputs(a)
        with finished_client(self.root, a, "restart-launch-result.json", restart=True):
            for relative, expected in self.bin.items():
                self.assertEqual((a/relative).read_bytes(), expected)
            self.assertFalse((a/GUARD).exists())
            self.assertNotEqual((a/"mods/vendor.jar").stat().st_ino,
                                object_path(self.root, next(r for r in first["files"] if r["path"]=="mods/vendor.jar")).stat().st_ino)
            write_json(a/"restart-process.json", {"pid":1})
            write_json(a/"restart-launch-result.json", {"exit_code":0})
        self.assertTrue((a/GUARD).is_file())
        self.assertFalse((a/"mods/vendor.jar").exists())
        self.assertEqual((a/"saves/world/level.dat").read_bytes(), b"world")
        self.assertEqual((a/"config/settings").read_bytes(), b"config")

    def test_photon_windows_names_and_review_assets_and_fps_layout(self):
        p = self.fixture("photon", "photon-waving-9chunks-20261029/client-probe/runs")
        self.finish(p)
        self.assertFalse((p/"mods/vendor.jar").exists())
        self.assertEqual((p/"mods/probe.jar").read_bytes(), b"diagnostic")
        self.assertEqual((p/"shaderpacks/render.zip").read_bytes(), b"shader")
        fps = self.fixture("trial", "custom-physics/runs")
        self.finish(fps)
        self.assertFalse((fps/"mods/vendor.jar").exists())
        restore_client(self.root, fps)
        self.assertEqual((fps/"mods/vendor.jar").read_bytes(), b"vendor jar")

    def template(self, group):
        template = self.root / "build" / group / "template"
        files = {**self.bin, "source-instance.cfg": b"settings", "saves/fps-scene/level.dat": b"test world"}
        for name, contents in files.items():
            path = template / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(contents)
        write_json(template / "manifest.json", {"world":"scene", "complete":True, "files_sha256":{
            name.replace("/", "\\"):hashlib.sha256(data).hexdigest() for name, data in files.items()}})
        return template

    def test_fps_templates_share_bulk_inputs_and_make_independent_trials(self):
        first, second = self.template("fps"), self.template("physics")
        source = first / "mods/vendor.jar"
        original_time = source.stat().st_mtime_ns
        for template in (first, second):
            finish_template(self.root, template)
        self.assertFalse(source.exists())
        self.assertEqual(json.loads((second / GUARD).read_text())["new_object_bytes"], 0)
        with tempfile.TemporaryDirectory() as custom:
            for target in (self.root / "build/fps/runs/a", Path(custom).resolve() / "trial"):
                copy_fps_template(self.root, first, target)
                self.assertEqual((target / "saves/fps-scene/level.dat").read_bytes(), b"test world")
                dest = target / "mods/vendor.jar"
                self.assertEqual(dest.read_bytes(), self.bin["mods/vendor.jar"])
                self.assertEqual(dest.stat().st_mtime_ns, original_time)
                self.assertEqual(dest.stat().st_nlink, 1)
                self.assertFalse((target / GUARD).exists())
                dest.write_bytes(b"new trial only")
                with self.assertRaises(FileExistsError):
                    copy_fps_template(self.root, first, target)
                self.assertEqual(dest.read_bytes(), b"new trial only")
        self.assertTrue((first / GUARD).exists())
        self.assertEqual(restore_client(self.root, first)["restored"], len(self.bin))
        self.assertEqual(source.read_bytes(), self.bin["mods/vendor.jar"])

    def test_fps_template_pins_and_failed_private_copy(self):
        template = self.template("fps")
        target = template.parent / "runs/trial"
        finish_template(self.root, template, keep=True)
        self.assertEqual(retire(self.root, template)["status"], "protected")
        copy_fps_template(self.root, template, target)
        self.assertFalse((target / PIN).exists())
        self.assertTrue((template / PIN).exists())
        self.assertEqual(retire(self.root, template, release_pin=True)["status"], "archived")
        record = json.loads((template / GUARD).read_text())
        object_path(self.root, record["files"][0]).write_bytes(b"wrong bytes")
        failed = target.parent / "failed"
        with self.assertRaises(ValueError):
            copy_fps_template(self.root, template, failed)
        self.assertFalse(failed.exists())
        self.assertTrue((target / "mods/vendor.jar").is_file())
        self.assertTrue((template / GUARD).is_file())

    def test_failed_exit_retires_but_timeout_pin_and_stale_record_keep_inputs(self):
        failed = self.fixture("failed")
        with self.assertRaisesRegex(RuntimeError, "rejected"):
            with finished_client(self.root, failed, "launch-result.json"):
                write_json(failed/"launch-result.json", {"exit_code":1})
                raise RuntimeError("rejected")
        self.assertTrue((failed/GUARD).exists())
        live = self.fixture("live")
        with finished_client(self.root, live, "launch-result.json"):
            write_json(live/"launch-result.json", {"timeout":True, "pid":123})
        self.assertFalse((live/GUARD).exists())
        with finished_client(self.root, live, "launch-result.json"):
            pass
        self.assertTrue((live/"mods/vendor.jar").exists())
        pinned = self.fixture("pinned")
        self.finish(pinned, keep=True)
        self.assertTrue((pinned/PIN).exists())
        self.assertEqual(retire(self.root,pinned)["status"], "protected")
        self.assertEqual(retire(self.root,pinned,release_pin=True)["status"], "archived")

    def test_changed_inputs_and_old_restoration_masters_stay_in_place(self):
        a = self.fixture("changed")
        (a/"mods/vendor.jar").write_bytes(b"edited")
        self.finish(a)
        self.assertEqual((a/"mods/vendor.jar").read_bytes(), b"edited")
        b = self.fixture("old-master")
        archive = self.root/"build/cleanup-old-runtime"
        archive.mkdir()
        write_json(archive/"files.json", {"references":{"hash":["build/chunk-profile/old-master/mods/vendor.jar",1,0]}})
        self.assertIsNone(self.finish(b))
        self.assertTrue((b/"mods/vendor.jar").exists())

    def test_corrupt_store_or_conflicting_target_keeps_guard(self):
        a = self.fixture("conflict")
        record = self.finish(a)
        target = a/"mods/vendor.jar"
        target.write_bytes(b"different")
        with self.assertRaises(ValueError):
            restore_client(self.root, a)
        self.assertEqual(target.read_bytes(), b"different")
        target.write_bytes(b"vendor jar")
        row = next(r for r in record["files"] if r["path"]=="mods/vendor.jar")
        object_path(self.root, row).write_bytes(b"corrupt")
        with self.assertRaises(ValueError):
            retire(self.root, a)
        self.assertTrue((a/GUARD).exists())
        self.assertTrue(target.exists())

    def test_next_benchmark_reads_the_archived_capture_without_expanding_it(self):
        capture = self.root / "build/inference-bench/comparison/before"
        models = capture / "models"
        cache = "onnx-cache/base-unknown-0123456789abcdef.onnx"
        hashes = {}
        for name in ("base_model.onnx", "decoder_model.onnx", cache):
            path = models / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(name.encode())
            if name != cache:
                hashes[name] = hashlib.sha256(name.encode()).hexdigest()
        write_json(capture / "capture-preparation.json", {"kind":"decoder_input_capture_preparation", "models":hashes})
        (capture / "capture-stdout.log").write_bytes(b"finished")
        write_json(capture / "capture-run-receipt.json", {"kind":"decoder_input_capture_run", "exitCode":0,
            "timedOut":False, "stdoutSha256":hashlib.sha256(b"finished").hexdigest()})
        self.assertEqual(retire(self.root, capture)["files"], 2)
        archived = archived_model_sources(self.root, models)
        self.assertEqual(archived[cache].read_bytes(), cache.encode())
        self.assertEqual(archived["base_model.onnx"].read_bytes(), b"base_model.onnx")
        self.assertFalse((models/"base_model.onnx").exists())
        self.assertTrue((models/"decoder_model.onnx").exists())
        restore_client(self.root, capture)
        self.assertEqual((models/cache).read_bytes(), cache.encode())

    def test_manual_server_archive_requires_a_matching_finished_receipt(self):
        run = self.fixture("failed", "streams-probe")
        hashes = {k:hashlib.sha256(v).hexdigest() for k,v in self.bin.items()}
        manifest = run / "input-manifest.json"
        write_json(manifest, {"sha256":hashes})
        exit_record = {"kind":"probe-validation", "processExit":1, "finished":"done", "inputManifestSha256":"stale"}
        write_json(run / "validation-evidence.json", exit_record)
        with self.assertRaises(ValueError):
            retire(self.root, run)
        exit_record["inputManifestSha256"] = hashlib.sha256(manifest.read_bytes()).hexdigest()
        write_json(run / "validation-evidence.json", exit_record)
        self.assertEqual(retire(self.root, run)["status"], "archived")
        restore_client(self.root, run)
        self.assertEqual((run/"mods/vendor.jar").read_bytes(), b"vendor jar")

    def test_server_archives_declared_graph_and_mod_with_existing_model_guard(self):
        a = self.root/"build/structure-density/older"
        for name, data in self.bin.items():
            path = a/name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        hashes = {k:hashlib.sha256(v).hexdigest() for k,v in self.bin.items()}
        manifest = a/"input-manifest.json"
        write_json(manifest, {"sha256":hashes})
        receipt = a/"world/density-audit.json"
        receipt.parent.mkdir()
        write_json(receipt, {"success":True})
        write_json(a/"validation-evidence.json", {"schema":1,"kind":"probe-validation","success":True,
            "processExit":0,"probeStatus":"success","receipt":"world/density-audit.json",
            "receiptSha256":hashlib.sha256(receipt.read_bytes()).hexdigest(),
            "inputManifestSha256":hashlib.sha256(manifest.read_bytes()).hexdigest()})
        result = maintain(self.root, "structure-density", [a], keep_latest=0)
        self.assertEqual(result["archived"], ["older"])
        self.assertEqual(json.loads((a/GUARD).read_text())["schema"], 2)
        self.assertFalse(any((a/name).exists() for name in self.bin))
        self.assertEqual(restore(self.root, a)["restored_runtime_files"], 2)
        for name, data in self.bin.items():
            self.assertEqual((a/name).read_bytes(), data)
        history = self.root / "build/cleanup-previous-runtime"
        history.mkdir()
        write_json(history/"reference-files.json", {"references":{"model":["build/structure-density/older/terrain-diffusion-models/base_model.onnx",10,0]}})
        self.assertEqual(maintain(self.root, "structure-density", [a], keep_latest=0)["archived"], [])
        self.assertTrue((a/"terrain-diffusion-models/base_model.onnx").is_file())


if __name__ == "__main__":
    unittest.main()
