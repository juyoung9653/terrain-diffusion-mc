"""Small synthetic checks for the no-game preview, with no saves, models or JDK."""
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from tools.realism import review


class PreviewTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name).resolve()
        self.enterContext(patch.object(review, "OUT", self.folder))
        self.enterContext(patch.object(review, "ROOT", self.folder))
        self.enterContext(contextlib.redirect_stdout(io.StringIO()))

    def probe(self, name, profile, day, source="current", seed=123):
        run = self.folder / "build/structure-density" / name
        (run / "world").mkdir(parents=True)
        manifest = dict(naturalProfile=profile, seed=seed, scale=1, mods=["sample.jar"],
                        sha256={review.profile_blocks.PRESET: f"preset-{profile}", "models/example": "shared"})
        (run / "input-manifest.json").write_bytes(json.dumps(manifest).encode())
        stamp = dict(success=True, processExit=0, probeStatus="success", sourceFingerprint=source,
                     command=[f"-PtdSurfaceDir={run}", "-PtdSurfaceWitness=1558,104,-148"],
                     finished=f"2026-12-{day:02}T12:00:00+00:00")
        for prefix, phase in (("fresh-", "fresh"), ("", "restart")):
            data = dict(success=True, phase=phase, naturalProfile=profile, seed=seed, scale=1,
                        geologyPoints=list(review.profile_blocks.SITES.values()), order=[phase])
            (run / (prefix + "validation-evidence.json")).write_bytes(json.dumps(stamp).encode())
            (run / "world" / f"surface-{phase}.json").write_bytes(json.dumps(data).encode())
        return run

    def test_latest_matching_pair_only_checks_direct_complete_current_probes(self):
        self.enterContext(patch.object(review, "source_fingerprint", return_value="current"))
        self.probe("old-5", 5, 1)
        self.probe("old-6", 6, 3)
        expected = self.probe("new-5", 5, 2), self.probe("new-6", 6, 4)
        self.probe("different-seed", 6, 5, seed=999)
        self.probe("nested/run", 6, 6)
        self.probe("stale-5", 5, 7, source="old")
        self.probe("stale-6", 6, 8, source="old")
        other = self.probe("different-witnesses", 6, 9)
        for prefix in ("fresh-", ""):
            path = other / (prefix + "validation-evidence.json")
            record = json.loads(path.read_bytes())
            record["command"][-1] = "-PtdSurfaceWitness=1956,75,0"
            path.write_text(json.dumps(record))
        for name, file, changes in (
                ("failed", "fresh-validation-evidence.json", dict(processExit=1)),
                ("partial", "validation-evidence.json", dict(success=False)),
                ("mixed", "fresh-validation-evidence.json", dict(sourceFingerprint="old")),
                ("trial", "world/surface-restart.json", dict(habitatRevision=1)),
                ("wrong-sites", "world/surface-fresh.json", dict(geologyPoints=[])),
                ("wrong-order", "world/surface-restart.json", dict(order=[]))):
            path = self.probe(name, 6, 9) / file
            path.write_bytes(json.dumps(json.loads(path.read_bytes()) | changes).encode())
        (self.probe("unfinished", 6, 10) / "world/surface-restart.json").write_bytes(b"{")
        self.assertEqual(review.latest_pair(), expected)

    def test_newer_unmatched_mod_or_model_does_not_hide_a_pair_or_skip_final_validation(self):
        self.enterContext(patch.object(review, "source_fingerprint", return_value="current"))
        self.probe("earlier", 6, 1)
        pair = self.probe("control", 5, 2), self.probe("candidate", 6, 3)
        mods = self.probe("other-mod", 6, 4) / "input-manifest.json"
        mods.write_bytes(json.dumps(json.loads(mods.read_bytes()) | dict(mods=["different.jar"])).encode())
        model = self.probe("other-model", 5, 5) / "input-manifest.json"
        changed = json.loads(model.read_bytes())
        changed["sha256"]["models/example"] = "different"
        model.write_bytes(json.dumps(changed).encode())
        with patch.object(review.profile_blocks, "collect", side_effect=ValueError("검사 실패")) as collect:
            with self.assertRaisesRegex(ValueError, "검사 실패"):
                review.compare_blocks(None)
            collect.assert_called_once_with(*pair)

    def test_same_3d_experiment_for_default_and_pair_without_approval(self):
        self.enterContext(patch.object(review, "source_fingerprint", return_value="current"))
        pair = self.probe("control", 5, 1), self.probe("candidate", 6, 2)
        view = dict(ground=[60]*4, material=[0]*4, plants=[0, 61, 1])
        scene = dict(seed="123", scale=1, profiles=[5, 6], sourceFingerprint="current",
                     inputs=dict(old={"run":"control"}, new={"run":"candidate"}),
                     palette=["minecraft:stone", "minecraft:fern"],
                     sites=dict(peaks=dict(x0=2, z0=3, size=2, old=view, new=view)))
        with patch.object(review.profile_blocks, "collect", return_value=scene) as collect, \
                patch.object(review, "inputs", side_effect=AssertionError("unexpected climate simulation")):
            self.assertEqual(review.main([]), 0)
            collect.assert_called_once_with(*pair)
            page, = self.folder.glob("reviews/*/review.html")
            self.assertIn("minecraft:fern", page.read_text(encoding="utf-8"))
            stamp = json.loads((page.parent / "experiment.json").read_bytes())
            self.assertNotIn("habitatRevisions", stamp)
            self.assertEqual(stamp["htmlSha256"], review.digest(page.read_bytes()))
            self.assertFalse(page.with_suffix(".json").exists())
            with patch.object(review, "latest_pair", side_effect=AssertionError("explicit pair")):
                self.assertEqual(review.main(["--pair", *map(str, pair)]), 0)
            self.assertEqual([page], list(self.folder.glob("reviews/*/review.html")))
            with patch.object(review.block_view, "render_html", return_value="updated viewer"):
                self.assertEqual(review.main([]), 0)
            self.assertEqual(len(list(self.folder.glob("reviews/*/review.html"))), 2)

    def test_explicit_habitat_pair_records_both_revisions(self):
        view = dict(ground=[60]*4, material=[0]*4)
        scene = dict(seed="123", scale=1, profiles=[6, 6], habitatRevisions=[0, 1],
                     sourceFingerprint="current", inputs={}, palette=["minecraft:stone"],
                     sites=dict(winter=dict(x0=2, z0=3, size=2, old=view, new=view)))
        with patch.object(review.profile_blocks, "collect", return_value=scene) as collect, \
                contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(review.main(["--pair", "base", "trial"]), 0)
            collect.assert_called_once_with(Path("base"), Path("trial"))
        self.assertIn("설정 6 기존 base → 설정 6 생태 개선안 trial", output.getvalue())
        record, = self.folder.glob("reviews/*/experiment.json")
        stamp = json.loads(record.read_bytes())
        self.assertEqual((stamp["profiles"], stamp["habitatRevisions"]), ([6, 6], [0, 1]))

    def test_expired_pair_is_not_a_preview_of_the_new_cliffs(self):
        self.enterContext(patch.object(review, "source_fingerprint", return_value="current"))
        self.probe("legacy-3", 3, 1)
        self.probe("legacy-4", 4, 2)
        with self.assertRaisesRegex(ValueError, "설정 5와 6"):
            review.latest_pair()

    def test_missing_or_rejected_probes_do_not_fall_back(self):
        self.enterContext(patch.object(review, "source_fingerprint", return_value="current"))
        self.enterContext(patch.object(review, "inputs", side_effect=AssertionError("unexpected climate simulation")))
        collect = self.enterContext(patch.object(review.profile_blocks, "collect", side_effect=ValueError("검사 실패")))
        for args in ([], ["--pair", "a", "b"], ["--pair", "a", "b", "--refresh", "forest"],
                     ["--pair", "a", "b", "--climate"]):
            with contextlib.redirect_stderr(io.StringIO()) as error, self.assertRaises(SystemExit) as exc:
                review.main(args)
            self.assertEqual(exc.exception.code, 2)
            self.assertIn("--pair", error.getvalue())
        collect.assert_called_once_with(Path("a"), Path("b"))
        self.assertFalse((self.folder / "reviews").exists())

    def test_rebuild_only_changed_stage_or_corrupt_output(self):
        inputs = dict.fromkeys(review.STAGES, 1)
        calls = []

        def run(name, target):
            calls.append(name)
            target.write_text(str(inputs[name]), encoding="utf-8")

        with patch.object(review, "stage_key", side_effect=lambda name, *_: inputs[name]), \
                patch.object(review, "run_stage", side_effect=run):
            review.inputs([])
            self.assertEqual(calls, list(review.STAGES))
            calls.clear()
            review.inputs([])
            self.assertEqual(calls, [])
            inputs["forest"] += 1
            review.inputs([])
            self.assertEqual(calls, ["forest"])
            (self.folder / "relief.json").write_bytes(b"truncated")
            review.inputs([])
            self.assertEqual(calls, ["forest", "relief"])
            review.inputs(["blocks"])
            self.assertEqual(calls[-1], "blocks")

    def test_climate_cache_respects_both_input_chains(self):
        writes, ids = [], dict(blocks=1, relief=2, forest=3, climate=4)

        def run(name, target):
            writes.append(name)
            target.write_text(str(ids[name]), encoding="utf-8")

        def identity(name, files, blocks):
            if name == "forest":
                return [ids[name], blocks]
            if name == "climate":
                return [ids[name], int(files["relief"].read_bytes())]
            return ids[name]

        with patch.object(review, "run_stage", side_effect=run), \
                patch.object(review, "stage_key", side_effect=identity):
            review.inputs([], regional=True)
            self.assertEqual(sorted(writes), sorted(ids))
            writes.clear()
            review.inputs([], regional=True)
            self.assertEqual(writes, [])
            ids["relief"] += 1
            review.inputs([], regional=True)
            self.assertEqual(writes, ["relief", "climate"])
            writes.clear()
            ids["blocks"] += 1
            review.inputs([], regional=True)
            self.assertEqual(writes, ["blocks", "forest"])

    def test_mixed_climate_inputs_are_never_stamped(self):
        def run(name, path):
            path.write_bytes(b"1")

        def key(name, files, data):
            return int(files[name].exists())

        with patch.object(review, "run_stage", side_effect=run), \
                patch.object(review, "stage_key", side_effect=key):
            with self.assertRaisesRegex(ValueError, "계산 중"):
                review.inputs([], regional=True)
            self.assertFalse((self.folder / "preview-cache.json").exists())

    def test_reject_climate_if_coordinates_or_columns_shift(self):
        import base64
        plane = base64.b64encode(bytes(5 * 4)).decode()
        site = dict(x0=-2, z0=4, size=2, before=plane, after=plane,
                    legacyTemperature=base64.b64encode(bytes(4)).decode())
        climate = dict(schema=1, seed="1", inputSha256="a" * 64, fields=5, relief={}, wide={"coast":site})
        args = (climate, dict(sites={}, seed="1"), {"coast":dict(site)})
        review.validate_climate(*args)
        for change in (dict(size=1), dict(x0=1), dict(before=plane[:-4]), dict(legacyTemperature=plane)):
            with patch.dict(site, change), self.assertRaises(ValueError):
                review.validate_climate(*args)

    def test_saved_review_and_its_html_are_immutable(self):
        out = self.folder / "frozen"
        records, stamps = {}, {}
        for key in (*review.STAGES, "html", "independent", "baseline", "canopy"):
            path = out / ("review.html" if key == "html" else key + ".json")
            review.write_once(path, key.encode())
            records[key] = review.contract.file_ref(path)
            stamps[key] = dict(output=records[key]["sha256"])
        path = out / "review.json"
        row = dict(kind="simulation-review", sourceFingerprint="src", toolsFingerprint="tool",
                   files=records, coverageGaps=[])
        review.write_once(path, json.dumps(row).encode())
        review.reuse_draft(path, "src", "tool", stamps)
        for args in (("new", "tool"), ("src", "new")):
            with self.assertRaises(ValueError):
                review.reuse_draft(path, *args, stamps)
        with self.assertRaises(ValueError):
            review.write_once(path, b"replacement")
        (out / "review.html").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            review.reuse_draft(path, "src", "tool", stamps)

    def sample(self):
        grid = [0]*4
        view = dict.fromkeys(("ground", "material", "half", "groundSnow", "top", "snow"), grid)
        view.update(leaves=[], logs=[])
        names = review.simulation.SITES
        sites = {k: dict(x0=0, z0=0, mask=grid, old=view.copy(), new=view.copy()) for k in names}
        trees = {k: dict(before=dict(logs=[], leaves=[]), after=dict(logs=[], leaves=[]))
                 for k in ("winter", "basin")}
        terrain = {k: dict(x0=0, z0=0, width=2, height=2, covered=4, groundY=grid, rawY=grid) for k in names}
        return (dict(seed="2", size=2, palette=["</script>"], sites=sites),
                dict(seed="2", size=2, palette=["test"], sites=trees), dict(seed="2", seaY=62, sites=terrain))

    def test_reject_wrong_seed_origin_missing_heights_and_bad_tree_cells(self):
        with patch.object(review, "N", 2):
            for bad in ("seed", "x0", "rawY", "leaves"):
                blocks, trees, terrain = self.sample()
                review.validate_scene(blocks, trees, terrain)
                if bad == "seed":
                    trees["seed"] = "1"
                elif bad == "leaves":
                    trees["sites"]["basin"]["after"]["leaves"] = [4, 90, 0]
                else:
                    terrain["sites"]["winter"][bad] = -1 if bad == "x0" else [0, None, 0, 0]
                with self.assertRaises(ValueError):
                    review.validate_scene(blocks, trees, terrain)

    def test_failed_control_retains_preview_without_approval_evidence(self):
        for path in ("vegetation-base.json", "canopy.json", "independent.json", "run.json", "plan.json"):
            (self.folder / path).write_bytes(b"{}")
        for key in ("SURVEY", "FILL"):
            self.enterContext(patch.object(review.terrain, key, self.folder))
        for name, result in (("candidate", ("src", set(review.simulation.ALLOWED))),
                             ("input_fingerprint", "tool"), ("source_fingerprint", "src")):
            self.enterContext(patch.object(review, name, return_value=result))
        blocks, trees, terrain = self.sample()
        for row in trees["sites"].values():
            for phase in ("before", "after"):
                row[phase]["stats"] = dict(maskCanopy=1, expected=1, ridgeExpected=1, ridgeColumns=1)
        self.enterContext(patch.object(review, "N", 2))
        self.enterContext(patch.object(review.wide, "overview", return_value={}))
        self.enterContext(patch.object(review, "inputs", return_value=({}, dict(
            blocks=blocks, forest=trees, relief=terrain), {})))
        with patch.object(review.simulation, "prepare", side_effect=AssertionError("Not eligible")):
            self.assertEqual(review.main(["--climate"]), 0)
            self.assertEqual(review.main(["--refresh", "forest"]), 0)
            review.inputs.assert_called_with(["forest"], regional=False)
        page, = self.folder.glob("reviews/*/review.html")
        self.assertIn("목표 미달", page.read_text(encoding="utf-8"))
        self.assertFalse(page.with_suffix(".json").exists())

    def test_embedded_scene_is_self_contained_and_cannot_close_the_script(self):
        with patch.object(review.wide, "overview", return_value={}):
            html = review.render_html(*self.sample())
        self.assertEqual(html.count("</script>"), 2)
        payload = html.split('id="payload">', 1)[1].split("</script>", 1)[0]
        self.assertEqual(json.loads(payload)["blocks"]["palette"], ["</script>"])
        self.assertNotIn("<script src=", html)
        self.assertNotIn("__RENDERER__", html)


if __name__ == "__main__":
    unittest.main()
