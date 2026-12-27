"""Unit tests and optional regression checks on finished saved-world evidence."""
import hashlib
import math
from pathlib import Path
import struct
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
from tools.realism.compare import profiles as p


class Column:
    def __init__(self, names):
        self.names = {y: "minecraft:" + name for y, name in names.items()}

    def state(self, x, y, z):
        return self.names.get(y, "minecraft:air"), False

    def _chunk(self, cx, cz):
        sections = {}
        for y, name in self.names.items():
            palette, values = sections.setdefault(y // 16, ({0: ("minecraft:air", False)}, [0] * 4096))
            values[(y & 15) * 256 + 255] = len(palette)
            palette[len(palette)] = (name, False)
        return sections


class TestProfiles(unittest.TestCase):
    def test_negative_line_and_extension(self):
        sight = dict(id="s", x=-3, z=5, target=[-12.5, 200, 2.5])
        target, points = p.line(sight)
        self.assertEqual(points[0], (-3, 5, 0))
        self.assertEqual(points[target][:2], (-13, 2))
        self.assertAlmostEqual(points[target][2], math.hypot(10, 3), places=4)
        self.assertEqual(points[-1][:2], (-15, 1))
        self.assertEqual(len(points), len(set(x for x, z, d in points)))

    def test_saved_surface(self):
        def top(names):
            return p.surface(Column(names), -1, -1)
        self.assertEqual(top({}), (None, None))
        self.assertEqual(top({47: "clay", 48: "water", 49: "lily_pad"}), (48, "minecraft:water"))
        self.assertEqual(top({47: "stone", 48: "snow"}), (48, "minecraft:snow"))
        self.assertEqual(top({47: "grass_block", 48: "oak_log", 55: "spruce_leaves", 56: "snow",
                              60: "stone_bricks", 61: "oak_slab"}), (47, "minecraft:grass_block"))
        self.assertTrue(p.natural("terrain_slabs:terrain_tuff_slab"))
        self.assertFalse(p.natural("minecraft:white_glazed_terracotta"))

    def test_hash_signed_meters_and_partial_coverage(self):
        raw = struct.pack(">4f", -124.5, 29.99, 30, 60)
        window = dict(name="s", x=-22, z=5, size=2)
        hashes = {"s-1.f32": hashlib.sha256(raw).hexdigest()}
        points = [(-22, 5, 0), (-21, 5, 1), (-22, 6, 2), (-21, 6, 3), (-20, 6, 4)]
        with patch.object(Path, "read_bytes", return_value=raw):
            self.assertEqual(p.model_line(Path("."), hashes, window, 1, points), [62, 62, 63, 64, None])
            with self.assertRaises(ValueError):
                p.model_line(Path("."), {"s-1.f32": "wrong"}, window, 1, points)

    def test_only_paired_columns_affect_statistics(self):
        samples = [(62, "water"), (63, "rock"), (252, "ice"), (100, "rock"), (None, None)]
        row = p.summary(samples, [62, 62, 220, None, 70], [0, 1, 3])
        self.assertEqual([row[k] for k in ("min", "max", "relief", "count")], [62, 100, 38, 3])
        self.assertEqual(row["surfaces"], {"water": 1, "rock": 2})
        self.assertEqual((row["modelCount"], row["mae"]), (2, .5))
        empty = p.summary(samples, [None] * 5, [])
        self.assertIsNone(empty["relief"])
        self.assertIsNone(empty["mae"])

    def test_prior_fixture(self):
        run = p.ROOT / "build/chunk-profile/realism-photos-a"
        if not (run / "saves/chunk-profile/level.dat").exists():
            self.skipTest("Prior saved photo fixture unavailable")
        review = p.read(run / "receipt.json")["biomeVisualReview"]
        world = p.SavedWorld(p.world_path(run, 3, review["seed"]))
        for site in review["sites"]:
            column = site["settledColumn"]
            actual = p.surface(world, column["x"], column["z"])
            expected = "minecraft:water" if column["waterDepth"] else column["bedBlock"]
            self.assertEqual(actual, (column["groundY"] + column["waterDepth"], expected))
        self.assertTrue(world.stable())
        with self.assertRaises(ValueError):
            p.world_path(run, 1, review["seed"])


if __name__ == "__main__":
    unittest.main()
