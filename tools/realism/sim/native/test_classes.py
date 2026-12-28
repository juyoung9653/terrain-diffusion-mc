"""CPU-only checks for the compiled code shared by the three simulation stages."""
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from tools.realism.sim.forest import run as trees
from tools.realism.sim.geology import fresh as geology
from tools.realism.sim.native import run as native


class SharedClassesTest(unittest.TestCase):
    def test_class_path_is_read_only_and_only_available_during_session(self):
        session = native.WarmSession()
        self.assertIsNone(session.classes)
        with self.assertRaises(AttributeError):
            session.classes = Path("detached")
        with tempfile.TemporaryDirectory() as tmp:
            session._work = Path(tmp)
            session._proc = SimpleNamespace(returncode=None)
            self.assertEqual(session.classes, session._work)
            session._proc.returncode = 0
            self.assertIsNone(session.classes)

    def test_every_compiled_source_has_one_fingerprint_entry(self):
        files = native._sources()
        self.assertEqual(len(files), len({f.name for f in files}))
        self.assertTrue(set(geology.SOURCE_FILES).issubset(files))
        self.assertTrue(set(trees.sources(fresh=True)).issubset(files))

    def test_classes_skip_only_compilation(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            shared = work / "classes"
            source = work / "forest.bin"
            with patch.object(subprocess, "run", return_value=SimpleNamespace(stdout=b"blocks")) as run, \
                    patch.object(subprocess, "check_output", return_value="plants") as output:
                self.assertEqual(geology._generate(b"window", classes=shared), b"blocks")
                rows, _ = trees._simulate(work, source, [1.0], fresh=True, classes=shared)
                self.assertEqual(list(rows), ["plants"])
                self.assertEqual(run.call_count, 1)
                self.assertEqual(output.call_count, 1)
                self.assertEqual(run.call_args.kwargs["input"], b"window")
                for call in (run.call_args, output.call_args):
                    args = call.args[0]
                    self.assertEqual(args[0].stem, "java")
                    self.assertIn(str(shared), str(args[args.index("-cp")+1]))
                self.assertIn(source, output.call_args.args[0])
