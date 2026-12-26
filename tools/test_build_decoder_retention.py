"""The standalone retention experiment only accepts the reviewed three-input binding."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

if __package__:
    from . import build_decoder_retention as trial
else:
    import build_decoder_retention as trial


class DecoderRetentionBuildTest(unittest.TestCase):
    old = {"terrain": "1" * 64, "rpg": "2" * 64, "lane": "3" * 64}
    new = {"terrain": "4" * 64, "rpg": "5" * 64, "lane": "6" * 64}

    @staticmethod
    def gate(pins):
        return b"\xca\xfe\xba\xbe" + b"unchanged prefix" + b"".join(
            b"\x01\x00\x40" + value.encode("ascii") for value in pins.values()
        ) + b"unchanged control flow"

    def test_rebinds_only_the_three_constants(self):
        rebound = trial.rebind_gate(self.gate(self.old), self.old, self.new)
        self.assertEqual(rebound, self.gate(self.new))

    def test_rejects_duplicate_or_missing_constants(self):
        duplicate = self.gate(self.old) + b"\x01\x00\x40" + self.old["lane"].encode("ascii")
        with self.assertRaisesRegex(ValueError, "Expected one original.*lane"):
            trial.rebind_gate(duplicate, self.old, self.new)
        missing = self.gate({name: pin for name, pin in self.old.items() if name != "rpg"})
        with self.assertRaisesRegex(ValueError, "Expected one original.*rpg"):
            trial.rebind_gate(missing, self.old, self.new)

    def test_rejects_compiled_changes_beyond_pins_and_copies_the_payload(self):
        with TemporaryDirectory() as scratch:
            template = Path(scratch) / "template.jar"
            candidate = Path(scratch) / "candidate.jar"
            with ZipFile(template, "w") as jar:
                jar.writestr(trial.GATE, self.gate(self.old))
                jar.writestr(trial.CONFIG, b"reviewed config")
                jar.writestr("dev/decoderretention/RetentionOrder.class", b"reviewed implementation")
            with self.assertRaisesRegex(ValueError, "Compiled gate differs"):
                trial.write_trial(template, candidate, self.gate(self.new) + b"changed", self.old, self.new)
            self.assertFalse(candidate.exists())
            trial.write_trial(template, candidate, self.gate(self.new), self.old, self.new)
            with ZipFile(candidate) as jar:
                self.assertEqual(jar.read(trial.GATE), self.gate(self.new))
                self.assertEqual(jar.read(trial.CONFIG), b"reviewed config")
                self.assertEqual(jar.read("dev/decoderretention/RetentionOrder.class"), b"reviewed implementation")

    def test_wrong_installed_digest_stops_before_java(self):
        with TemporaryDirectory() as scratch:
            baseline = Path(scratch)
            (baseline / trial.compat.TD).write_bytes(b"different installed TD")
            with patch.object(trial.compat, "MODS", baseline), patch.object(trial.subprocess, "run") as java:
                with self.assertRaisesRegex(ValueError, "Input SHA-256 differs"):
                    trial.build(baseline / "candidate.jar", baseline / "rpg-pair", baseline / "jdk")
                java.assert_not_called()


if __name__ == "__main__":
    unittest.main()
