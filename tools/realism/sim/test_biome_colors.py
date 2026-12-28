from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from tools.realism.sim import biome_colors


class BiomeColorsTest(unittest.TestCase):
    def test_land_tints_keep_ids(self):
        palette = biome_colors.colors(["desert", "ocean", "steppe"])
        self.assertEqual(palette[0], {})
        self.assertEqual(palette[1], dict(grass=[190, 182, 109], foliage=[150, 156, 80], water=[63, 118, 228]))
        self.assertEqual(palette[2], {})
        self.assertEqual(palette[3]["grass"], [170, 164, 95])

    def test_only_local_files_and_valid_rgb(self):
        with tempfile.TemporaryDirectory() as td:
            folder = Path(td) / "ecology"
            folder.mkdir()
            (folder.parent / "outside.json").write_bytes(b'{"effects":{"water_color":255}}')
            (folder / "test.json").write_bytes(
                b'{"effects":{"grass_color":0,"foliage_color":true,"water_color":16777216}}')
            with patch.object(biome_colors, "BIOMES", folder):
                palette = biome_colors.colors(["../outside", r"..\outside", "test", "test.json", "bad:id"])
            self.assertEqual(palette, [{}, {}, {}, {"grass": [0, 0, 0]}, {}, {}])
