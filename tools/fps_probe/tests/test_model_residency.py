import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from current_run import stage_model_residency


class ModelResidencyTest(unittest.TestCase):
    def test_preserve_file_bytes_and_reject_existing_negative_chunk(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            config = root / "config/terrain-diffusion-mc.properties"
            config.parent.mkdir()
            before = b"# sample\r\ninference.offload_models = false  \r\nother=true\r\n"
            config.write_bytes(before)
            staged = stage_model_residency(root, root/"before", "true", [-1, -32])
            self.assertTrue(staged["offload"])
            self.assertEqual(config.read_bytes(), before.replace(b"false", b"true"))
            self.assertEqual((root/"before/config"/config.name).read_bytes(), before)
            region = root/"saves/fps-scene/region/r.-1.-1.mca"
            region.parent.mkdir(parents=True)
            header = bytearray(4096)
            header[31*4:32*4] = bytes.fromhex("00000201")
            region.write_bytes(header)
            with self.assertRaisesRegex(ValueError, "already exists"):
                stage_model_residency(root, root/"another", "false", [-1, -32])
            self.assertFalse((root/"another").exists())

    def test_duplicate_switch_fails_before_publishing(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            config = root/"config/terrain-diffusion-mc.properties"
            config.parent.mkdir()
            data=b"inference.offload_models=false\ninference.offload_models=true\n"
            config.write_bytes(data)
            with self.assertRaisesRegex(ValueError, "one explicit"):
                stage_model_residency(root, root/"before", "true", [0, 0])
            self.assertEqual(config.read_bytes(), data)


if __name__ == "__main__":
    unittest.main()
