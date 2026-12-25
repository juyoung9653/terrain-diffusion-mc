"""File-lifecycle regressions for automatic bulk input retention."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from runtime_inputs import (GUARD, PIN, archived_model_sources, client_layout, copy_fps_template,
                            finish_template, finished_client, object_path, require_live_inputs, restore_client, retire)
from probe_storage import maintain, restore


def write_json(path, data):
    path.write_text(json.dumps(data), encoding="utf-8")


class RuntimeInputsTest(unittest.TestCase):
    CHUNK_EXTRAS = {
        "config/super_resolution/libraries/scale.DLL": b"scaling library",
        ".sable/natives/sable.dll": b"native library",
        "resourcepacks/assets.zip": b"resource pack",
        "shaderpacks/render.zip": b"shader",
    }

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

    def put_files(self, run, files):
        for name, contents in files.items():
            path = run / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(contents)

    def old_chunk_archive(self, name):
        run = self.fixture(name)
        (run / "shaderpacks/render.zip").unlink()
        record = self.finish(run)
        self.put_files(run, self.CHUNK_EXTRAS)
        return run, record

    def test_two_runs_share_objects_and_restart_retires_again(self):
        a, b = self.fixture("a"), self.fixture("b")
        first, second = self.finish(a), self.finish(b)
        self.assertEqual(first["new_object_bytes"], sum(map(len, self.bin.values())) + len(b"shader"))
        self.assertEqual(second["new_object_bytes"], 0)
        self.assertFalse((a/"mods/vendor.jar").exists())
        self.assertEqual((a/"mods/probe.jar").read_bytes(), b"diagnostic")
        with self.assertRaisesRegex(ValueError, "restore"):
            require_live_inputs(a)
        with finished_client(self.root, a, "restart-launch-result.json", restart=True):
            for relative, expected in self.bin.items():
                self.assertEqual((a/relative).read_bytes(), expected)
            self.assertEqual((a/"shaderpacks/render.zip").read_bytes(), b"shader")
            self.assertFalse((a/GUARD).exists())
            self.assertNotEqual((a/"mods/vendor.jar").stat().st_ino,
                                object_path(self.root, next(r for r in first["files"] if r["path"]=="mods/vendor.jar")).stat().st_ino)
            write_json(a/"restart-process.json", {"pid":1})
            write_json(a/"restart-launch-result.json", {"exit_code":0})
        self.assertTrue((a/GUARD).is_file())
        self.assertFalse((a/"mods/vendor.jar").exists())
        self.assertFalse((a/"shaderpacks/render.zip").exists())
        self.assertEqual((a/"saves/world/level.dat").read_bytes(), b"world")
        self.assertEqual((a/"config/settings").read_bytes(), b"config")

    def test_finished_chunk_archives_only_direct_dlls_and_zips(self):
        run = self.fixture("extra-inputs")
        local = {
            "config/super_resolution/libraries/nested/keep.dll": b"nested DLL",
            "config/super_resolution/libraries/settings.json": b"settings",
            ".sable/natives/nested/keep.dll": b"nested native",
            "resourcepacks/unpacked/keep.zip": b"nested pack",
            "resourcepacks/edited.zip": b"locally edited",
            "shaderpacks/unpacked/keep.zip": b"nested shader",
            "config/elsewhere/keep.dll": b"other DLL",
        }
        self.put_files(run, {**self.CHUNK_EXTRAS, **local})
        manifest = run / "input-manifest.json"
        hashes = json.loads(manifest.read_text())
        hashes["files"].update({
            "config\\super_resolution\\libraries\\scale.DLL": {"sha256": hashlib.sha256(b"scaling library").hexdigest()},
            "resourcepacks/edited.zip": hashlib.sha256(b"original").hexdigest(),
            "shaderpacks/unpacked/keep.zip": hashlib.sha256(b"nested shader").hexdigest(),
        })
        write_json(manifest, hashes)
        times = {name: (run / name).stat().st_mtime_ns for name in self.CHUNK_EXTRAS}

        record = self.finish(run)
        rows = {row["path"]: row for row in record["files"]}
        self.assertEqual(set(rows), self.bin.keys() | self.CHUNK_EXTRAS.keys())
        for name, data in self.CHUNK_EXTRAS.items():
            self.assertFalse((run / name).exists())
            self.assertEqual(rows[name]["sha256"], hashlib.sha256(data).hexdigest())
            self.assertEqual(object_path(self.root, rows[name], chunk=True).read_bytes(), data)
        for name, data in local.items():
            self.assertEqual((run / name).read_bytes(), data)

        self.assertEqual(restore_client(self.root, run)["restored"], len(rows))
        for name, data in self.CHUNK_EXTRAS.items():
            dest = run / name
            self.assertEqual(dest.read_bytes(), data)
            self.assertEqual(dest.stat().st_mtime_ns, times[name])
            self.assertEqual(dest.stat().st_nlink, 1)
        self.assertFalse((run / GUARD).exists())

    def test_rearchive_appends_chunk_assets_without_replacing_old_rows(self):
        run, old = self.old_chunk_archive("old")
        old.update(restore_command="original restore command", review_note="keep this metadata")
        write_json(run / GUARD, old)
        write_json(run / PIN, {"schema": 1, "kind": "probe-input-pin"})
        self.assertEqual(retire(self.root, run)["status"], "protected")
        self.assertTrue(all((run / name).is_file() for name in self.CHUNK_EXTRAS))

        result = retire(self.root, run, release_pin=True)
        record = json.loads((run / GUARD).read_text())
        self.assertEqual(result["files"], len(old["files"]) + len(self.CHUNK_EXTRAS))
        self.assertEqual(record["files"][:len(old["files"])], old["files"])
        for key in ("kind", "fixture", "schema", "restore_command", "review_note"):
            self.assertEqual(record[key], old[key])
        self.assertEqual(record["input_bytes"], old["input_bytes"] + sum(map(len, self.CHUNK_EXTRAS.values())))
        self.assertFalse((run / PIN).exists())
        self.assertEqual((run / "mods/probe.jar").read_bytes(), b"diagnostic")
        self.assertTrue(all(not (run / name).exists() for name in self.CHUNK_EXTRAS))
        marker = (run / GUARD).read_bytes()
        self.assertEqual(retire(self.root, run)["files"], result["files"])
        self.assertEqual((run / GUARD).read_bytes(), marker)
        restore_client(self.root, run)
        for name, data in {**self.bin, **self.CHUNK_EXTRAS, "mods/probe.jar": b"diagnostic"}.items():
            self.assertEqual((run / name).read_bytes(), data)

    def test_rearchive_keeps_inputs_if_old_object_is_bad_or_guard_publication_fails(self):
        run, old = self.old_chunk_archive("old-object")
        marker = (run / GUARD).read_bytes()
        obj = object_path(self.root, old["files"][0])
        data = obj.read_bytes()
        obj.write_bytes(bytes(v ^ 1 for v in data))  # Same size; SHA check must fail.
        with self.assertRaisesRegex(ValueError, "archive content differs"):
            retire(self.root, run)
        self.assertEqual((run / GUARD).read_bytes(), marker)
        self.assertTrue(all((run / name).read_bytes() == data for name, data in self.CHUNK_EXTRAS.items()))

        obj.write_bytes(data)
        with patch("runtime_inputs._atomic", side_effect=OSError("no marker write")):
            with self.assertRaisesRegex(OSError, "no marker write"):
                retire(self.root, run)
        self.assertEqual((run / GUARD).read_bytes(), marker)
        self.assertTrue(all((run / name).read_bytes() == data for name, data in self.CHUNK_EXTRAS.items()))
        retire(self.root, run)
        self.assertTrue(all(not (run / name).exists() for name in self.CHUNK_EXTRAS))

    def test_restore_preflights_extra_conflict_and_out_of_scope_row(self):
        run = self.fixture("extra-conflict")
        self.put_files(run, self.CHUNK_EXTRAS)
        record = self.finish(run)
        dest = run / "shaderpacks/render.zip"
        dest.write_bytes(b"edited")
        with self.assertRaisesRegex(ValueError, "archive content differs"):
            restore_client(self.root, run)
        self.assertEqual(dest.read_bytes(), b"edited")
        self.assertTrue((run / GUARD).is_file())
        self.assertFalse((run / "mods/vendor.jar").exists())

        dest.unlink()
        row = next(row for row in record["files"] if row["path"] == "shaderpacks/render.zip")
        for name in ("shaderpacks/nested/render.zip", "shaderpacks/../render.zip", "shaderpacks/NUL.zip"):
            with self.subTest(name=name):
                row["path"] = name
                write_json(run / GUARD, record)
                with self.assertRaisesRegex(ValueError, "invalid archived input"):
                    restore_client(self.root, run)
                self.assertTrue((run / GUARD).is_file())
                self.assertFalse((run / "mods/vendor.jar").exists())

    def test_chunk_does_not_archive_or_accept_hardlinked_extra(self):
        run = self.fixture("extra-hardlink")
        target = run / "shaderpacks/render.zip"
        outside = self.root / "input.zip"
        outside.write_bytes(b"shader")
        target.unlink()
        os.link(outside, target)
        record = self.finish(run)
        self.assertNotIn("shaderpacks/render.zip", {row["path"] for row in record["files"]})
        self.assertEqual(target.read_bytes(), b"shader")
        target.unlink()
        target.write_bytes(b"shader")
        retire(self.root, run)
        os.link(outside, target)
        with self.assertRaisesRegex(ValueError, "expected an independent file"):
            restore_client(self.root, run)
        self.assertTrue((run / GUARD).exists())
        self.assertEqual(outside.read_bytes(), b"shader")

    def test_photon_windows_names_and_review_assets_and_fps_layout(self):
        p = self.fixture("photon", "photon-waving-9chunks-20261029/client-probe/runs")
        self.finish(p)
        self.assertFalse((p/"mods/vendor.jar").exists())
        self.assertEqual((p/"mods/probe.jar").read_bytes(), b"diagnostic")
        self.assertEqual((p/"shaderpacks/render.zip").read_bytes(), b"shader")
        fps = self.fixture("trial", "custom-physics/runs")
        self.put_files(fps, self.CHUNK_EXTRAS)
        receipt = fps / "input-receipt.json"
        hashes = json.loads(receipt.read_text())
        hashes["files_sha256"].update({name: hashlib.sha256(data).hexdigest() for name, data in self.CHUNK_EXTRAS.items()})
        write_json(receipt, hashes)
        self.finish(fps)
        for name, data in self.CHUNK_EXTRAS.items():
            self.assertEqual((fps / name).read_bytes(), data)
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
        old, _ = self.old_chunk_archive("old-extra-master")
        marker = (old / GUARD).read_bytes()
        write_json(archive / "extra-files.json", {"references":{"zip":["build/chunk-profile/old-extra-master/shaderpacks/render.zip", 6, 0]}})
        self.assertEqual(retire(self.root, old)["status"], "protected")
        self.assertEqual((old / GUARD).read_bytes(), marker)
        self.assertEqual((old / "shaderpacks/render.zip").read_bytes(), b"shader")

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
