"""Independent fixture tests for selective reuse. All child processes are mocked."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from tools.structure_placement import fast_test_inputs as inputs, run_fast_tests as cli


def put(path, value="unchanged"):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(value, encoding="utf8")
    return path


class FastReuseTests(unittest.TestCase):
    def setUp(self):
        self.root = root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=cli.ROOT / "build")))
        self.store = root / "reports"
        self.home = root / "jdk"
        self.cache = root / "cache"
        self.streams = put(root / "streams.jar")
        self.gson = put(self.cache / "caches/modules-2/files-2.1/com.google.code.gson/gson/2.11/id/gson-2.11.jar")
        self.client = put(self.cache / inputs.CLIENT)
        self.enterContext(patch.dict(os.environ, clear=True, JAVA_HOME=str(self.home),
                                     MINECRAFT_1_21_1_CLIENT_JAR=str(self.client)))
        self.enterContext(patch.object(cli, "REPORT_ROOT", self.store))
        self.enterContext(patch.object(cli, "_cache_dirs", return_value=(self.cache,)))
        self.enterContext(patch.object(inputs, "DATA", root / "data"))
        self.enterContext(patch.object(inputs, "MOD", root / "mod"))
        self.enterContext(patch.object(inputs, "STRUCTURE", root / "mod/world/structure"))
        self.enterContext(patch.object(cli.subprocess, "run", side_effect=self.fake_run))
        for name in inputs.TESTS:
            for path in inputs.java_tools(name):
                put(path)
            for path in inputs.java_files(name, (self.cache,), self.streams):
                if path.is_relative_to(root):
                    put(path)
        self.village_nbt = put(inputs.DATA / "terrain-diffusion-mc/structure/basic_village/taiga/taiga_decoration_4.nbt")
        put(inputs.DATA / "terrain-diffusion-mc/worldgen/template_pool/basic_village/taiga.json")
        for path in inputs.village_files():
            put(path)
        self.launched = []
        self.change = None
        self.code = 0
        self.bad_log = False

    def fake_run(self, argv, **kwargs):
        if "-m" in argv:
            name = "basic-villages"
            text = "Ran 11 tests in 1s\nOK (skipped=1)"
        elif Path(argv[1]).name == "run_grade_bounds_tests.py":
            name = "grade-bounds"
            text = "PASS 807 grade bounds comparisons"
        else:
            name = argv[2] if Path(argv[1]).name == "run_tests.py" else next(
                c.id for c in cli.CHECKS if c.script == Path(argv[1]).name)
            text = "\n".join(inputs.TESTS[name][2])
        self.launched.append(name)
        if self.change:
            self.change()
        kwargs["stdout"].write(("truncated" if self.bad_log else text).encode())
        return subprocess.CompletedProcess(argv, self.code)

    def schedule(self, *argv, expected=0):
        self.launched.clear()
        with redirect_stdout(io.StringIO()) as captured:
            code = cli.main(["--streams-jar", str(self.streams), *argv])
        self.assertEqual(code, expected, captured.getvalue())
        return captured.getvalue()

    def test_default_checks_reuse_only_their_actual_inputs(self):
        self.schedule()
        self.assertCountEqual(self.launched, [c.id for c in cli.CHECKS])
        report = self.schedule("--jobs", "1", "--offline-only")
        self.assertFalse(self.launched)
        self.assertIn("max_concurrency=0", report)
        self.assertEqual(report.count("reused"), len(cli.CHECKS))
        for path, affected in (
            (inputs.STRUCTURE / "PlacementGeometry.java", ["placement", "village", "component", "preflight", "config"]),
            (inputs.STRUCTURE / "VillageDistributionGeometry.java", ["village", "config"]),
            (inputs.MOD / "world/FastLocateCommand.java", ["instance-compat"]),
            (inputs.STRUCTURE / "StructureReservations.java", ["instance-compat", "lush-ruins"]),
            (inputs.STRUCTURE / "StructureHeightCache.java", ["height-cache", "structure-column"]),
            (inputs.STRUCTURE / "StructureColumnRules.java", ["structure-column"]),
            (inputs.STRUCTURE / "TemplateGroundRules.java", ["structure-site"]),
            (self.village_nbt, ["component", "basic-villages"]),
            (self.gson, ["config", "moss", "lush-ruins-data"]),
            (self.client, ["moss", "basic-villages"]),
            (self.streams, ["preflight"]),
            (self.root / "irrelevant.txt", []),
        ):
            put(path, "changed")
            self.schedule()
            self.assertCountEqual(self.launched, affected, str(path))

    def test_grade_bounds_is_explicit_and_never_reuses_compiled_classes(self):
        with patch.object(cli, "ROOT", self.root):
            check = next(c for c in cli.ALL_CHECKS if c.id == "grade-bounds")
            self.assertIn("NeoForge", cli.unavailable(check, None))
            put(self.root / "neoforge/build/moddev/serverLegacyClasspath.txt")
            for module in ("neoforge", "common"):
                (self.root / module / "build/classes/java/main").mkdir(parents=True)
            for _ in range(2):
                self.assertIn("uncached", self.schedule("--only", "grade-bounds"))
                self.assertEqual(self.launched, ["grade-bounds"])

    def test_env_and_cli_force_offline_plan_and_tool_version(self):
        only = ["--only", "placement"]
        with patch.dict(os.environ, MC_TEST_PLAN="1"):
            self.schedule(*only)
        self.assertFalse(self.store.exists())
        with patch.dict(os.environ, MC_TEST_OFFLINE_ONLY="1"):
            self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])
        self.assertIn("재사용 가능", self.schedule(*only, "--plan"))
        self.assertFalse(self.launched)
        for name in ("release", "lib/modules"):
            put(self.home / name, "changed")
            self.schedule(*only)
            self.assertEqual(self.launched, ["placement"])
        self.schedule(*only, "--force")
        self.assertEqual(self.launched, ["placement"])
        with patch.dict(os.environ, MC_TEST_FORCE="1"):
            self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])

    def test_changed_or_missing_evidence_never_counts_as_success(self):
        only = ["--only", "placement"]
        self.schedule(*only)
        path = next(self.store.glob("*/report.json"))
        report = json.loads(path.read_bytes())
        report["results"][0]["status"] = "failed"
        put(path, json.dumps(report))
        self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])
        for log in self.store.glob("*/placement.log"):
            put(log, "modified")
        self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])
        for log in self.store.glob("*/placement.log"):
            log.unlink()
        self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])

    def test_invalid_success_marker_and_failed_force_require_new_work(self):
        only = ["--only", "placement"]
        self.schedule(*only)
        self.code = 19
        self.assertIn("exit=19", self.schedule(*only, "--force", expected=1))
        self.code = 0
        self.bad_log = True
        self.schedule(*only, expected=1)
        self.bad_log = False
        self.schedule(*only)
        self.assertEqual(self.launched, ["placement"])

    def test_changed_source_and_missing_tool_fail_closed(self):
        only = ["--only", "placement"]
        self.change = lambda: put(inputs.STRUCTURE / "PlacementGeometry.java", "new bytes")
        self.schedule(*only, expected=1)
        self.assertFalse(list((self.store / "verified").glob("*.json")))
        self.change = None
        self.schedule(*only)
        (self.home / "release").unlink()
        self.schedule(*only, expected=1)
        self.assertFalse(self.launched)

    def test_ambiguous_drivers_and_external_classpaths_run_without_reuse(self):
        only = ["--only", "placement"]
        self.schedule(*only)
        with patch.dict(inputs.DRIVERS, {"run_tests.py": "different"}):
            self.assertIn("uncached", self.schedule(*only))
        with patch.dict(os.environ, CLASSPATH="user-extra"):
            self.assertIn("uncached", self.schedule(*only))
            self.assertIn("uncached", self.schedule(*only))


if __name__ == "__main__":
    unittest.main()
