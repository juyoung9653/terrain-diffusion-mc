"""Small offline regression tests. All files and links live in a disposable project fixture."""
from datetime import datetime, timezone
import hashlib
from pathlib import Path
import shutil
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from chunk_profile import archive_trial as trial
from chunk_profile import compare_rpg as saved
from chunk_profile import test_compare_rpg as synthetic


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=saved.ROOT / "build")))
        self.work = root / "mock-profiles"
        self.path = self.work / "new"
        self.world = self.path / saved.WORLD
        self.source = root / "instance/saves/player"
        self.source.mkdir(parents=True)
        self.enterContext(patch.object(saved, "WORK", self.work))
        self.enterContext(patch.object(saved, "STREAMS_SHA", hashlib.sha256(b"pre218").hexdigest()))
        self.enterContext(patch.object(trial.psutil, "pid_exists", return_value=False))
        synthetic.fixture(self.path)
        shutil.copyfile(self.world / "level.dat", self.source / "level.dat")
        self.original = (self.source / "level.dat").read_bytes()
        self.update("input-manifest", source=str(root / "instance"), source_world=str(self.source))
        self.update("process", wetland_spatial_audit=False, start_epoch=time.time(), runtime={"test":True})
        receipt = saved.read(self.path / "receipt.json")
        receipt["phases"][0]["startedUtc"] = datetime.now(timezone.utc).isoformat()
        synthetic.put(self.path / "receipt.json", receipt)
        self.update("launch-result", receipt=receipt, thread_dump_requests=[])
        (self.path / "logs/launcher.log").write_text("All dimensions are saved\n")
        (self.world / "entities").mkdir()
        (self.world / "entities/sentinel.dat").write_bytes(b"fixture")
        (self.world.parent / "untouched").mkdir()
        (self.world.parent / "untouched/file").write_bytes(b"other save")

    def update(self, name, **fields):
        file = self.path / (name + ".json")
        synthetic.put(file, dict(saved.read(file), **fields))

    def tearDown(self):
        self.assertEqual((self.source / "level.dat").read_bytes(), self.original)
        self.assertEqual((self.world.parent / "untouched/file").read_bytes(), b"other save")
        self.assertTrue((self.path / "receipt.json").is_file())

    def rejected(self):
        with self.assertRaises((OSError,ValueError)):
            trial.finish(self.path)
        self.assertEqual((self.world / "entities/sentinel.dat").read_bytes(), b"fixture")

    def test_matching_export_removes_only_copy(self):
        chunk = saved.raw_chunk(self.world, *synthetic.COORD)
        graph = (self.world / synthetic.SRN).read_bytes()
        records = saved.provenance(self.path)
        result = trial.finish(self.path)
        self.assertTrue(result["world_removed"])
        self.assertEqual(result["status"], "verified")
        self.assertFalse(self.world.exists())
        self.assertFalse(list(self.world.parent.glob(".retiring-*")))
        self.assertEqual(saved.provenance(self.path), records)
        _, _, _, coords, restored = saved.load_run(self.path)
        self.assertEqual(coords, [tuple(synthetic.COORD)])
        self.assertEqual(restored.chunk(coords[0]), chunk)
        self.assertEqual(restored.networks, {synthetic.SRN:graph})
        with self.assertRaises((OSError,ValueError)):
            trial.finish(self.path)

    def test_stale_running_or_restart(self):
        with patch.object(trial.psutil, "pid_exists", return_value=True):
            self.rejected()
        self.update("process", restart=True)
        self.rejected()
        self.update("process", restart=False, start_epoch=1)
        self.rejected()
        self.update("process", start_epoch=time.time())
        (self.path / "restart-input-manifest.json").touch()
        self.rejected()
        self.assertFalse((self.path / saved.ARCHIVE).exists())

    def test_reject_original_path_or_alias(self):
        for target in (self.source, self.path / "saves" / "..", self.work.parent):
            with self.assertRaises((OSError,ValueError)):
                trial.finish(target)
        self.update("input-manifest", source=str(self.path), source_world=str(self.world))
        self.rejected()

    def test_reject_hardlink(self):
        (self.world / "linked.dat").hardlink_to(self.source / "level.dat")
        self.rejected()
        self.assertFalse((self.path / saved.ARCHIVE).exists())

    def test_reject_directory_redirection(self):
        # Exercise the Windows reparse guard even on hosts without symlink privileges.
        folder = self.world / "entities"
        original = Path.lstat
        def tagged(entry):
            info = original(entry)
            if entry != folder:
                return info
            from types import SimpleNamespace
            return SimpleNamespace(st_mode=info.st_mode, st_file_attributes=trial.stat.FILE_ATTRIBUTE_REPARSE_POINT)
        with patch.object(Path, "lstat", tagged):
            self.rejected()

    def test_existing_archive_untouched(self):
        file = self.path / (saved.RIVER_ARCHIVE + ".sha256")
        file.write_bytes(b"existing")
        self.rejected()
        self.assertEqual(file.read_bytes(), b"existing")
        self.assertFalse((self.path / saved.ARCHIVE).exists())

    def test_receipt_and_chunk_validation(self):
        self.update("launch-result", passed=False)
        self.rejected()
        self.update("launch-result", passed=True)
        synthetic.save_chunk(self.path, status="carvers")
        self.rejected()
        self.assertFalse((self.path / saved.ARCHIVE).exists())

    def test_different_but_valid_archive_restores_original(self):
        original = saved.export_saved
        def substitute(path, **options):
            result = original(path, **options)
            # Independently valid archive of a different shape at the same coordinate.
            for filename in (saved.ARCHIVE, saved.CHECKSUM):
                (path / filename).unlink()
            info = saved.save_zip(path, saved.ARCHIVE, "rpg-saved-chunks-1",
                                  {"level.dat":self.original, saved.chunk_name(synthetic.COORD):synthetic.chunk(level="3")})
            return {**result, **info}
        with patch.object(saved, "export_saved", substitute):
            self.rejected()
        self.assertFalse(list(self.world.parent.glob(".retiring-*")))

    def test_changed_world_after_export(self):
        original = saved.export_saved
        def changed(path, **options):
            result = original(path, **options)
            (self.world / "new.dat").write_bytes(b"late write")
            return result
        with patch.object(saved,"export_saved",changed):
            self.rejected()
        self.assertEqual((self.world / "new.dat").read_bytes(), b"late write")


if __name__ == "__main__":
    unittest.main()
