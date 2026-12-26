"""Fail-closed checks for RPG builds. No launcher, runtime or installed files needed."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

if __package__:
    from . import build_rpg_compat as compat
else:
    import build_rpg_compat as compat


class CompatibilityTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.targets = {key.replace(".", "/") + ".class": b"old"
                        for key in compat.TARGETS if key.startswith(compat.PREFIX)}
        self.baseline = self.jar("baseline", self.targets)

    def jar(self, filename, entries):
        path = self.directory / (filename + ".jar")
        with ZipFile(path, "w") as jar:
            for name, value in entries.items():
                jar.writestr(name, value)
        return path

    def test_reject_changed_call_target(self):
        entries = self.targets.copy()
        entries[next(iter(entries))] = b"changed"
        with self.assertRaisesRegex(ValueError, "RPG target changed"):
            compat.review(self.baseline, self.jar("other", entries))

    def test_reject_missing_class(self):
        with self.assertRaisesRegex(ValueError, "Missing TD entries"):
            compat.review(self.baseline, self.jar("missing", {}))

    def test_reject_unknown_additions_even_when_targets_match(self):
        with self.assertRaisesRegex(ValueError, "Review TD changes"):
            compat.review(self.baseline, self.jar("other", {**self.targets, "extra.class": b"new"}))

    def test_reject_unknown_baseline_before_compilation(self):
        with patch.object(compat, "MODS", self.directory):
            self.jar(compat.TD.removesuffix(".jar"), self.targets)
            with self.assertRaisesRegex(ValueError, "Unexpected baseline"):
                compat.build(self.baseline, None)


if __name__ == "__main__":
    unittest.main()
