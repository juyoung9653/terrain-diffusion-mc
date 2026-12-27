"""Synthetic production trees and reports only. No Java or Minecraft calls."""
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
from tools.realism.nature import iterate
from build_evidence import source_fingerprint


class IterationTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.eco = self.root / iterate.PREFIX
        self.eco.mkdir(parents=True)
        for name in ("EcoTreesFeature", "ForestLayers", "Understory", "StandClimate",
                     "EcoSurfaceFeature", "EcoWetlandGroundcoverFeature", "Caves"):
            (self.eco / (name + ".java")).write_text("original")
        self.report = self.root / "report.json"
        self.base = self.root / "baseline.json"
        self.data = dict(schema=1, current=dict(sourceFingerprint=source_fingerprint(self.root), artifactSha256="a"*64),
                         census=dict(fullChunks=1, outsidePalette={}),
                         terrain=dict(matchedTiles=1, changedHeight=0, changedRunoffTiles=0),
                         caves=[dict(x=i, y=10, z=0, surfaceY=45, biome=b, block="minecraft:air")
                                for i, b in enumerate(iterate.CAVE_IDS)])
        self.report.write_text(json.dumps(self.data))
        self.runner = self.enterContext(patch.object(iterate.run, "main"))
        self.enterContext(patch.object(iterate, "ROOT", self.root))
        self.enterContext(redirect_stdout(io.StringIO()))

    def call(self, *args):
        with patch.object(sys, "argv", ["iterate", str(self.base), *args]):
            return iterate.main()

    def test_record_skip_plan_and_select(self):
        self.assertEqual(self.call("--record", str(self.report)), 0)
        self.assertEqual(self.call(), 0)
        for name in ("EcoTreesFeature", "ForestLayers", "Understory"):
            (self.eco / (name + ".java")).write_text("changed")
        self.assertEqual(self.call("--plan"), 0)
        self.runner.assert_not_called()
        self.assertEqual(self.call(), 0)
        self.runner.assert_called_once_with(["CanopyPolicyTest", "NatureTest", "UnderstoryTest"],
                                            sorted(iterate.GAME - {iterate.PREFIX + "EcoGroundcoverFeature.java"}),
                                            "a"*64)

    def test_pure_change_and_missing_game_dependency(self):
        self.call("--record", str(self.report))
        (self.eco / "Understory.java").write_text("changed")
        self.assertEqual(self.call(), 0)
        self.runner.assert_called_once_with(["UnderstoryTest"], [], "a"*64)
        (self.eco / "ForestLayers.java").write_text("changed")
        self.runner.side_effect = RuntimeError("미검증")
        with patch.object(sys, "stderr", io.StringIO()) as error:
            self.assertEqual(self.call(), 3)
            self.assertIn("미검증", error.getvalue())

    def test_mixed_new_or_removed_files(self):
        self.call("--record", str(self.report))
        (self.eco / "ForestLayers.java").write_text("changed")
        for name in ("EcoSurfaceFeature", "EcoWetlandGroundcoverFeature", "StandClimate", "Caves"):
            path = self.eco / (name + ".java")
            path.write_text("changed")
            self.assertEqual(self.call(), 2)
            path.write_text("original")
        (self.eco / "PlantHabitat.java").write_text("new")
        self.assertEqual(self.call(), 2)
        (self.eco / "PlantHabitat.java").unlink()
        (self.eco / "Understory.java").unlink()
        self.assertEqual(self.call(), 2)
        self.runner.assert_not_called()

    def test_reject_stale_or_failed_report(self):
        files = {p.relative_to(self.root).as_posix(): iterate.sha256(p)
                 for p in iterate.production_files(self.root)}
        for row, key, value in [(self.data["current"], "sourceFingerprint", "wrong"),
                                (self.data["terrain"], "changedHeight", 1),
                                (self.data["terrain"], "changedRunoffTiles", 1),
                                (self.data["census"], "outsidePalette", {"other": 3}),
                                (self.data["caves"][0], "block", "minecraft:stone"),
                                (self.data, "caves", [])]:
            with patch.dict(row, {key: value}):
                self.report.write_text(json.dumps(self.data))
                with self.assertRaises(ValueError):
                    iterate.record(self.base, self.report, files)
                self.assertFalse(self.base.exists())


if __name__ == "__main__":
    unittest.main()
