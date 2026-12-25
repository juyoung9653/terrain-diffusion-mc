"""Small synthetic receipts. No Java, game instances, large templates or model files."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

if __package__:
    from . import bench_runner as bench, launch, suite
else:
    import bench_runner as bench
    import launch
    import suite


def put(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(data, dict):
        data = json.dumps(data)
    path.write_text(data, encoding="utf8")


def jar(path, value=b"ok"):
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as output:
        output.writestr("com/terrain/optimizationbench/BenchmarkClient.class", value)
        output.writestr("META-INF/neoforge.mods.toml", value)


class DirectLaunchTest(unittest.TestCase):
    def test_plan_and_offline_modes_block_direct_run_even_with_force(self):
        clone = self.enterContext(patch.object(launch, "clone_template", side_effect=AssertionError))
        start = self.enterContext(patch.object(launch.subprocess, "Popen", side_effect=AssertionError))
        fresh = self.enterContext(patch.object(launch, "fresh_run", side_effect=AssertionError))
        self.enterContext(patch.dict(os.environ, MC_TEST_PLAN="0", MC_TEST_OFFLINE_ONLY="0"))
        for flags, env in ((["--plan"], {}), (["--offline-only"], {}),
                           ([], {"MC_TEST_PLAN": "1"}), ([], {"MC_TEST_OFFLINE_ONLY": "1"})):
            with self.subTest(flags=flags, env=env), patch.dict(os.environ, env):
                args = launch.parser().parse_args(["run", "direct", "--force", *flags])
                with self.assertRaisesRegex(RuntimeError, "게임 복사와 실행을 차단"):
                    launch.run(args)
        fresh.assert_not_called()
        clone.assert_not_called()
        start.assert_not_called()


class BenchRunnerTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, MC_TEST_FORCE="0", MC_TEST_PLAN="0", MC_TEST_OFFLINE_ONLY="0"))
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory(dir=launch.ROOT / "build")))
        self.template = self.root / "template"
        self.probe = self.root / bench.PROBE
        self.calls = []
        for attr, value in dict(WORK=self.root, TEMPLATE=self.template, RUNS=self.root / "runs",
                                DEFAULT_INSTANCE=self.root / "instance", DEFAULT_JAVA=self.root / "jdk/bin/java",
                                DEFAULT_ASSETS=self.root / "assets", DEFAULT_LIBRARIES=self.root / "libraries",
                                PRISM=self.root / "prism").items():
            self.enterContext(patch.object(launch, attr, value))
        self.enterContext(patch.object(suite, "WORK", self.root))
        put(self.template / "manifest.json", {"created": 1})
        put(self.template / "options.txt", 'resourcePacks:["file/enabled.zip"]\n')
        put(self.template / "config/bench.txt", "active=false")
        put(self.template / "resourcepacks/enabled.zip", "enabled")
        put(self.template / "resourcepacks/unused.zip", "unused")
        put(launch.PRISM / "meta/net.minecraft/1.21.1.json", {"minecraftArguments": "--gameDir " + "$" + "{game_directory}"})
        put(launch.DEFAULT_ASSETS / "indexes/17.json", {})
        put(launch.DEFAULT_JAVA, "java")
        cp = launch.DEFAULT_LIBRARIES / "test.jar"
        for path in (cp, self.template / "mods/main.jar", self.template / "mods/BadOptimizations-test.jar", self.probe):
            jar(path)
        neo = dict(arguments=dict(game=[], jvm=[]), mainClass="test")
        self.enterContext(patch.object(launch, "production_libraries", return_value=([cp], [], neo)))
        self.enterContext(patch.object(launch, "run", side_effect=self.fake_game))

    def config(self, *options, name="first"):
        return launch.parser().parse_args(["run", name, *options])

    def fake_game(self, args):
        self.calls.append(args.name)
        run = launch.fresh_run(args.name)
        props = bench.properties(args)
        seconds, warmup = int(props.get("optbench.seconds", 60)), int(props.get("optbench.warmup", 30))
        command = launch.make_command(args, run, run / "natives")
        before = dict(started_utc="2026-01-01T00:00:00+00:00", measurement_key=args.measurement_key,
                      command=command, staged_mod_sha256=args.expected_mods, runtime_inputs=[],
                      timeout_seconds=args.timeout, width=args.width, height=args.height)
        put(run / "run-manifest.json", before)
        put(run / "launch-receipt.json", before | dict(finished_utc="2026-01-01T00:04:00Z", exit_code=0, timed_out=False))
        n = seconds * 10
        probe = dict(createdAt="2026-01-01T00:03:50Z", success=True, status="ok", failures=[], sceneReady=True,
                     seed=0x4F505442454E4348, world="optbench-stationary", terrain_diffusion_world=False,
                     terrain_radius_chunks=0, accepted_item_frames=150, model_smoke_requested=False,
                     expected_resolution=True, framebuffer="1920x1080", sample_invalid_frames=0,
                     sample_invalid_state_observed=False, sample_inactive_frames=0, screenshot_exists=True,
                     effectiveVsync=False, effectiveFpsLimit=260, warmupSeconds=warmup, sampleSeconds=seconds,
                     frame_count=n, frameTimesNs=[100_000_000]*n, render_work_count=n, renderWorkNs=[10_000_000]*n,
                     heap_start_used_bytes=5, heap_end_used_bytes=5, heap_end_committed_bytes=7,
                     gcCollectionsDelta=1, gcTimeMillisDelta=4, startup_client_world_ready_ms=1000,
                     processCpuNanosDelta=100, glRenderer="fixture")
        put(run / "optbench-receipt.json", probe)
        put(run / "frametimes.csv", "frame_ms\n" + "100.000000\n"*n)
        put(run / "render-work.csv", "render_ms\n" + "10.000000\n"*n)
        put(run / "logs/launcher-stdout-stderr.log", "[09:00:50.000] Optimization benchmark sample phase started\n")
        put(run / "resources.csv", "elapsed_seconds,rss_bytes,cpu_seconds\n51,1024,1.00\n")
        put(run / "screenshots/optimization-bench-scene.png", "image")
        raise SystemExit(0)

    def test_cli_and_modes_never_write_or_start_in_plan(self):
        for argv in (["run", "first", "--plan"], ["--plan", "run", "first"]):
            config = launch.parser().parse_args(argv)
            with redirect_stdout(io.StringIO()) as stream:
                config.func(config)
            self.assertEqual(json.loads(stream.getvalue())["status"], "planned")
        self.assertFalse((self.root / "verified").exists())
        self.assertEqual(bench.execute(self.config("--offline-only"))["status"], "offline")
        self.assertFalse(self.calls)
        self.assertFalse(launch.RUNS.exists())
        self.probe.unlink()
        self.assertIn("missing", bench.execute(self.config("--plan")))
        with self.assertRaises(FileNotFoundError):
            bench.execute(self.config("--force"))

    def test_reuse_and_discovery_require_the_complete_evidence_set(self):
        first = bench.execute(self.config())
        self.assertEqual(first["status"], "ran")
        source = first["source"]
        self.assertEqual(bench.execute(self.config(name="new"))["source"], source)
        (self.root / "verified" / (first["key"] + ".json")).unlink()
        self.assertEqual(bench.execute(self.config(name="new"))["status"], "reused")
        run = launch.RUNS / source["run"]
        for file in ("frametimes.csv", "optbench-receipt.json", "logs/launcher-stdout-stderr.log",
                     "launch-receipt.json", "run-manifest.json", "resources.csv", bench.INDEX):
            original = (run / file).read_bytes()
            (run / file).write_bytes(b"broken")
            self.assertIsNone(bench.execute(self.config("--plan"))["source"])
            (run / file).write_bytes(original)
        (run / "screenshots/optimization-bench-scene.png").unlink()
        self.assertEqual(bench.execute(self.config("--offline-only"))["status"], "offline")
        self.assertEqual(self.calls, ["first"])

    def test_first_measurement_requires_clean_original_frames(self):
        first = bench.execute(self.config())
        run = launch.RUNS / first["source"]["run"]
        args = self.config()
        args.probe_jar = self.probe
        inputs = bench.inputs_for(args, None)
        path = run / "optbench-receipt.json"
        probe = launch.json_file(path)
        for changed in (dict(success=False), dict(sample_inactive_frames=1), dict(sampleSeconds=59),
                        dict(sample_invalid_state_observed=True), dict(seed=0), dict(frame_count=0)):
            put(path, probe | changed)
            self.assertFalse(bench.verify(run, args, inputs, first["key"]))
        put(path, probe)
        put(run / "frametimes.csv", "frame_ms\n100.000000\n")
        self.assertFalse(bench.verify(run, args, inputs, first["key"]))

    def test_effective_inputs_only_and_force_uses_a_new_run(self):
        original = bench.execute(self.config())
        put(self.template / "resourcepacks/unused.zip", "changed")
        self.assertEqual(bench.execute(self.config("--plan"))["source"], original["source"])
        for options in (["--property", "optbench.seconds=61"], ["--exclude-prefix", "BadOptimizations-"],
                        ["--config-line", "config/bench.txt:active=true"], ["--heap-max-mib", "13000"]):
            self.assertIsNone(bench.execute(self.config("--plan", *options))["source"])
        for path in (self.template / "config/bench.txt", self.template / "resourcepacks/enabled.zip",
                     self.probe, launch.DEFAULT_JAVA, self.template / "mods/main.jar"):
            old = path.read_bytes()
            path.write_bytes(old + b"changed")
            self.assertIsNone(bench.execute(self.config("--plan"))["source"])
            path.write_bytes(old)
        second = bench.execute(self.config("--force"))
        self.assertNotEqual(original["source"]["run"], second["source"]["run"])
        self.assertTrue((launch.RUNS / "first" / bench.INDEX).is_file())

    def test_inputs_changed_during_measurement_are_not_committed(self):
        def change_config(args):
            put(self.template / "config/bench.txt", "changed")
            self.fake_game(args)
        launch.run.side_effect = change_config
        with self.assertRaisesRegex(RuntimeError, "입력"):
            bench.execute(self.config())
        self.assertFalse(list(launch.RUNS.glob("*/" + bench.INDEX)))
        self.assertFalse(list((self.root / "verified").glob("*.json")))

    def test_offline_failure_blocks_game_even_if_forced(self):
        self.probe.write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            bench.execute(self.config("--force"))
        self.assertFalse(self.calls)
        self.assertFalse(list((self.root / "verified").glob("*.json")))

    def test_suite_preflights_last_candidate_before_any_game(self):
        checked = []
        original = bench.preflight

        def reject_last(config):
            original(config)
            checked.append(config.name)
            if config.name.endswith("r2-baseline"):
                raise ValueError("late refusal")

        with patch.object(bench, "preflight", side_effect=reject_last), self.assertRaisesRegex(ValueError, "late refusal"):
            suite.main(["--prefix", "gate", "--variants", "baseline", "no-badopt", "--repeats", "2", "--force"])
        self.assertEqual(checked, ["gate-r1-baseline", "gate-r1-no-badopt", "gate-r2-no-badopt", "gate-r2-baseline"])
        self.assertFalse(self.calls)
        self.assertFalse(launch.RUNS.exists())
        self.assertFalse((self.root / "gate-summary.json").exists())

    def test_suite_modes_and_shared_preflight_reads(self):
        options = ["--prefix", "sample", "--variants", "baseline", "no-badopt", "--repeats", "2"]
        with redirect_stdout(io.StringIO()), patch.object(bench.runner, "sha256", wraps=bench.runner.sha256) as digest:
            offline = suite.main([*options, "--offline-only"])
            self.assertEqual([r["status"] for r in offline], ["offline"]*4)
            self.assertFalse(self.calls)
            for path in (self.probe, self.template / "mods/main.jar"):
                self.assertEqual(sum(call.args == (path,) for call in digest.call_args_list), 1)
            with patch.dict(os.environ, MC_TEST_PLAN="1"), patch.object(bench, "preflight", side_effect=AssertionError):
                self.assertTrue(all(r["status"] == "planned" for r in suite.main(options)))
            with patch.dict(os.environ, MC_TEST_OFFLINE_ONLY="1"):
                self.assertTrue(all(r["status"] == "offline" for r in suite.main([*options, "--force"])))
            self.assertFalse(self.calls)

    def test_analysis_changes_reuse_original_frames_and_recompute_summary(self):
        folder = self.root / "code"
        for filename in ("launch.py", "bench_runner.py", "suite.py", "analyze.py"):
            put(folder / filename, "before")
        options = ["--prefix", "previous", "--variants", "baseline", "--repeats", "1"]
        with patch.object(bench, "HERE", folder), redirect_stdout(io.StringIO()):
            original = suite.main(options)[0]
            put(folder / "analyze.py", "new summary")
            with patch.object(bench, "verify", wraps=bench.verify) as verify, \
                 patch.object(bench, "preflight", side_effect=AssertionError), \
                 patch.object(suite.analyze, "summarize", return_value={"recomputed": True}) as summarize:
                current = suite.main(options)[0]
            self.assertEqual(current["status"], "reused")
            self.assertEqual(current["key"], original["key"])
            self.assertTrue(current["recomputed"])
            self.assertEqual(len(self.calls), 1)
            verify.assert_called_once()
            summarize.assert_called_once_with(launch.RUNS / original["run"])

    def test_suite_deduplicates_rotates_and_uses_original_source_for_summary(self):
        options = ["--variants", "baseline", "baseline", "no-badopt", "--repeats", "2"]
        with redirect_stdout(io.StringIO()):
            first = suite.main(["--prefix", "initial", *options])
            again = suite.main(["--prefix", "second", *options])
            changed = suite.main(["--prefix", "check", "--variants", "no-badopt", "baseline", "--repeats", "2", "--plan"])
        self.assertEqual(len({row["key"] for row in first}), 4)
        self.assertEqual([row["variant"] for row in first], ["baseline", "no-badopt", "no-badopt", "baseline"])
        self.assertEqual([row["run"] for row in again], self.calls)
        self.assertTrue(all(row["status"] == "reused" for row in again))
        self.assertTrue(all("run" not in row for row in changed))
        self.assertFalse((self.root / "check-summary.json").exists())
        self.assertEqual(launch.json_file(self.root / "second-summary.json")["runs"], again)


if __name__ == "__main__":
    unittest.main()
