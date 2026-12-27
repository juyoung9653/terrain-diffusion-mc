import hashlib
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import holdout as h


class HoldoutTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.seed = -9007199254740993
        self.origin = (-64, -64)
        self.plan = dict(seed=str(self.seed), profiles=[1], terrain=[], seams=False,
                         coarse=[dict(name="continent", x=-64, z=-64, size=128)])
        self.output = self.root / "chosen.json"
        n = 128 ** 2
        self.mean = [170.] * n
        self.p5 = [165.] * n
        for row, col, height, relief in ((8, 8, 2500, 740), (8, 9, 3100, 900), (8, 50, 2900, 820),
                                        (42, 9, 900, 420), (75, 10, 1250, 560),
                                        (45, 65, 230, 55), (87, 62, 450, 80),
                                        (35, 95, 25, 100), (110, 95, -2200, 400)):
            i = row * 128 + col
            self.mean[i], self.p5[i] = height, height - relief
        for row in range(128):
            for col in range(96, 128):
                self.mean[row * 128 + col] = -2200
                self.p5[row * 128 + col] = -2600
        self.write()

    def write(self, climate=25):
        raw = struct.pack(">65536f", *self.mean, *self.p5, *([climate] * 32768))
        (self.root / h.FILE).write_bytes(raw)
        (self.root / "plan.json").write_text(json.dumps(self.plan), encoding="utf8")
        (self.root / "run.json").write_text(json.dumps(dict(
            summary="coarse continent 1\nbackend fixture native meters=30.0 halo=16\n",
            results={h.FILE: hashlib.sha256(raw).hexdigest()})), encoding="utf8")

    def test_complete_spread_centres_and_no_overwrite(self):
        p = h.freeze(self.root, self.seed, self.origin, self.output)
        self.assertEqual(p["profiles"], [1, 3])
        self.assertTrue(p["seams"] and p["selection"]["coreReady"])
        self.assertEqual(p["selection"]["missing"], [])
        self.assertEqual(len(p["terrain"]), 8)
        first = p["terrain"][0]
        self.assertEqual((first["x"], first["z"], first["size"]), (-56 * 256 - 64, -56 * 256 - 64, 384))
        for i, a in enumerate(p["terrain"]):
            for b in p["terrain"][:i]:
                self.assertGreaterEqual((a["x"] - b["x"]) ** 2 + (a["z"] - b["z"]) ** 2, 4096 ** 2)
        self.write(climate=-12)
        q = h.freeze(self.root / h.FILE, self.seed, self.origin, self.root / "repeat.json")
        self.assertEqual(p["terrain"], q["terrain"])
        with self.assertRaises(FileExistsError):
            h.freeze(self.root, self.seed, self.origin, self.output)
        self.assertEqual(json.loads(self.output.read_text("utf8")), p)

    def test_shortage_preserves_criteria(self):
        self.mean[8 * 128 + 50] = 150
        _, result = h.choose(self.mean, self.p5, self.origin)
        self.assertTrue(result["coreReady"])
        self.assertEqual(result["missing"], ["mountain_high_2"])
        self.assertEqual(result["slots"][3]["separated"], 0)
        self.mean[45 * 128 + 65] = 0
        _, result = h.choose(self.mean, self.p5, self.origin)
        self.assertFalse(result["coreReady"])
        self.assertIn("plain_2", result["missing"])

    def test_wrong_seed_origin_hash_grid_and_profiles(self):
        with self.assertRaises(ValueError):
            h.read_grid(self.root, self.seed + 1, self.origin)
        with self.assertRaises(ValueError):
            h.read_grid(self.root, self.seed, (-63, -64))
        (self.root / h.FILE).write_bytes(bytes(65536 * 4))
        with self.assertRaises(ValueError):
            h.read_grid(self.root, self.seed, self.origin)
        self.plan["profiles"] = [1, 3]
        self.write()
        with self.assertRaises(ValueError):
            h.read_grid(self.root, self.seed, self.origin)
        self.plan["profiles"] = [1]
        self.plan["coarse"][0]["size"] = 127
        self.write()
        with self.assertRaises(ValueError):
            h.read_grid(self.root, self.seed, self.origin)


if __name__ == "__main__":
    unittest.main()
