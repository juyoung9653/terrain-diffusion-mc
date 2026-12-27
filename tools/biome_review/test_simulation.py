"""Exercise the simulation review boundary in isolated fixtures, without a game or a build."""
from pathlib import Path
import json
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "tools"), str(ROOT)]
from biome_review import contract, presets, simulation
import build_evidence


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data), encoding="utf-8")


class SimulationReview(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.base = self.root / simulation.BASE
        self.source = self.root / sorted(simulation.ALLOWED)[0]
        self.source.parent.mkdir(parents=True)
        self.source.write_bytes(b"test baseline")
        files = {self.source.relative_to(self.root).as_posix(): contract.digest(self.source)}
        before = build_evidence.source_fingerprint(self.root)
        self.source.write_bytes(b"test candidate")
        self.current = build_evidence.source_fingerprint(self.root)
        self.report = dict(schema=1, current=dict(artifactSha256="c"*64, sourceFingerprint=before, scale=1, profile=3),
                           saved=dict(natural_biomes=True, terralith=False, biome_profile=3),
                           terrain=dict(changedHeight=0, changedRunoffTiles=0, matchedTiles=1),
                           census=dict(fullChunks=1, outsidePalette={}, counts=dict.fromkeys(presets.CAVE_IDS, 1)),
                           caves=[dict(biome=k, x=i, y=30, z=7, surfaceY=64, block="minecraft:cave_air")
                                  for i, k in enumerate(sorted(presets.CAVE_IDS))])
        write(self.base / "independent.json", self.report)
        self.baseline = dict(kind="vegetation-iteration-only-v1", files=files, sourceFingerprint=before,
                             reportSha256=contract.digest(self.base / "independent.json"), artifactSha256="c"*64)
        write(self.base / "vegetation-base.json", self.baseline)
        write(self.base / "canopy.json", {})
        self.args = {k: self.base / (k + ".json") for k in ("blocks", "forest", "relief")}
        for filename in self.args.values():
            write(filename, dict(seed="123"))
        self.args["html"] = self.base / "gallery.html"
        self.args["html"].write_text("test scene")
        self.tool = self.root / "tools/realism/preview/viewer.html"
        self.tool.parent.mkdir(parents=True)
        self.tool.write_bytes(b"original renderer")
        self.path = self.base / "review.json"
        self.decision = self.base / "decision-fixture.json"
        self.jar = self.root / "test-fixture.jar"
        self.sidecar = self.jar.with_name(self.jar.name + build_evidence.RELEASE_SUFFIX)
        # These tests isolate the release boundary from the large terrain inputs.
        renderer = SimpleNamespace(render_html=lambda *_: "test scene")
        self.enterContext(patch.dict(sys.modules, {"tools.realism.review": renderer}))
        for name in ("check_blocks", "check_forest", "check_relief"):
            self.enterContext(patch.object(simulation, name, return_value={}))
        self.manifest = simulation.prepare(self.path, root=self.root, **self.args)
        write(self.path, self.manifest)

    def fixture(self):
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("Test.class", b"fixture only")
        sha = contract.digest(self.jar)
        write(self.sidecar, dict(kind="validated-neoforge-build", schema=1, sourceFingerprint=self.current,
                                 modSha256=sha, validations=[]))
        self.row = dict(kind="player-simulation-review", schema=1, verdict="pass", decision="approve",
                        playerReply="fixture only", simulation=contract.file_ref(self.path),
                        jar=contract.file_ref(self.jar), sourceFingerprint=self.current, artifactSha256=sha)
        write(self.decision, self.row)
        return sha

    def check_release(self, sha):
        return build_evidence.check_biome_review(self.root, self.decision, releasing=True, artifact=sha)

    def test_draft_requires_no_jar_and_cannot_pass_review(self):
        self.assertFalse(self.jar.exists())
        self.assertEqual(self.manifest, simulation.verify(self.path, self.root))
        with self.assertRaises(ValueError):
            contract.validate_review(self.path, self.root)
        with self.assertRaises(ValueError):
            build_evidence.read_validation(self.path, self.current, self.root)

    def test_visual_review_cannot_replace_probe_install_or_native_history(self):
        sha = self.fixture()
        self.assertEqual(self.check_release(sha)["sourceFingerprint"], self.current)
        with self.assertRaises(ValueError):
            build_evidence.read_validation(self.decision, self.current, self.root)
        with self.assertRaisesRegex(ValueError, "validation"):
            build_evidence.verify_release(self.jar, self.root)
        with self.assertRaisesRegex(ValueError, "historical"):
            contract.validate_reviewed_baseline(self.decision, self.root, sha)
        write(presets.registry_path(self.root, sha), {})
        with self.assertRaisesRegex(ValueError, "registered"):
            self.check_release(sha)

    def test_exact_jar_and_current_sidecar(self):
        sha = self.fixture()
        with self.assertRaises(ValueError):
            self.check_release("d"*64)
        original = contract.load(self.sidecar)
        for mutation in (dict(modSha256="d"*64), dict(sourceFingerprint="f"*64), dict(kind="probe-validation")):
            write(self.sidecar, original | mutation)
            with self.assertRaises(ValueError):
                self.check_release(sha)
        write(self.sidecar, original | dict(biomeReview=self.row))
        self.check_release(sha)
        self.jar.write_bytes(b"different")
        with self.assertRaises(ValueError):
            self.check_release(sha)

    def test_explicit_reply_and_exact_review(self):
        sha = self.fixture()
        for change in (dict(playerReply=" "), dict(decision="reject"), dict(verdict="fail"),
                       dict(kind="player-biome-review"), dict(sourceFingerprint="0"*64)):
            write(self.decision, self.row | change)
            with self.assertRaises(ValueError):
                self.check_release(sha)
        write(self.decision, self.row)
        write(self.path, self.manifest | dict(coverageGaps=["missing basin"]))
        with self.assertRaises(ValueError):
            self.check_release(sha)
        with self.assertRaises(ValueError):
            simulation.verify(self.path, self.root)

    def test_renderer_source_and_files_are_bound(self):
        for ref in self.manifest["files"].values():
            path = Path(ref["path"])
            original = path.read_bytes()
            path.write_bytes(original + b" ")
            with self.assertRaises(ValueError):
                simulation.verify(self.path, self.root)
            path.write_bytes(original)
        self.tool.write_bytes(b"new renderer")
        with self.assertRaises(ValueError):
            simulation.verify(self.path, self.root)
        self.tool.write_bytes(b"original renderer")
        self.source.write_bytes(b"future candidate")
        with self.assertRaises(ValueError):
            simulation.verify(self.path, self.root)

    def test_reject_non_tree_edits_or_missing_real_cave_samples(self):
        self.report["caves"].pop()
        with self.assertRaisesRegex(ValueError, "six"):
            simulation.check_baseline(self.root, self.baseline, self.report, self.baseline["reportSha256"])
        (self.source.parent / "Other.java").write_text("other")
        with self.assertRaisesRegex(ValueError, "tree rules"):
            simulation.prepare(self.path, root=self.root, **self.args)

    def test_reject_different_html_even_when_preparing_new_manifest(self):
        self.args["html"].write_text("unrelated scene")
        with self.assertRaisesRegex(ValueError, "gallery"):
            simulation.prepare(self.path, root=self.root, **self.args)

    def test_other_biome_resources_need_new_evidence(self):
        with patch.object(contract, "changed_biome_resource_ids", return_value={"test:new-biome"}):
            with self.assertRaisesRegex(ValueError, "Other changed"):
                simulation.prepare(self.path, root=self.root, **self.args)


class SimulationData(unittest.TestCase):
    def test_exact_block_height_conversion(self):
        self.assertEqual([61, 61, 62, 62, 63, 162],
                         [simulation.ground_y(m) for m in [-1, -.01, 0, 29.99, 30, 3000]])

    def test_recomputed_forest_counts_and_unchanged_control(self):
        from tools.realism.preview import forest
        blocks = dict(seed="123", sites={name: dict(mask=[1, 1], new=dict(ground=[10, 10], forestCounts=dict(canopy=1)))
                                         for name in ("winter", "basin")})
        def view(n):
            return dict(leaves=[0, 14, 0, 1, 15, 0][:3*n], logs=[0, 11, 1],
                        stats=dict(maskCanopy=n, maskTrunk=1, expected=n, ridgeExpected=0, ridgeColumns=1))
        data = dict(kind="independent-forest-simulation", schema=1, seed="123", size=144,
                    ground="new", blocksSha256="123", inputs=dict.fromkeys(("inputSha256", "rulesSha256"), forest.digest(b"")),
                    sites=dict(winter=dict(before=view(1), after=view(2)), basin=dict(before=view(1), after=view(1))))
        with patch.object(forest, "prepare", side_effect=lambda *_: {}), patch.object(forest, "rules_files", return_value=[]):
            self.assertEqual(simulation.check_forest(data, blocks, "123")["winter"]["after"], 2)
            data["sites"]["basin"]["after"] = view(2)
            with self.assertRaisesRegex(ValueError, "control"):
                simulation.check_forest(data, blocks, "123")
            data["sites"]["basin"]["after"]["stats"]["maskCanopy"] = 1
            with self.assertRaisesRegex(ValueError, "columns"):
                simulation.check_forest(data, blocks, "123")


if __name__ == "__main__":
    unittest.main()
