"""Fast in-memory checks. Run with python -B tools/realism/evidence/test_scan.py."""
import struct
import unittest
from unittest.mock import patch

try:
    from . import scan
except ImportError:
    import scan
from tools.ecology.compare_saved_vegetation import Chunk, Section, decode_chunk


VARIANT = "excavated_variants:excavated_variants__create_zinc_ore__excavated_variants__create_limestone"


def sample():
    # Negative section. At (-1,-1) a two-deep pond has a leaf overhead, while
    # at (-2,-1) the water is covered by terrain and cannot be surface water.
    names = ("minecraft:air", "minecraft:stone", "minecraft:water", "minecraft:oak_leaves",
             VARIANT, "create:deepslate_zinc_ore", "create:limestone", "minecraft:short_grass",
             "minecraft:oak_log", "minecraft:ice", "minecraft:iron_ore", "minecraft:gold_ore",
             *sorted(scan.MINERALS))
    values = [1] * 256 + [0] * (4096 - 256)
    values[:5] = [4, 4, 5, 6, 10]
    values[5:8] = [12, 13, 14]
    values[256:259] = [7, 8, 9]
    values[256 + 254:256 + 256] = [2, 2]
    values[512 + 254:512 + 256] = [1, 2]
    values[1024 + 255] = 3
    grid = [0] * 64
    grid[15] = 1
    section = Section(names, tuple(values), ("minecraft:plains", "terralith:alpine_grove"), tuple(grid))
    return Chunk({-1: section})


class ScanTest(unittest.TestCase):
    def test_full_only(self):
        # A named root compound containing just Status.
        status = b"minecraft:features"
        nbt = b"\x0a\x00\x00\x08\x00\x06Status" + struct.pack(">H", len(status)) + status + b"\x00"
        self.assertIsNone(decode_chunk(nbt))
        with patch.object(scan, "WorldReader") as reader:
            reader.return_value.chunk.side_effect = lambda x, z: sample() if (x, z) == (-1, -1) else None
            result = scan.scan(None, [{"id": "a", "x": -1, "z": -1}], 1, {(-1, -1): -14, (81, 99): 100})
            self.assertEqual((result["requestedChunks"], result["fullChunks"]), (9, 1))
            self.assertEqual(len(result["sites"]["a"]["missingOrNotFull"]), 8)
            self.assertFalse(result["lakeCenters"][1]["full"])
            self.assertFalse(result["lakeCenters"][1]["inCameraWindows"])
            self.assertEqual(result["lakeCenters"][0]["blockAtPlannedY"], "minecraft:water")
            self.assertEqual(result["sites"]["a"]["camera"]["surfaceY"], -14)
            counts = result["totals"]
            self.assertEqual(counts["surface"], {"other": 254, "ice": 1, "water": 1, "unknown": 0})
            self.assertEqual(counts["waterY"], {-14: 1})
            self.assertEqual(counts["belowZero"]["water"], 3)
            self.assertEqual(sum(counts["belowZero"].values()), 4096)
            self.assertEqual(counts["biomeCells"]["terralith:alpine_grove"], 1)
            self.assertEqual(counts["surfaceBiomes"]["terralith:alpine_grove"], 16)
            self.assertEqual(counts["oreMaterial"], {"zinc": 3, "iron": 1})
            self.assertEqual(counts["excavatedMaterial"], {"zinc": 2})
            self.assertEqual(counts["oreNamespace"], {"create": 1, "excavated_variants": 2, "minecraft": 1})
            self.assertEqual(counts["minerals"], dict.fromkeys(scan.MINERALS, 1))
            self.assertEqual(counts["createStone"]["create:limestone"], 1)
            self.assertEqual(counts["vegetation"], {"logsAndWood": 1, "leaves": 1, "groundPlants": 1})

    def test_lake_centers(self):
        chunk = sample()
        columns = scan.tops(chunk)
        wet = scan.point_sample(chunk, columns, -1, -1, -13)
        self.assertEqual((wet["surfaceY"], wet["waterDepth"], wet["blockAtPlannedY"]), (-14, 2, "minecraft:air"))
        self.assertEqual(scan.point_sample(chunk, columns, -2, -1)["waterDepth"], 0)
        points = [{"x": -1, "z": -1, "waterY": -13}, {"x": 0, "z": 0, "waterY": 1}]
        survey = {"seed": "2", "scale": 1, "lakes": points}
        region = {(-1, -1)}
        self.assertEqual(scan.lake_points(survey, [], "2", region), {(-1, -1): -13})
        self.assertEqual(scan.lake_points(survey, [(0, 0)], "2", region), {(-1, -1): -13, (0, 0): 1})
        self.assertEqual(scan.lake_points(points, [], "2", region), {(-1, -1): -13, (0, 0): 1})
        self.assertEqual(scan.lake_points(None, [], "2", region), {})
        with self.assertRaises(ValueError):
            scan.lake_points(survey, [], "1", region)

    def test_invalid_samples(self):
        with patch.object(scan, "WorldReader") as reader:
            reader.return_value.chunk.return_value = None
            a = {"id": "a", "x": -1, "z": -1}
            with self.assertRaisesRegex(ValueError, "No FULL"):
                scan.scan(None, [a], 0, {})
            reader.return_value.chunk.return_value = sample()
            with self.assertRaisesRegex(ValueError, "overlapping"):
                scan.scan(None, [a, dict(a, id="b")], 0, {})
            reader.return_value.unchanged.return_value = False
            with self.assertRaisesRegex(ValueError, "changed"):
                scan.scan(None, [a], 0, {})


if __name__ == "__main__":
    unittest.main()
